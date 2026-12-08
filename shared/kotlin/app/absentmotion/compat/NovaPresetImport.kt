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

private fun findDefinition(
    rawId: String?,
    rawName: String?,
    catalog: EffectCatalog,
): EffectDefinition? {
    val cleanId = rawId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanId != null) {
        catalog.find(cleanId)?.let { return it }
        catalog.definitions.firstOrNull {
            it.novaId == cleanId || it.key == cleanId || it.id == "absent.$cleanId"
        }?.let { return it }
        val tail = cleanId.substringAfterLast('.')
        catalog.definitions.firstOrNull {
            it.key == tail || it.key == "nova$tail"
        }?.let { return it }
    }
    val candidates = listOfNotNull(rawName?.trim()?.takeIf { it.isNotEmpty() }, cleanId?.substringAfterLast('.'))
    for (candidate in candidates) {
        val norm = normalizeEffectTitle(candidate)
        if (norm.isEmpty()) continue
        catalog.definitions.firstOrNull { normalizeEffectTitle(it.name) == norm }?.let { return it }
        catalog.definitions.firstOrNull { def ->
            def.aliases.any { normalizeEffectTitle(it) == norm }
        }?.let { return it }
    }
    return null
}

private fun mergeWithDefinition(
    rawEffect: XmlNode,
    def: EffectDefinition,
    durationMs: Int,
): XmlNode {
    val base = def.instance(preset = null, lengthMs = durationMs)
    val incomingProps = rawEffect.children.filter { it.name == "property" && it["name"] != null }
        .associateBy { it["name"]!! }
    val paramMap = def.params.associateBy { it.id }
    val mergedChildren = base.children.map { prop ->
        val name = prop["name"] ?: return@map prop
        val incoming = incomingProps[name] ?: return@map prop
        val paramType = paramMap[name]?.type ?: prop["type"] ?: incoming["type"] ?: "float"
        incoming.copy(attrs = incoming.attrs + ("name" to name) + ("type" to paramType))
    }.toMutableList()
    val knownNames = base.children.mapNotNull { it["name"] }.toSet()
    for ((name, extra) in incomingProps) {
        if (name !in knownNames && (paramMap.containsKey(name) || extra.children.any { it.name == "kf" })) {
            mergedChildren.add(extra)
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
        val def = findDefinition(rawId, rawName, catalog)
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
        parsed.add(mergeWithDefinition(rawNode, def, durationMs))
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
            val def = findDefinition(eff["id"], eff["label"] ?: eff["name"], catalog)
            if (def == null) {
                skipped++
                continue
            }
            applied.add(mergeWithDefinition(eff, def, durationMs))
        }
    }

    return NovaPresetImportResult(effects = applied, matched = applied.size, skipped = skipped)
}
