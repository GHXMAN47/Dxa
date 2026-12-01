package app.absentmotion.ai

import android.content.Context
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.audio.soundUri
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val BASS_LOW_HZ = 40.0
private const val BASS_HIGH_HZ = 160.0
private const val HOP_MS = 10
private const val WINDOW_MS = 20
private const val COOLDOWN_MS = 230
private const val LOCAL_RADIUS_FRAMES = 35

private class BiquadFilter(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(sample: Double): Double {
        val out = b0 * sample + z1
        z1 = b1 * sample - a1 * out + z2
        z2 = b2 * sample - a2 * out
        return out
    }

    companion object {
        private val Q = 1.0 / sqrt(2.0)

        fun highPass(sampleRate: Double, cutoffHz: Double): BiquadFilter {
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * Q)
            val a0 = 1.0 + alpha
            val b = (1.0 + cosW0) * 0.5
            return BiquadFilter(
                b0 = b / a0,
                b1 = -(1.0 + cosW0) / a0,
                b2 = b / a0,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }

        fun lowPass(sampleRate: Double, cutoffHz: Double): BiquadFilter {
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * Q)
            val a0 = 1.0 + alpha
            val b = (1.0 - cosW0) * 0.5
            return BiquadFilter(
                b0 = b / a0,
                b1 = (1.0 - cosW0) / a0,
                b2 = b / a0,
                a1 = (-2.0 * cosW0) / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }
    }
}

internal fun detectBassBeats(
    samples: FloatArray,
    sampleRate: Int,
    sensitivityPercent: Int,
): List<Int> {
    if (samples.isEmpty() || sampleRate <= 0) return emptyList()
    val hop = (sampleRate * HOP_MS / 1000.0).roundToInt().coerceAtLeast(1)
    val win = (sampleRate * WINDOW_MS / 1000.0).roundToInt().coerceAtLeast(1)
    val frames = (samples.size - win) / hop + 1
    if (frames < 4) return emptyList()

    val hpf = BiquadFilter.highPass(sampleRate.toDouble(), BASS_LOW_HZ)
    val lpf = BiquadFilter.lowPass(sampleRate.toDouble(), BASS_HIGH_HZ)
    val bass = DoubleArray(samples.size) { i ->
        lpf.process(hpf.process(samples[i].toDouble()))
    }

    val energy = DoubleArray(frames)
    for (f in 0 until frames) {
        val start = f * hop
        var sumSq = 0.0
        for (k in start until start + win) {
            val v = bass[k]
            sumSq += v * v
        }
        energy[f] = ln(1.0 + 1000.0 * (sumSq / win))
    }

    val onset = DoubleArray(frames)
    var maxOnset = 0.0
    for (f in 1 until frames) {
        val prev = energy[f - 1] * 0.65 + energy[max(0, f - 2)] * 0.35
        val diff = max(0.0, energy[f] - prev)
        onset[f] = diff
        if (diff > maxOnset) maxOnset = diff
    }
    if (maxOnset <= 1e-6) return emptyList()

    val sum = DoubleArray(frames + 1)
    val sumSq = DoubleArray(frames + 1)
    for (f in 0 until frames) {
        val v = onset[f]
        sum[f + 1] = sum[f] + v
        sumSq[f + 1] = sumSq[f] + v * v
    }

    val sensitivity = sensitivityPercent.coerceIn(0, 100) / 100.0
    val kStd = 2.6 - 2.35 * sensitivity
    val minAbs = max(1e-4, maxOnset * (0.35 - 0.31 * sensitivity))

    val accepted = ArrayList<Pair<Int, Double>>()
    for (f in 1 until frames - 1) {
        val cur = onset[f]
        if (cur < onset[f - 1] || cur <= onset[f + 1]) continue
        val from = max(0, f - LOCAL_RADIUS_FRAMES)
        val to = min(frames, f + LOCAL_RADIUS_FRAMES + 1)
        val count = (to - from).toDouble()
        val mean = (sum[to] - sum[from]) / count
        val variance = max(0.0, (sumSq[to] - sumSq[from]) / count - mean * mean)
        val threshold = mean + kStd * sqrt(variance)
        if (cur <= threshold || cur < minAbs) continue

        val timeMs = (f * hop * 1000.0 / sampleRate).roundToInt()
        val last = accepted.lastOrNull()
        if (last == null || timeMs - last.first >= COOLDOWN_MS) {
            accepted += timeMs to cur
        } else if (cur > last.second && (accepted.size < 2 || timeMs - accepted[accepted.size - 2].first >= COOLDOWN_MS)) {
            accepted[accepted.lastIndex] = timeMs to cur
        }
    }
    return accepted.map { it.first }
}

internal suspend fun detectBeatMarkersForLayer(
    context: Context,
    scene: Scene,
    layer: Layer,
    sensitivityPercent: Int,
): List<Int> {
    if (layer.soundUri == null || layer.endTime <= layer.startTime) return emptyList()
    val isolated = Scene(
        scene.node.copy(
            children = scene.node.children.filter { it.name !in Scene.LAYER_TAGS } +
                layer.node.with("hidden", null).let { n -> n.copy(children = n.children.filterNot { it.name == "gain" }) },
        ),
    )
    val mix = withContext(Dispatchers.IO) { OfflineMix.of(context, isolated, Resampler.HIGH) } ?: return emptyList()
    val pcm = try {
        withContext(Dispatchers.IO) { speechPcm(mix, layer.startTime, layer.endTime + 1) {} }
    } finally {
        (mix as? Closeable)?.close()
    }
    val relativeBeatsMs = withContext(Dispatchers.Default) {
        detectBassBeats(pcm, SPEECH_RATE, sensitivityPercent)
    }
    val firstFrame = scene.frameAt(layer.startTime)
    val lastFrame = scene.frameAt(layer.endTime)
    return relativeBeatsMs
        .map { offset -> scene.frameAt(layer.startTime + offset) }
        .filter { it in firstFrame..lastFrame }
        .distinct()
        .sorted()
        .map(scene::frameStart)
}
