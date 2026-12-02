package app.absentmotion.library

import app.absentmotion.model.Easing
import app.absentmotion.platform.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class GraphPreset(
    val id: String,
    val name: String,
    val easing: Easing,
    val isBuiltIn: Boolean = false,
)

val ZoomVelocityPresets: List<GraphPreset> = listOf(
    GraphPreset("velocity.snap-zoom-in", "Snap Zoom In", Easing("cubicBezier", listOf(0.08f, 0.92f, 0.18f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.smooth-zoom-out", "Smooth Zoom Out", Easing("cubicBezier", listOf(0.82f, 0.00f, 0.92f, 0.08f)), isBuiltIn = true),
    GraphPreset("velocity.beat-pull-back", "Beat Pull-Back", Easing("cubicBezier", listOf(0.36f, -0.32f, 0.22f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.overshoot-zoom", "Overshoot Zoom", Easing("cubicBezier", listOf(0.16f, 1.24f, 0.30f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.elastic-pop", "Elastic Pop", Easing("cubicBezier", listOf(0.12f, 1.32f, 0.24f, 0.98f)), isBuiltIn = true),
    GraphPreset("velocity.smooth-s-curve", "Smooth S-Curve", Easing("cubicBezier", listOf(0.42f, 0.00f, 0.58f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.expo-out", "Expo Out", Easing("cubicBezier", listOf(0.16f, 1.00f, 0.30f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.expo-in", "Expo In", Easing("cubicBezier", listOf(0.70f, 0.00f, 0.84f, 0.00f)), isBuiltIn = true),
)

object CustomGraphPresetStore {
    private val lock = Any()

    private fun storeFile(context: Context): File =
        File(File(context.filesDir, "presets"), "graph_presets.json")

    private fun readArray(context: Context): JSONArray {
        val file = storeFile(context)
        if (!file.isFile) return JSONArray()
        return runCatching { JSONArray(file.readText()) }.getOrElse { JSONArray() }
    }

    private fun writeArray(context: Context, array: JSONArray) {
        val file = storeFile(context)
        file.parentFile?.mkdirs()
        writeAtomically(file, array.toString(2))
    }

    fun list(context: Context): List<GraphPreset> = synchronized(lock) {
        val arr = readArray(context)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
                val easingStr = obj.optString("easing").takeIf { it.isNotBlank() } ?: continue
                val easing = Easing.parse(easingStr)
                add(GraphPreset(id = id, name = name, easing = easing, isBuiltIn = false))
            }
        }
    }

    fun save(context: Context, name: String, easing: Easing): GraphPreset = synchronized(lock) {
        val cleanName = name.trim().ifBlank { "Custom Curve" }
        val preset = GraphPreset(
            id = "custom.graph.${UUID.randomUUID()}",
            name = cleanName,
            easing = easing.copy(prefixes = emptyList()),
            isBuiltIn = false,
        )
        val arr = readArray(context)
        val next = JSONArray().apply {
            put(JSONObject().apply {
                put("id", preset.id)
                put("name", preset.name)
                put("easing", preset.easing.toString())
            })
            for (i in 0 until arr.length()) {
                put(arr.get(i))
            }
        }
        writeArray(context, next)
        preset
    }

    fun delete(context: Context, id: String) = synchronized(lock) {
        val arr = readArray(context)
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id") != id) next.put(obj)
        }
        writeArray(context, next)
    }
}
