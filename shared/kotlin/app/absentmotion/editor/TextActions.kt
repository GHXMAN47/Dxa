package app.absentmotion.editor

import app.absentmotion.model.Layer
import app.absentmotion.model.XmlNode
import app.absentmotion.model.withContent

fun EditorState.addText() {
    val id = Layer.newId()
    val layer = Layer(XmlNode("text", linkedMapOf("id" to "$id",
        "startTime" to "${scene.frameStart(frame)}", "endTime" to "${scene.endTimeFor(frame, settings.defaultLayerDuration * 1000)}",
        "fillType" to "color", "mediaFillMode" to "fill", "size" to "18.000000",
        "font" to "googlefonts?name=Roboto&weight=400", "wrapWidth" to "512", "align" to "left", "textMetrics" to "pixel")))
        .withTransform("location", scene.width / 2f, scene.height / 2f, 0f)
        .withFill("color", 0xFF7F7F7F.toInt()).withContent("")
    edit { it.add(layer) }
    selectedId = id
    addOpen = false
    panel = EditorPanel.EditText
}

fun EditorState.addTextLines(lines: List<String>): Int {
    val clean = lines.map { it.trim() }.filter { it.isNotEmpty() }
    if (clean.isEmpty()) return 0
    val durationMs = (settings.defaultLayerDuration.coerceAtLeast(1) * 1000).coerceAtLeast(1000)
    var cursorMs = scene.frameStart(frame)
    val created = ArrayList<Layer>(clean.size)
    for (line in clean) {
        val start = scene.frameStart(scene.frameAt(cursorMs))
        val end = scene.endTimeFor(scene.frameAt(start), durationMs)
        val id = Layer.newId()
        created += Layer(XmlNode("text", linkedMapOf(
            "id" to "$id",
            "label" to line.take(28),
            "startTime" to "$start",
            "endTime" to "$end",
            "fillType" to "color",
            "mediaFillMode" to "fill",
            "size" to "18.000000",
            "font" to "googlefonts?name=Roboto&weight=400",
            "wrapWidth" to "512",
            "align" to "center",
            "textMetrics" to "pixel",
        ))).withTransform("location", scene.width / 2f, scene.height / 2f, 0f)
            .withFill("color", 0xFFFFFFFF.toInt())
            .withContent(line)
        cursorMs = end
    }
    edit { s -> created.fold(s) { acc, layer -> acc.add(layer) } }
    selectedId = created.first().id
    addOpen = false
    return created.size
}
