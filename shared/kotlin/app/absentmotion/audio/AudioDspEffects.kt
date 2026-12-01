package app.absentmotion.audio

import kotlin.math.*

data class DspEffect(
    val type: AudioDspEffectType,
    val params: Map<String, Float> = emptyMap(),
) {
    fun param(key: String, default: Float): Float = params[key] ?: default
}

enum class AudioDspEffectType {
    NoiseGate, LowPass, HighPass, BandPass, Eq3Band, BassBoost, Reverb, Echo, Compressor, Limiter, PitchShift,
}

object AudioDspEffects {
    const val DEFAULT_SAMPLE_RATE = 44100

    fun process(input: FloatArray, sampleRate: Int = DEFAULT_SAMPLE_RATE, effects: List<DspEffect>): FloatArray {
        if (effects.isEmpty()) return input.copyOf()
        var data = input.copyOf()
        for (effect in effects) {
            data = when (effect.type) {
                AudioDspEffectType.NoiseGate -> noiseGate(data, sampleRate, effect)
                AudioDspEffectType.LowPass -> biquadFilter(data, sampleRate, effect.param("cutoff", 5000f), effect.param("q", 0.707f), FilterType.LowPass)
                AudioDspEffectType.HighPass -> biquadFilter(data, sampleRate, effect.param("cutoff", 200f), effect.param("q", 0.707f), FilterType.HighPass)
                AudioDspEffectType.BandPass -> biquadFilter(data, sampleRate, effect.param("center", 1000f), effect.param("q", 1f), FilterType.BandPass)
                AudioDspEffectType.Eq3Band -> eq3(data, sampleRate, effect)
                AudioDspEffectType.BassBoost -> bassBoost(data, sampleRate, effect)
                AudioDspEffectType.Reverb -> reverb(data, sampleRate, effect)
                AudioDspEffectType.Echo -> echo(data, sampleRate, effect)
                AudioDspEffectType.Compressor -> compressor(data, sampleRate, effect)
                AudioDspEffectType.Limiter -> limiter(data, effect)
                AudioDspEffectType.PitchShift -> data
            }
        }
        return data
    }

    private enum class FilterType { LowPass, HighPass, BandPass }

    private fun biquadFilter(data: FloatArray, sampleRate: Int, cutoff: Float, q: Float, type: FilterType): FloatArray {
        val omega = (2.0 * PI * cutoff / sampleRate).coerceIn(1e-6, PI - 1e-6)
        val sinO = sin(omega)
        val cosO = cos(omega)
        val alpha = sinO / (2.0 * q.coerceAtLeast(0.01f))
        val coeffs = when (type) {
            FilterType.LowPass -> doubleArrayOf((1 - cosO) / 2, 1 - cosO, (1 - cosO) / 2, 1 + alpha, -2 * cosO, 1 - alpha)
            FilterType.HighPass -> doubleArrayOf((1 + cosO) / 2, -(1 + cosO), (1 + cosO) / 2, 1 + alpha, -2 * cosO, 1 - alpha)
            FilterType.BandPass -> doubleArrayOf(alpha, 0.0, -alpha, 1 + alpha, -2 * cosO, 1 - alpha)
        }
        val b0 = coeffs[0]; val b1 = coeffs[1]; val b2 = coeffs[2]; val a0 = coeffs[3]; val a1 = coeffs[4]; val a2 = coeffs[5]
        val out = FloatArray(data.size)
        var x1 = 0f; var x2 = 0f; var y1 = 0f; var y2 = 0f
        for (i in data.indices) {
            val x0 = data[i]
            val y0 = ((b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0).toFloat()
            out[i] = y0
            x2 = x1; x1 = x0; y2 = y1; y1 = y0
        }
        return out
    }

    private fun noiseGate(data: FloatArray, sampleRate: Int, effect: DspEffect): FloatArray {
        val thresholdDb = effect.param("threshold", -50f)
        val threshold = (10.0.pow(thresholdDb / 20.0)).toFloat()
        val attackMs = effect.param("attack", 5f)
        val releaseMs = effect.param("release", 100f)
        val attackCoeff = exp(-1.0 / (sampleRate * attackMs / 1000.0)).toFloat()
        val releaseCoeff = exp(-1.0 / (sampleRate * releaseMs / 1000.0)).toFloat()
        val out = FloatArray(data.size)
        var gain = 0f
        for (i in data.indices) {
            val level = abs(data[i])
            val target = if (level > threshold) 1f else 0f
            gain = if (target > gain) (gain + (1f - attackCoeff) * (target - gain)) else (gain * releaseCoeff)
            out[i] = data[i] * gain
        }
        return out
    }

    private fun eq3(data: FloatArray, sampleRate: Int, effect: DspEffect): FloatArray {
        val bass = effect.param("bass", 0f)
        val mid = effect.param("mid", 0f)
        val treble = effect.param("treble", 0f)
        var out = data
        if (abs(bass) > 1e-3f) out = shelf(out, sampleRate, 200f, bass, true)
        if (abs(mid) > 1e-3f) out = peak(out, sampleRate, 1000f, mid, 1f)
        if (abs(treble) > 1e-3f) out = shelf(out, sampleRate, 5000f, treble, false)
        return out
    }

    private fun bassBoost(data: FloatArray, sampleRate: Int, effect: DspEffect): FloatArray {
        val percent = effect.param("boost", 50f) / 100f
        val gainDb = percent * 12f
        return shelf(data, sampleRate, 120f, gainDb, true)
    }

    private fun shelf(data: FloatArray, sampleRate: Int, cutoff: Float, gainDb: Float, low: Boolean): FloatArray {
        val gain = 10.0.pow(gainDb / 20.0).toFloat()
        val omega = (2.0 * PI * cutoff / sampleRate).coerceIn(1e-6, PI - 1e-6)
        val a = sqrt(gain.toDouble()).toFloat()
        val cosO = cos(omega)
        val alpha = (sin(omega) / 2.0 * sqrt((a + 1.0 / a) * (1.0 / 0.707 - 1) + 2)).toFloat()
        val coeffs = if (low) {
            doubleArrayOf(
                a * ((a + 1) - (a - 1) * cosO + 2 * alpha * a),
                2 * a * ((a - 1) - (a + 1) * cosO),
                a * ((a + 1) - (a - 1) * cosO - 2 * alpha * a),
                (a + 1) + (a - 1) * cosO + 2 * alpha,
                -2 * ((a - 1) + (a + 1) * cosO),
                (a + 1) + (a - 1) * cosO - 2 * alpha,
            )
        } else {
            doubleArrayOf(
                a * ((a + 1) + (a - 1) * cosO + 2 * alpha * a),
                -2 * a * ((a - 1) + (a + 1) * cosO),
                a * ((a + 1) + (a - 1) * cosO - 2 * alpha * a),
                (a + 1) - (a - 1) * cosO + 2 * alpha,
                2 * ((a - 1) - (a + 1) * cosO),
                (a + 1) - (a - 1) * cosO - 2 * alpha,
            )
        }
        val b0 = coeffs[0]; val b1 = coeffs[1]; val b2 = coeffs[2]; val a0 = coeffs[3]; val a1 = coeffs[4]; val a2 = coeffs[5]
        val out = FloatArray(data.size)
        var x1 = 0f; var x2 = 0f; var y1 = 0f; var y2 = 0f
        for (i in data.indices) {
            val x0 = data[i]
            val y0 = ((b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0).toFloat()
            out[i] = y0
            x2 = x1; x1 = x0; y2 = y1; y1 = y0
        }
        return out
    }

    private fun peak(data: FloatArray, sampleRate: Int, center: Float, gainDb: Float, q: Float): FloatArray {
        val gain = 10.0.pow(gainDb / 20.0).toFloat()
        val omega = (2.0 * PI * center / sampleRate).coerceIn(1e-6, PI - 1e-6)
        val alpha = sin(omega) / (2 * q)
        val a = sqrt(gain.toDouble()).toFloat()
        val cosO = cos(omega)
        val b0 = 1 + alpha * a
        val b1 = -2 * cosO
        val b2 = 1 - alpha * a
        val a0 = 1 + alpha / a
        val a1 = -2 * cosO
        val a2 = 1 - alpha / a
        val out = FloatArray(data.size)
        var x1 = 0f; var x2 = 0f; var y1 = 0f; var y2 = 0f
        for (i in data.indices) {
            val x0 = data[i]
            val y0 = ((b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0).toFloat()
            out[i] = y0
            x2 = x1; x1 = x0; y2 = y1; y1 = y0
        }
        return out
    }

    private fun reverb(data: FloatArray, sampleRate: Int, effect: DspEffect): FloatArray {
        val room = effect.param("room", 0.5f)
        val decay = effect.param("decay", 0.5f)
        val wet = effect.param("wet", 0.3f)
        val dry = effect.param("dry", 1f)
        val delaySamples = (sampleRate * 0.03).toInt()
        val buf = FloatArray(data.size + delaySamples)
        System.arraycopy(data, 0, buf, 0, data.size)
        val out = FloatArray(data.size)
        for (i in data.indices) {
            val delayed = if (i >= delaySamples) buf[i - delaySamples] * decay * room else 0f
            out[i] = data[i] * dry + delayed * wet
            if (i + delaySamples < buf.size) buf[i + delaySamples] += delayed
        }
        return out
    }

    private fun echo(data: FloatArray, sampleRate: Int, effect: DspEffect): FloatArray {
        val delayMs = effect.param("delay", 250f)
        val feedback = effect.param("feedback", 0.35f)
        val mix = effect.param("mix", 0.3f)
        val delaySamples = (sampleRate * delayMs / 1000f).toInt().coerceAtLeast(1)
        val out = data.copyOf()
        for (i in data.indices) {
            if (i - delaySamples >= 0) {
                out[i] += out[i - delaySamples] * feedback * mix
            }
        }
        return out
    }

    private fun compressor(data: FloatArray, sampleRate: Int, effect: DspEffect): FloatArray {
        val thresholdDb = effect.param("threshold", -18f)
        val ratio = effect.param("ratio", 4f)
        val attackMs = effect.param("attack", 10f)
        val releaseMs = effect.param("release", 100f)
        val threshold = (10.0.pow(thresholdDb / 20.0)).toFloat()
        val attackCoeff = exp(-1.0 / (sampleRate * attackMs / 1000.0)).toFloat()
        val releaseCoeff = exp(-1.0 / (sampleRate * releaseMs / 1000.0)).toFloat()
        val out = FloatArray(data.size)
        var env = 0f
        for (i in data.indices) {
            val level = abs(data[i])
            env = if (level > env) env + (1f - attackCoeff) * (level - env) else env * releaseCoeff
            val gain = if (env > threshold) (threshold + (env - threshold) / ratio) / env else 1f
            out[i] = data[i] * gain
        }
        return out
    }

    private fun limiter(data: FloatArray, effect: DspEffect): FloatArray {
        val ceilingDb = effect.param("ceiling", -1f)
        val ceiling = (10.0.pow(ceilingDb / 20.0)).toFloat()
        return FloatArray(data.size) { i ->
            val x = data[i]
            if (abs(x) > ceiling) (if (x > 0) ceiling else -ceiling) else x
        }
    }
}
