package app.absentmotion.library

import android.content.ClipData
import android.content.ClipboardManager
import android.util.Base64
import app.absentmotion.export.ExportResult
import app.absentmotion.model.Scene
import app.absentmotion.model.TextPreset
import app.absentmotion.platform.Context
import app.absentmotion.platform.Toast
import app.absentmotion.platform.shareExport
import app.absentmotion.platform.stagedExportDir
import app.absentmotion.platform.stagedExportUri
import org.json.JSONObject
import java.io.File
import java.util.UUID

const val PRESET_CODE_PREFIX = "DXA_PRESET:"

sealed interface ImportedPreset {
    val title: String

    data class Layer(val id: String, override val title: String) : ImportedPreset
    data class Text(val preset: TextPreset) : ImportedPreset {
        override val title: String get() = preset.name
    }
}

fun exportPresetJson(preset: SavedPreset): String = JSONObject().apply {
    put("format", "dxa_preset_v1")
    put("kind", "layer")
    put("title", preset.title)
    preset.scene.node["category"]?.takeIf { it.isNotBlank() }?.let { put("category", it) }
    put("sceneXml", preset.scene.toXml())
}.toString(2)

fun exportTextPresetJson(preset: TextPreset): String = JSONObject().apply {
    put("format", "dxa_preset_v1")
    put("kind", "text")
    put("title", preset.name)
    put("preset", TextPresetStore.toJson(preset))
}.toString(2)

fun encodePresetCode(json: String): String {
    val compact = runCatching { JSONObject(json).toString() }.getOrElse { json }
    val b64 = Base64.encodeToString(compact.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    return "$PRESET_CODE_PREFIX$b64"
}

fun decodePresetInput(raw: String): JSONObject? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val jsonText = if (trimmed.startsWith(PRESET_CODE_PREFIX)) {
        val payload = trimmed.removePrefix(PRESET_CODE_PREFIX).trim()
        if (payload.isEmpty()) return null
        val bytes = runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull() ?: return null
        String(bytes, Charsets.UTF_8)
    } else {
        trimmed
    }
    return runCatching { JSONObject(jsonText) }.getOrNull()
}

fun importPresetFromText(context: Context, raw: String): ImportedPreset {
    val obj = decodePresetInput(raw) ?: throw IllegalArgumentException("Invalid preset code or JSON")
    val kind = obj.optString("kind")
    return when {
        kind == "text" || obj.has("preset") || obj.has("animator") -> {
            val presetObj = obj.optJSONObject("preset") ?: obj
            val parsed = TextPresetStore.fromJson(presetObj, null)
                ?: throw IllegalArgumentException("Invalid text preset JSON")
            val unique = parsed.copy(
                id = "custom.${UUID.randomUUID()}",
                name = obj.optString("title").takeIf { it.isNotBlank() } ?: parsed.name,
                isBuiltIn = false,
            )
            TextPresetStore.save(context, unique)
            ImportedPreset.Text(unique)
        }
        kind == "layer" || obj.has("sceneXml") -> {
            val xml = obj.optString("sceneXml").takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Missing preset scene data")
            val parsedScene = runCatching { Scene.parse(xml) }.getOrNull()
                ?.takeIf { it.layers.isNotEmpty() }
                ?: throw IllegalArgumentException("Invalid layer preset scene")
            val title = obj.optString("title").takeIf { it.isNotBlank() }
                ?: parsedScene.title.ifBlank { "Imported Preset" }
            val category = obj.optString("category").takeIf { it.isNotBlank() }
                ?: parsedScene.node["category"]
            var scene = parsedScene.withTitle(title)
            if (category != null) {
                scene = Scene(scene.node.with("category", category))
            }
            val id = PresetStore(context).save(scene)
            ImportedPreset.Layer(id, title)
        }
        else -> throw IllegalArgumentException("Unrecognized preset format")
    }
}

fun copyPresetCode(context: Context, title: String, json: String) {
    val code = encodePresetCode(json)
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("DXA Preset: $title", code))
    Toast.makeText(context, "Copied preset code to clipboard", Toast.LENGTH_SHORT).show()
}

fun sharePresetJsonFile(context: Context, title: String, json: String) {
    val dir = stagedExportDir(context) ?: context.getExternalFilesDir(null)
    if (dir == null) {
        Toast.makeText(context, "Unable to access export storage", Toast.LENGTH_SHORT).show()
        return
    }
    dir.mkdirs()
    val safeName = title.replace(Regex("[^a-zA-Z0-9._-]+"), "_").trim('_').ifBlank { "preset" }
    val file = File(dir, "$safeName.json")
    file.writeText(json, Charsets.UTF_8)
    val uri = stagedExportUri(context, file)
    shareExport(context, ExportResult(listOf(uri), "application/json", ""))
}
