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

val DefaultGraphEasing = Easing("cubicBezier", listOf(0.00f, 0.00f, 1.00f, 1.00f))

val ZoomVelocityPresets: List<GraphPreset> = listOf(
    GraphPreset("velocity.default", "Default", DefaultGraphEasing, isBuiltIn = true),
    GraphPreset("velocity.snap-zoom-in", "Snap Zoom In", Easing("cubicBezier", listOf(0.06f, 0.94f, 0.16f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.smooth-zoom-out", "Smooth Zoom Out", Easing("cubicBezier", listOf(0.84f, 0.00f, 0.94f, 0.06f)), isBuiltIn = true),
    GraphPreset("velocity.beat-pull-back", "Beat Pull-Back", Easing("cubicBezier", listOf(0.38f, -0.36f, 0.20f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.overshoot-zoom", "Overshoot / Bounce Zoom", Easing("cubicBezier", listOf(0.15f, 1.26f, 0.28f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.elastic-pop", "Elastic Pop", Easing("cubicBezier", listOf(0.10f, 1.35f, 0.22f, 0.98f)), isBuiltIn = true),
    GraphPreset("velocity.hard-beat-slam", "Hard Beat Slam", Easing("cubicBezier", listOf(0.04f, 0.98f, 0.12f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.whip-zoom", "Whip Zoom", Easing("cubicBezier", listOf(0.75f, 0.00f, 0.20f, 1.00f)), isBuiltIn = true),
    GraphPreset("velocity.slow-drift-zoom", "Slow Drift Zoom", Easing("cubicBezier", listOf(0.25f, 0.10f, 0.25f, 1.00f)), isBuiltIn = true),
)

val TimeRemapGraphPresets: List<GraphPreset> = listOf(
    GraphPreset("remap.ae-velocity-snap", "AE Velocity Snap", Easing("cubicBezier", listOf(0.05f, 0.95f, 0.10f, 1.00f)), isBuiltIn = true),
    GraphPreset("remap.ae-whip-exit", "AE Whip Exit", Easing("cubicBezier", listOf(0.90f, 0.00f, 0.95f, 0.05f)), isBuiltIn = true),
    GraphPreset("remap.sharp-velocity-peak", "Sharp Velocity Peak", Easing("cubicBezier", listOf(0.85f, 0.00f, 0.15f, 1.00f)), isBuiltIn = true),
    GraphPreset("remap.smooth-twixtor-ease", "Smooth Twixtor Ease", Easing("cubicBezier", listOf(0.22f, 0.88f, 0.28f, 1.00f)), isBuiltIn = true),
    GraphPreset("remap.hard-beat-drop", "Hard Beat Drop", Easing("cubicBezier", listOf(0.02f, 0.98f, 0.05f, 1.00f)), isBuiltIn = true),
    GraphPreset("remap.exponential-in", "Exponential In", Easing("cubicBezier", listOf(0.75f, 0.00f, 0.95f, 0.15f)), isBuiltIn = true),
    GraphPreset("remap.smooth-s-ramp", "Smooth S-Ramp", Easing("cubicBezier", listOf(0.45f, 0.00f, 0.55f, 1.00f)), isBuiltIn = true),
    GraphPreset("remap.linear-reset", "Linear (Reset)", DefaultGraphEasing, isBuiltIn = true),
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
