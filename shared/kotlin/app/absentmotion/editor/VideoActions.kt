package app.absentmotion.editor

import app.absentmotion.library.TimeRemapPreset
import app.absentmotion.library.buildSpeedMapFromPreset
import app.absentmotion.model.*
import kotlin.math.ceil
import kotlin.math.roundToInt

fun EditorState.addVideo(media: MediaDeclaration) {
    val layer = scene.videoLayer(media, frame) ?: return
    edit { it.add(layer, listOf(media)) }
    selectedId = layer.id; panel = EditorPanel.Tools; addOpen = false
}

fun Scene.videoLayer(media: MediaDeclaration, frame: Int): Layer? {
    if (media.width <= 0 || media.height <= 0 || media.duration <= 0) return null
    val document = this
    val turned = media.orientation == 90 || media.orientation == 270
    val w = if (turned) media.height else media.width
    val h = if (turned) media.width else media.height
    val atWidth = h.toLong() * document.width / w
    val fitted = if (atWidth <= document.height) document.width to atWidth.toInt()
        else (w.toLong() * document.height / h).toInt() to document.height
    val raw = if (turned) fitted.second to fitted.first else fitted
    val id = Layer.newId()
    val duration = (media.duration / 1000).toInt()
    var layer = Layer(XmlNode("shape", linkedMapOf("id" to "$id", "label" to media.title,
        "startTime" to "${document.frameStart(frame)}", "endTime" to "${document.endTimeFor(frame, duration)}",
        "fillType" to "media", "fillVideo" to media.uri, "outTime" to "$duration", "mediaFillMode" to "fill", "s" to ".rect")))
        .withTransform("location", document.width / 2f, document.height / 2f, 0f)
        .withProp("size", "vec2", raw.first / 2f, raw.second / 2f)
    if (media.orientation != 0) layer = layer.withTransform("rotation", media.orientation.toFloat())
    return layer
}

fun EditorState.retimeVideo(start: Boolean) {
    val layer = selected ?: return
    var newStart = if (start) timeMs else layer.startTime
    var newEnd = if (start) layer.endTime else scene.frameEnd(frame)
    if (layer.node.child("speedMap")?.isKeyframed != true) {
        val timing = VideoTiming(layer)
        val span = timing.mediaMs((layer.endTime - layer.startTime).toDouble()) - timing.mediaMs(0.0)
        val longest = (span / SLOWEST_SPEED).toInt()
        val shortest = ceil(span / FASTEST_SPEED).toInt()
        if (newEnd - newStart > longest) { if (start) newStart = newEnd - longest else newEnd = newStart + longest }
        if (newEnd - newStart < shortest) { if (start) newStart = newEnd - shortest else newEnd = newStart + shortest }
    }
    val duration = newEnd - newStart
    if (duration < 1 || !scene.showsAnyFrame(newStart, newEnd)) return
    edit { it.update(layer.id) { current -> current.retimedVideo(newStart, newEnd) } }
}

fun EditorState.setVideoSpeed(value: Float, original: Layer) {
    if (selectedId != original.id || value.isNaN() || original.remapped) return
    val speed = value.coerceIn(SPEED_UI_MIN, SPEED_UI_MAX)
    val changed = if (original.mediaTimed) original.withNormalSpeed(speed) else original.withLayerSpeed(speed)
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit("video-speed") { it.update(original.id) { changed } }
}

fun EditorState.setVideoSpeedAtPlayhead(value: Float, original: Layer) {
    if (selectedId != original.id || value.isNaN() || original.remapped) return
    val map = original.node.child("speedMap")
    if (map?.isKeyframed != true) {
        setVideoSpeed(value, original)
        return
    }
    val clamped = value.coerceIn(0f, FASTEST_SPEED)
    val speedVal = clamped.coerceAtLeast(0.00001f)
    val timing = VideoTiming(original)
    val local = (sampleMs - original.startTime).toDouble().coerceAtLeast(0.0)
    val mediaUs = (timing.mediaMs(local) * 1_000_000.0).toFloat()
    val keys = map.keyframes
    val targetFrame = scene.frameAt(sampleMs)
    val existingIdx = keys.indexOfFirst {
        scene.frameAt((original.startTime + timing.localMs(it.t.toDouble() / 1_000_000.0)).roundToInt()) == targetFrame
    }
    val updatedKeys = if (existingIdx >= 0) {
        keys.mapIndexed { idx, k -> if (idx == existingIdx) k.copy(v = speedVal.toString()) else k }
    } else {
        keys + app.absentmotion.model.Keyframe(mediaUs, speedVal.toString())
    }
    val changed = original.withVideoSpeedMap(map.withKeyframes(updatedKeys))
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit("video-speed") { it.update(original.id) { changed } }
}

fun EditorState.speedKeyframeFrames(layer: Layer? = selected): List<Int> {
    val target = layer ?: return emptyList()
    val keys = target.node.child("speedMap")?.keyframes.orEmpty()
    if (keys.isEmpty()) return emptyList()
    val timing = VideoTiming(target)
    return keys.map {
        scene.frameAt((target.startTime + timing.localMs(it.t.toDouble() / 1_000_000.0)).roundToInt())
    }.distinct().sorted()
}

fun EditorState.hasSpeedKeyframe(direction: Int): Boolean {
    val frames = speedKeyframeFrames()
    return if (direction < 0) frames.any { it < frame } else frames.any { it > frame }
}

fun EditorState.gotoSpeedKeyframe(direction: Int) {
    val frames = speedKeyframeFrames()
    val target = if (direction < 0) frames.lastOrNull { it < frame } else frames.firstOrNull { it > frame }
    if (target != null) frame = target
}

fun EditorState.applyTimeRemapPreset(preset: TimeRemapPreset) {
    val layer = selected ?: return
    if (layer.remapped) return
    if (preset.keys.isEmpty()) {
        val changed = layer.withVideoSpeedMap(XmlNode("speedMap", mapOf("value" to "1")))
        if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
        edit { it.update(layer.id) { changed } }
        return
    }
    val kfs = layer.buildSpeedMapFromPreset(preset.keys)
    val map = XmlNode("speedMap", mapOf("value" to "1")).withKeyframes(kfs)
    val changed = layer.withVideoSpeedMap(map)
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit { it.update(layer.id) { changed } }
}

fun EditorState.applySpeedCurve(points: List<CurvePoint>?) {
    val layer = selected ?: return
    val media = VideoTiming(layer).mediaMs((sampleMs - layer.startTime).toDouble())
    val inside = sampleMs in layer.startTime..layer.endTime
    val changed = layer.withSpeedCurve(points)
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit { it.update(layer.id) { current -> current.withSpeedCurve(points) } }
    val after = selected ?: return
    if (inside) frame = scene.frameAt(after.startTime + VideoTiming(after).localMs(media).roundToInt())
        .coerceIn(scene.frameAt(after.startTime), scene.frameAt(after.endTime))
}

val EditorState.keyLayer: Layer? get() = selected?.let {
    if (keyTarget?.ref == SpeedRef) it.atVideoTime(sampleMs, scene.fps) else it
}

internal fun EditorState.editKeyValue(key: Any? = null, change: (Layer) -> Layer) {
    if (keyTarget?.ref != SpeedRef) { editSelected(key, change); return }
    editSelected(key) { original ->
        val changed = change(original.atVideoTime(sampleMs, scene.fps))
        original.withVideoSpeedMap(changed.node.child("speedMap") ?: XmlNode("speedMap", mapOf("value" to (changed.node["speed"] ?: "1"))))
    }
}

fun EditorState.freezeFrame(seconds: Float) {
    val layer = selected ?: return
    val frozen = layer.withFreezeFrame(sampleMs, (seconds * 1000).toInt().coerceIn(100, 30_000), scene.fps) ?: return
    edit { it.update(layer.id) { frozen } }
}

fun EditorState.fitVideoStart() {
    val layer = selected ?: return
    if (!layer.mediaTimed) return
    restretchVideo(layer, layer.stretchedAt(startEdge = true, edge = timeMs))
}

fun EditorState.fitVideoEnd() {
    val layer = selected ?: return
    if (!layer.mediaTimed) return
    restretchVideo(layer, layer.stretchedAt(startEdge = false, edge = scene.frameEnd(frame)))
}

private fun EditorState.restretchVideo(original: Layer, changed: Layer) {
    if (changed.startTime == original.startTime && changed.endTime == original.endTime) return
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit { it.update(original.id) { changed } }
}

fun EditorState.convertTimeRemap() {
    val layer = selected ?: return
    if (!layer.speedable || layer.remapped) return
    val keyed = layer.node.child("speedMap")?.isKeyframed == true
    val speed = layer.normalSpeed().coerceIn(SPEED_UI_MIN, SPEED_UI_MAX)
    val changed = if (keyed) layer.withVideoSpeedMap(XmlNode("speedMap", mapOf("value" to formatNumber(speed))))
        else layer.withSpeedCurve(flatCurve(speed))
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit("speed-convert") { it.update(layer.id) { changed } }
}

fun EditorState.toggleReverse() {
    val layer = selected ?: return
    if (!layer.speedable) return
    val length = (layer.endTime - layer.startTime).coerceAtLeast(1)
    val remap = layer.node.child("timeRemap")
    val video = layer.mediaFill?.video == true
    val changed = when {
        remap?.get("autoReverse") == "true" -> layer.copy(node = layer.node.copy(children = layer.node.children.filterNot { it.name == "timeRemap" }))
        remap != null -> layer.withElement(RemapRef, remap.reversedInTime())
        else -> {
            val timing = VideoTiming(layer)
            val marks = layer.node.child("speedMap")?.keyframes.orEmpty().map { it.t.toDouble() }.filter { it.isFinite() }
            val locals = (listOf(0.0, length.toDouble()) + marks.map { timing.localMs(it) }).distinct().sorted()
            val keys = locals.map { local ->
                val valueMs = if (video) timing.mediaMs(length - local) else (length - local)
                XmlNode("kf", mapOf(
                    "t" to String.format(java.util.Locale.US, "%.6f", local / length),
                    "v" to formatNumber((valueMs / 1000.0).toFloat()),
                ))
            }
            layer.withElement(RemapRef, XmlNode("timeRemap", mapOf("autoReverse" to "true"), keys))
        }
    }
    if (!scene.showsAnyFrame(changed.startTime, changed.endTime)) return
    edit("speed-reverse") { it.update(layer.id) { changed } }
}

fun EditorState.turnOnRemap() = editSelected { layer ->
    val timing = VideoTiming(layer)
    val video = layer.mediaFill?.video == true
    val length = (layer.endTime - layer.startTime).toDouble()
    val keys = listOf(0.0, length).mapIndexed { i, local ->
        val valueMs = if (video) timing.mediaMs(local) else local
        XmlNode("kf", mapOf("t" to "$i", "v" to formatNumber((valueMs / 1000.0).toFloat())))
    }
    layer.withElement(RemapRef, XmlNode("timeRemap", children = keys))
}

fun EditorState.turnOffRemap() = editSelected { layer ->
    layer.copy(node = layer.node.copy(children = layer.node.children.filterNot { it.name == "timeRemap" }))
}

fun EditorState.reverseRemap() = editSelected { layer ->
    layer.node.child("timeRemap")?.let { layer.withElement(RemapRef, it.reversedInTime()) } ?: layer
}
