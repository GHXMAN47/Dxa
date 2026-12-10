package app.absentmotion.compat

import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.effects.normalizeEffectTitle
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.platform.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class NovaPresetImportResult(
    val effects: List<XmlNode>,
    val matched: Int,
    val skipped: Int,
)

private const val MAX_ENTRY_BYTES = 4 * 1024 * 1024

internal fun isZipArchive(bytes: ByteArray): Boolean =
    bytes.size >= 4 &&
        bytes[0] == 0x50.toByte() &&
        bytes[1] == 0x4B.toByte() &&
        bytes[2] == 0x03.toByte() &&
        bytes[3] == 0x04.toByte()

internal fun extractNovaPresetPayloads(bytes: ByteArray): List<Pair<String, String>> {
    if (bytes.isEmpty()) return emptyList()
    if (!isZipArchive(bytes)) {
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (text.isEmpty()) return emptyList()
        val ext = if (text.startsWith("{") || text.startsWith("[")) "preset.json" else "preset.xml"
        return listOf(ext to text)
    }
    val entries = mutableListOf<Pair<String, String>>()
    runCatching {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val lower = entry.name.lowercase(Locale.US)
                    if (lower.endsWith(".xml") || lower.endsWith(".json")) {
                        val content = readBoundedUtf8(zis, MAX_ENTRY_BYTES)
                        if (content.isNotEmpty()) entries.add(entry.name to content)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
    return entries.sortedBy { (name, _) ->
        val base = name.substringAfterLast('/').lowercase(Locale.US)
        when (base) {
            "preset.xml" -> 0
            "project.xml" -> 1
            "preset.json" -> 2
            else -> if (base.endsWith(".xml")) 3 else 4
        }
    }
}

private fun readBoundedUtf8(input: ZipInputStream, maxBytes: Int): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (total < maxBytes) {
        val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
        if (n <= 0) break
        out.write(buf, 0, n)
        total += n
    }
    return out.toByteArray().toString(Charsets.UTF_8).trim()
}

private fun collectEffectNodes(node: XmlNode, out: MutableList<XmlNode>) {
    if (node.name == "effect") {
        out.add(node)
        return
    }
    for (child in node.children) {
        collectEffectNodes(child, out)
    }
}

private fun normAlnumLower(s: String): String =
    buildString(s.length) {
        for (ch in s) {
            if (ch in 'a'..'z' || ch in '0'..'9') append(ch)
            else if (ch in 'A'..'Z') append(ch + ('a' - 'A'))
        }
    }

internal fun resolveNovaEffectDefinition(
    rawId: String?,
    rawName: String?,
    catalog: EffectCatalog,
): EffectDefinition? {
    val cleanId = rawId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanId != null) {
        // 1. Exact ID match
        catalog.find(cleanId)?.let { return it }
        catalog.definitions.firstOrNull {
            it.novaId == cleanId || it.key == cleanId || it.id == "absent.$cleanId"
        }?.let { return it }

        // 2. Normalized alphanumeric lowercase match (with/without prefixes & "nova")
        val lower = cleanId.lowercase(Locale.US)
        val stripped = lower
            .removePrefix("absent.")
            .removePrefix("com.nv.node.video.")
            .removePrefix("com.nv.")
            .removePrefix("com.")
            .removePrefix("nv.")
            .removePrefix("nv_")
            .removePrefix("node.video.")
            .removePrefix("assetstore.")
            .removePrefix("nova.effect.")
            .removePrefix("nova.")
        val tail = lower.substringAfterLast('.')
        val normTail = normAlnumLower(tail)
        val idCandidates = linkedSetOf(
            normAlnumLower(cleanId),
            normAlnumLower(stripped),
            normTail,
        ).filter { it.isNotEmpty() }
        val expanded = linkedSetOf<String>()
        for (c in idCandidates) {
            expanded.add(c)
            expanded.add(c.removePrefix("nova"))
            expanded.add("nova$c")
            expanded.add("novanv$c")
            expanded.add("novanvnodevideoeffect$c")
            expanded.add("novanvnodevideoassetstore$c")
        }
        catalog.definitions.firstOrNull { def ->
            val dKey = normAlnumLower(def.key)
            val dId = normAlnumLower(def.id.removePrefix("absent."))
            val dNova = def.novaId?.let(::normAlnumLower)
            dKey in expanded || dId in expanded || (dNova != null && dNova in expanded)
        }?.let { return it }
    }

    // 3. Normalized display-name / alias match (case-insensitive, ignoring spaces/punctuation)
    val nameCandidates = listOfNotNull(
        rawName?.trim()?.takeIf { it.isNotEmpty() },
        cleanId?.substringAfterLast('.'),
    )
    for (candidate in nameCandidates) {
        val norm = normalizeEffectTitle(candidate)
        val normAn = normAlnumLower(candidate)
        if (norm.isEmpty() && normAn.isEmpty()) continue
        catalog.definitions.firstOrNull { def ->
            (norm.isNotEmpty() && normalizeEffectTitle(def.name) == norm) ||
                (normAn.isNotEmpty() && normAlnumLower(def.name) == normAn)
        }?.let { return it }
        catalog.definitions.firstOrNull { def ->
            def.aliases.any { alias ->
                (norm.isNotEmpty() && normalizeEffectTitle(alias) == norm) ||
                    (normAn.isNotEmpty() && normAlnumLower(alias) == normAn)
            }
        }?.let { return it }
    }
    return null
}

internal fun mergeNovaEffectWithDefinition(
    rawEffect: XmlNode,
    def: EffectDefinition,
    durationMs: Int,
): XmlNode {
    val base = def.instance(preset = null, lengthMs = durationMs)
    val rawParams = rawEffect.children.filter { it.name == "property" || it.name == "param" }
    val incomingByName = linkedMapOf<String, XmlNode>()
    val incomingByNorm = linkedMapOf<String, XmlNode>()
    val incomingByIndex = linkedMapOf<Int, XmlNode>()
    rawParams.forEachIndexed { idx, node ->
        val rawKey = node["name"] ?: node["id"] ?: node["key"]
        if (!rawKey.isNullOrBlank()) {
            incomingByName.putIfAbsent(rawKey, node)
            incomingByNorm.putIfAbsent(normAlnumLower(rawKey), node)
        }
        val explicitIdx = node["index"]?.toIntOrNull() ?: idx
        incomingByIndex.putIfAbsent(explicitIdx, node)
    }
    val paramMap = def.params.associateBy { it.id }
    val mergedChildren = base.children.mapIndexed { idx, prop ->
        val name = prop["name"] ?: return@mapIndexed prop
        val incoming = incomingByName[name]
            ?: incomingByNorm[normAlnumLower(name)]
            ?: incomingByIndex[idx]
            ?: return@mapIndexed prop
        val paramType = paramMap[name]?.type ?: prop["type"] ?: incoming["type"] ?: "float"
        val valAttr = incoming["value"] ?: incoming["default"] ?: incoming["val"]
        val updatedAttrs = buildMap {
            putAll(incoming.attrs)
            put("name", name)
            put("type", paramType)
            if (valAttr != null) put("value", valAttr)
        }
        val normalizedChildren = incoming.children.map { child ->
            if (child.name == "keyframe") normalizeNovaKeyframe(child) else child
        }
        incoming.copy(name = "property", attrs = updatedAttrs, children = normalizedChildren)
    }.toMutableList()
    val knownNames = base.children.mapNotNull { it["name"] }.toSet()
    for ((name, extra) in incomingByName) {
        if (name !in knownNames && (paramMap.containsKey(name) || extra.children.any { it.name == "kf" || it.name == "keyframe" })) {
            val paramType = paramMap[name]?.type ?: extra["type"] ?: "float"
            val normalizedChildren = extra.children.map { child ->
                if (child.name == "keyframe") normalizeNovaKeyframe(child) else child
            }
            mergedChildren.add(extra.copy(name = "property", attrs = extra.attrs + ("name" to name) + ("type" to paramType), children = normalizedChildren))
        }
    }
    val extraAttrs = buildMap {
        putAll(rawEffect.attrs)
        put("id", def.id)
    }
    return XmlNode("effect", extraAttrs, mergedChildren)
}

private fun jsonValueToXmlString(value: Any?): String? = when (value) {
    null, JSONObject.NULL -> null
    is Boolean -> if (value) "1" else "0"
    is Number -> formatFloats(floatArrayOf(value.toFloat()))
    is JSONArray -> (0 until value.length()).mapNotNull {
        (value.opt(it) as? Number)?.toFloat()
    }.takeIf { it.isNotEmpty() }?.let { formatFloats(it.toFloatArray()) }
    else -> value.toString().takeIf { it.isNotBlank() }
}

private fun parseJsonEffects(
    jsonText: String,
    catalog: EffectCatalog,
    durationMs: Int,
): Pair<List<XmlNode>, Int> {
    val parsed = mutableListOf<XmlNode>()
    var skipped = 0
    val items = mutableListOf<JSONObject>()
    val trimmed = jsonText.trim()
    if (trimmed.startsWith("[")) {
        val arr = JSONArray(trimmed)
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(items::add)
    } else if (trimmed.startsWith("{")) {
        val obj = JSONObject(trimmed)
        val arr = obj.optJSONArray("effects") ?: obj.optJSONArray("items")
        if (arr != null) {
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(items::add)
        } else {
            items.add(obj)
        }
    }
    for (obj in items) {
        val rawId = obj.optString("id").ifBlank { obj.optString("novaId") }.ifBlank { obj.optString("effectId") }
        val rawName = obj.optString("name").ifBlank { obj.optString("label") }
        val def = resolveNovaEffectDefinition(rawId, rawName, catalog)
        if (def == null) {
            skipped++
            continue
        }
        val paramsObj = obj.optJSONObject("params") ?: obj.optJSONObject("properties") ?: JSONObject()
        val propNodes = mutableListOf<XmlNode>()
        val keys = paramsObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = jsonValueToXmlString(paramsObj.opt(k)) ?: continue
            val pType = def.params.firstOrNull { it.id == k }?.type ?: "float"
            propNodes.add(XmlNode("property", mapOf("name" to k, "type" to pType, "value" to v)))
        }
        val rawNode = XmlNode("effect", mapOf("id" to def.id), propNodes)
        parsed.add(mergeNovaEffectWithDefinition(rawNode, def, durationMs))
    }
    return parsed to skipped
}

fun parseNovaPresetEffects(
    context: Context,
    bytes: ByteArray,
    catalog: EffectCatalog,
    layer: Layer,
    sceneWidth: Float = 1080f,
    sceneHeight: Float = 1080f,
): NovaPresetImportResult {
    val payloads = extractNovaPresetPayloads(bytes)
    if (payloads.isEmpty()) return NovaPresetImportResult(emptyList(), 0, 0)

    val durationMs = (layer.endTime - layer.startTime).coerceAtLeast(1)
    val migration = runCatching { EffectMigration.read(context, catalog) }.getOrNull()
    val applied = mutableListOf<XmlNode>()
    var skipped = 0

    for ((name, content) in payloads) {
        if (name.lowercase(Locale.US).endsWith(".json") || content.startsWith("{") || content.startsWith("[")) {
            runCatching {
                val (jsonEffects, jsonSkipped) = parseJsonEffects(content, catalog, durationMs)
                applied.addAll(jsonEffects)
                skipped += jsonSkipped
            }.onFailure { skipped++ }
            continue
        }

        val root = runCatching { XmlNode.parse(content) }.getOrNull()
        if (root == null) {
            skipped++
            continue
        }
        val rawEffects = mutableListOf<XmlNode>()
        collectEffectNodes(root, rawEffects)
        if (rawEffects.isEmpty()) continue

        val migratedEffects = if (migration != null) {
            runCatching {
                val layerWrapper = layer.node.copy(children = rawEffects)
                val sceneWrapper = XmlNode(
                    "scene",
                    mapOf("width" to formatFloats(floatArrayOf(sceneWidth)), "height" to formatFloats(floatArrayOf(sceneHeight))),
                    listOf(layerWrapper),
                )
                val migrated = migration.migrate(Scene(sceneWrapper))
                val out = mutableListOf<XmlNode>()
                collectEffectNodes(migrated.scene.node, out)
                out
            }.getOrDefault(rawEffects)
        } else rawEffects

        for (eff in migratedEffects) {
            val def = resolveNovaEffectDefinition(eff["id"], eff["label"] ?: eff["name"], catalog)
            if (def == null) {
                skipped++
                continue
            }
            applied.add(mergeNovaEffectWithDefinition(eff, def, durationMs))
        }
    }

    return NovaPresetImportResult(effects = applied, matched = applied.size, skipped = skipped)
}

private fun normalizeNovaKeyframe(kf: XmlNode): XmlNode {
    val tRaw = kf["t"] ?: kf["time"] ?: "0"
    val tFloat = tRaw.toFloatOrNull() ?: 0f
    // If time looks like milliseconds (> 60) or already normalized, keep; if small seconds/ms, preserve as string
    val tNorm = kf["t"] ?: formatFloats(floatArrayOf(if (tFloat > 100f) tFloat / 1000f else tFloat))
    val v = kf["v"] ?: kf["value"] ?: kf["val"] ?: "0"
    val e = kf["e"] ?: kf["easing"]
    val attrs = buildMap {
        put("t", tNorm)
        put("v", v)
        if (!e.isNullOrBlank()) put("e", e)
    }
    return XmlNode("kf", attrs, emptyList())
}

private fun parseNovaTimeMs(raw: String?, defaultMs: Int): Int {
    if (raw.isNullOrBlank()) return defaultMs
    val f = raw.trim().toFloatOrNull() ?: return defaultMs
    return if (raw.contains('.') && f in 0f..600f) (f * 1000f).toInt() else f.toInt()
}

internal fun isNovaProjectXml(root: XmlNode): Boolean =
    root.name in setOf("project", "timeline", "nova", "nvproject") ||
        root.children.any { it.name in setOf("timeline", "track", "clip", "node") }

internal fun isNovaPresetXml(root: XmlNode): Boolean =
    !isNovaProjectXml(root) && (
        root.name in setOf("preset", "effect", "effects") ||
            root["preset"] == "true" ||
            root.children.any { it.name == "preset" || it.name == "effect" }
        )

private fun collectNovaClips(node: XmlNode, out: MutableList<XmlNode>) {
    if (node.name in setOf("clip", "node", "layer", "shape", "text", "image", "video", "audio", "nullobj")) {
        out.add(node)
        return
    }
    for (child in node.children) {
        collectNovaClips(child, out)
    }
}

private fun convertNovaClipToLayer(
    clip: XmlNode,
    index: Int,
    catalog: EffectCatalog,
    defaultDurationMs: Int,
    sceneWidth: Int,
    sceneHeight: Int,
): XmlNode {
    val startMs = parseNovaTimeMs(clip["startTime"] ?: clip["start"] ?: clip["in"], 0).coerceAtLeast(0)
    val durMs = parseNovaTimeMs(clip["duration"], defaultDurationMs).coerceAtLeast(1)
    val endMs = parseNovaTimeMs(clip["endTime"] ?: clip["end"] ?: clip["out"], startMs + durMs).coerceAtLeast(startMs + 1)
    val layerDuration = (endMs - startMs).coerceAtLeast(1)

    val rawKind = (clip["type"] ?: clip["kind"] ?: clip.name).lowercase(Locale.US)
    val tag = when (rawKind) {
        "text", "title" -> "text"
        "image", "photo", "sprite" -> "image"
        "video" -> "video"
        "audio", "sound" -> "audio"
        "null", "nullobj", "group", "container" -> "nullobj"
        else -> "shape"
    }

    val rawEffects = mutableListOf<XmlNode>()
    collectEffectNodes(clip, rawEffects)
    val resolvedEffects = rawEffects.mapNotNull { eff ->
        val def = resolveNovaEffectDefinition(eff["id"] ?: eff["effectId"], eff["label"] ?: eff["name"], catalog)
            ?: return@mapNotNull null
        mergeNovaEffectWithDefinition(eff, def, layerDuration)
    }

    val transformChild = clip.children.firstOrNull { it.name == "transform" }
    val transformChildren = mutableListOf<XmlNode>()
    if (transformChild != null) {
        for (c in transformChild.children) {
            when (c.name) {
                "location", "position", "pos" -> transformChildren.add(
                    c.copy(name = "location", attrs = c.attrs + ("value" to (c["value"] ?: "${sceneWidth / 2f},${sceneHeight / 2f},0")), children = c.children.map { if (it.name == "keyframe") normalizeNovaKeyframe(it) else it }),
                )
                "scale", "rotation", "pivot", "opacity" -> transformChildren.add(
                    c.copy(children = c.children.map { if (it.name == "keyframe") normalizeNovaKeyframe(it) else it }),
                )
            }
        }
    }
    if (transformChildren.none { it.name == "location" }) {
        transformChildren.add(0, XmlNode("location", mapOf("value" to "${sceneWidth / 2f},${sceneHeight / 2f},0"), emptyList()))
    }
    val dxaTransform = XmlNode("transform", emptyMap(), transformChildren)

    val layerAttrs = buildMap {
        put("id", clip["id"] ?: (index + 1).toString())
        put("label", clip["name"] ?: clip["label"] ?: "Layer ${index + 1}")
        put("startTime", startMs.toString())
        put("endTime", endMs.toString())
        if (tag == "shape") {
            put("s", clip["s"] ?: ".rect")
            put("fillType", clip["fillType"] ?: "color")
        }
        clip["src"]?.let { put("src", it) }
        clip["text"]?.let { put("text", it) }
    }

    val children = buildList {
        add(dxaTransform)
        if (tag == "shape") {
            add(XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "${sceneWidth / 2f},${sceneHeight / 2f}"), emptyList()))
        }
        addAll(resolvedEffects)
    }
    return XmlNode(tag, layerAttrs, children)
}

internal fun convertNovaProjectToScene(
    root: XmlNode,
    catalog: EffectCatalog,
    titleFallback: String = "Nova Project",
): Scene {
    val width = (root["width"]?.toIntOrNull() ?: 1080).coerceIn(16, 16384)
    val height = (root["height"]?.toIntOrNull() ?: 1920).coerceIn(16, 16384)
    val fps = (root["fps"]?.toIntOrNull() ?: 30).coerceIn(1, 240)
    val title = (root["title"] ?: root["name"] ?: titleFallback).ifBlank { titleFallback }
    val explicitTotal = parseNovaTimeMs(root["totalTime"] ?: root["duration"], 0)

    val clips = mutableListOf<XmlNode>()
    collectNovaClips(root, clips)
    val layers = if (clips.isNotEmpty()) {
        clips.mapIndexed { idx, clip -> convertNovaClipToLayer(clip, idx, catalog, (explicitTotal.takeIf { it > 0 } ?: 5000), width, height) }
    } else {
        // Fallback: project root has direct <effect> nodes
        val directEffects = mutableListOf<XmlNode>()
        collectEffectNodes(root, directEffects)
        val dur = explicitTotal.takeIf { it > 0 } ?: 5000
        val resolved = directEffects.mapNotNull { eff ->
            val def = resolveNovaEffectDefinition(eff["id"] ?: eff["effectId"], eff["label"] ?: eff["name"], catalog) ?: return@mapNotNull null
            mergeNovaEffectWithDefinition(eff, def, dur)
        }
        listOf(
            XmlNode(
                "shape",
                mapOf("id" to "1", "label" to title, "startTime" to "0", "endTime" to dur.toString(), "s" to ".rect", "fillType" to "color"),
                listOf(
                    XmlNode("transform", emptyMap(), listOf(XmlNode("location", mapOf("value" to "${width / 2f},${height / 2f},0"), emptyList()))),
                    XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "${width / 2f},${height / 2f}"), emptyList()),
                ) + resolved,
            ),
        )
    }

    val maxEnd = layers.maxOfOrNull { it["endTime"]?.toIntOrNull() ?: 0 } ?: 0
    val totalTime = maxOf(explicitTotal, maxEnd, 1000)
    val sceneNode = XmlNode(
        "scene",
        mapOf(
            "title" to title,
            "width" to width.toString(),
            "height" to height.toString(),
            "fps" to fps.toString(),
            "totalTime" to totalTime.toString(),
            "bgcolor" to (root["bgcolor"] ?: "#ff000000"),
        ),
        layers,
    )
    return Scene(sceneNode)
}

internal fun convertNovaPresetToScene(
    root: XmlNode,
    catalog: EffectCatalog,
    titleFallback: String = "Nova Preset",
): Scene {
    val title = (root["title"] ?: root["name"] ?: titleFallback).ifBlank { titleFallback }
    val dur = parseNovaTimeMs(root["totalTime"] ?: root["duration"], 3000).coerceAtLeast(1000)
    val rawEffects = mutableListOf<XmlNode>()
    collectEffectNodes(root, rawEffects)
    val resolved = rawEffects.mapNotNull { eff ->
        val def = resolveNovaEffectDefinition(eff["id"] ?: eff["effectId"], eff["label"] ?: eff["name"], catalog) ?: return@mapNotNull null
        mergeNovaEffectWithDefinition(eff, def, dur)
    }
    val layer = XmlNode(
        "shape",
        mapOf("id" to "1", "label" to title, "startTime" to "0", "endTime" to dur.toString(), "s" to ".rect", "fillType" to "color"),
        listOf(
            XmlNode("transform", emptyMap(), listOf(XmlNode("location", mapOf("value" to "540,960,0"), emptyList()))),
            XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "540,960"), emptyList()),
        ) + resolved,
    )
    return Scene(
        XmlNode(
            "scene",
            mapOf("title" to title, "width" to "1080", "height" to "1920", "fps" to "30", "totalTime" to dur.toString(), "preset" to "true"),
            listOf(layer),
        ),
    )
}

internal fun parseNovaJsonPresetScene(
    jsonText: String,
    catalog: EffectCatalog,
    titleFallback: String = "Nova Preset",
): Scene? {
    val (effects, _) = runCatching { parseJsonEffects(jsonText, catalog, 3000) }.getOrNull() ?: return null
    if (effects.isEmpty()) return null
    val title = runCatching { JSONObject(jsonText).optString("name").ifBlank { JSONObject(jsonText).optString("title") } }.getOrNull()?.ifBlank { titleFallback } ?: titleFallback
    val layer = XmlNode(
        "shape",
        mapOf("id" to "1", "label" to title, "startTime" to "0", "endTime" to "3000", "s" to ".rect", "fillType" to "color"),
        listOf(
            XmlNode("transform", emptyMap(), listOf(XmlNode("location", mapOf("value" to "540,960,0"), emptyList()))),
            XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "540,960"), emptyList()),
        ) + effects,
    )
    return Scene(
        XmlNode(
            "scene",
            mapOf("title" to title, "width" to "1080", "height" to "1920", "fps" to "30", "totalTime" to "3000", "preset" to "true"),
            listOf(layer),
        ),
    )
}
