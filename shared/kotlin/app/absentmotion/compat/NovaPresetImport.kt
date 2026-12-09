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
        incoming.copy(name = "property", attrs = updatedAttrs)
    }.toMutableList()
    val knownNames = base.children.mapNotNull { it["name"] }.toSet()
    for ((name, extra) in incomingByName) {
        if (name !in knownNames && (paramMap.containsKey(name) || extra.children.any { it.name == "kf" })) {
            val paramType = paramMap[name]?.type ?: extra["type"] ?: "float"
            mergedChildren.add(extra.copy(name = "property", attrs = extra.attrs + ("name" to name) + ("type" to paramType)))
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
