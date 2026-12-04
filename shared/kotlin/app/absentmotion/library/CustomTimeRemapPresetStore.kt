package app.absentmotion.library

import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.keyframes
import app.absentmotion.platform.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class TimeRemapKey(
    val u: Float,
    val speed: Float,
    val easing: String? = null,
)

data class TimeRemapPreset(
    val id: String,
    val name: String,
    val keys: List<TimeRemapKey>,
    val isBuiltIn: Boolean = false,
)

private const val AE_EXPO_OUT = "cubicBezier 0.05 0.95 0.10 1.00"
private const val AE_BELL_IN = "cubicBezier 0.85 0.00 0.15 1.00"
private const val AE_WHIP_OUT = "cubicBezier 0.90 0.00 0.95 0.05"
private const val AE_S_RAMP = "cubicBezier 0.45 0.00 0.55 1.00"
private const val AE_EXPO_IN = "cubicBezier 0.75 0.00 0.95 0.15"

val AeTimeRemapPresets: List<TimeRemapPreset> = listOf(
    TimeRemapPreset(
        id = "ae.remap.normal",
        name = "Normal (1x)",
        keys = emptyList(),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.velocity-hit",
        name = "AE Velocity Hit",
        keys = listOf(
            TimeRemapKey(0.00f, 4.50f),
            TimeRemapKey(0.22f, 0.25f, AE_EXPO_OUT),
            TimeRemapKey(0.78f, 0.25f),
            TimeRemapKey(1.00f, 1.00f, AE_S_RAMP),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.twixtor-dip",
        name = "Twixtor Slow Dip",
        keys = listOf(
            TimeRemapKey(0.00f, 1.50f),
            TimeRemapKey(0.40f, 0.20f, AE_BELL_IN),
            TimeRemapKey(0.60f, 0.20f),
            TimeRemapKey(1.00f, 1.50f, AE_BELL_IN),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.whip-in",
        name = "Whip In",
        keys = listOf(
            TimeRemapKey(0.00f, 6.00f),
            TimeRemapKey(0.20f, 0.35f, AE_EXPO_OUT),
            TimeRemapKey(1.00f, 0.35f),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.whip-out",
        name = "Whip Out",
        keys = listOf(
            TimeRemapKey(0.00f, 0.35f),
            TimeRemapKey(0.80f, 0.35f),
            TimeRemapKey(1.00f, 6.00f, AE_WHIP_OUT),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.beat-drop-freeze",
        name = "Beat Drop Freeze",
        keys = listOf(
            TimeRemapKey(0.00f, 3.50f),
            TimeRemapKey(0.28f, 0.00f, AE_EXPO_OUT),
            TimeRemapKey(0.40f, 0.00f),
            TimeRemapKey(0.55f, 0.30f, AE_S_RAMP),
            TimeRemapKey(1.00f, 0.30f),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.montage-double",
        name = "Montage Double-Hit",
        keys = listOf(
            TimeRemapKey(0.00f, 4.00f),
            TimeRemapKey(0.18f, 0.25f, AE_EXPO_OUT),
            TimeRemapKey(0.42f, 0.25f),
            TimeRemapKey(0.52f, 4.00f, AE_EXPO_IN),
            TimeRemapKey(0.70f, 0.25f, AE_EXPO_OUT),
            TimeRemapKey(1.00f, 0.25f),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.flash-cut",
        name = "Flash Cut (S-Curve)",
        keys = listOf(
            TimeRemapKey(0.00f, 5.00f),
            TimeRemapKey(0.25f, 0.30f, AE_S_RAMP),
            TimeRemapKey(0.75f, 0.30f),
            TimeRemapKey(1.00f, 5.00f, AE_S_RAMP),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.j-ramp",
        name = "J-Ramp",
        keys = listOf(
            TimeRemapKey(0.00f, 0.30f),
            TimeRemapKey(0.45f, 0.30f),
            TimeRemapKey(1.00f, 4.50f, AE_EXPO_IN),
        ),
        isBuiltIn = true,
    ),
    TimeRemapPreset(
        id = "ae.remap.hero-slowmo",
        name = "Hero Slow-Mo (0.25x)",
        keys = listOf(
            TimeRemapKey(0.00f, 1.20f),
            TimeRemapKey(0.20f, 0.25f, AE_S_RAMP),
            TimeRemapKey(0.80f, 0.25f),
            TimeRemapKey(1.00f, 1.20f, AE_S_RAMP),
        ),
        isBuiltIn = true,
    ),
)

fun Layer.extractTimeRemapKeys(): List<TimeRemapKey> {
    val map = node.child("speedMap") ?: return emptyList()
    val keys: List<Keyframe> = map.keyframes
    if (keys.isEmpty()) return emptyList()
    val firstT: Float = keys.first().t
    val lastT: Float = keys.last().t
    val span: Float = (lastT - firstT).takeIf { it > 1f } ?: 1f
    return keys.mapIndexed { idx: Int, kf: Keyframe ->
        val u = if (keys.size == 1) 0f else ((kf.t - firstT) / span).coerceIn(0f, 1f)
        val spd = (kf.v.toFloatOrNull() ?: 1f).coerceIn(0f, 10f)
        TimeRemapKey(u = u, speed = spd, easing = if (idx == 0) null else kf.e)
    }
}

fun Layer.buildSpeedMapFromPreset(keys: List<TimeRemapKey>): List<Keyframe> {
    if (keys.isEmpty()) return emptyList()
    val fill = mediaFill
    val inMs = fill?.inTime ?: 0
    val outMs = fill?.outTime?.takeIf { it > inMs } ?: (inMs + (endTime - startTime).coerceAtLeast(100))
    val spanUs = (outMs - inMs).toFloat() * 1000f
    return keys.sortedBy { it.u }.mapIndexed { idx, k ->
        val tUs = inMs * 1000f + k.u.coerceIn(0f, 1f) * spanUs
        val spd = k.speed.coerceIn(0f, 10f).coerceAtLeast(0.00001f)
        Keyframe(t = tUs, v = spd.toString(), e = if (idx == 0) null else k.easing)
    }
}

object CustomTimeRemapPresetStore {
    private val lock = Any()

    private fun storeFile(context: Context): File =
        File(File(context.filesDir, "presets"), "time_remap_presets.json")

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

    fun list(context: Context): List<TimeRemapPreset> = synchronized(lock) {
        val arr = readArray(context)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
                val keysArr = obj.optJSONArray("keys") ?: continue
                val keys = buildList {
                    for (j in 0 until keysArr.length()) {
                        val kObj = keysArr.optJSONObject(j) ?: continue
                        val u = kObj.optDouble("u", 0.0).toFloat().coerceIn(0f, 1f)
                        val speed = kObj.optDouble("speed", 1.0).toFloat().coerceIn(0f, 10f)
                        val easing = kObj.optString("easing").takeIf { it.isNotBlank() }
                        add(TimeRemapKey(u = u, speed = speed, easing = easing))
                    }
                }
                add(TimeRemapPreset(id = id, name = name, keys = keys, isBuiltIn = false))
            }
        }
    }

    fun save(context: Context, name: String, keys: List<TimeRemapKey>): TimeRemapPreset = synchronized(lock) {
        val cleanName = name.trim().ifBlank { "Custom Remap" }
        val preset = TimeRemapPreset(
            id = "custom.remap.${UUID.randomUUID()}",
            name = cleanName,
            keys = keys,
            isBuiltIn = false,
        )
        val arr = readArray(context)
        val next = JSONArray().apply {
            put(JSONObject().apply {
                put("id", preset.id)
                put("name", preset.name)
                put("keys", JSONArray().apply {
                    keys.forEach { k ->
                        put(JSONObject().apply {
                            put("u", k.u.toDouble())
                            put("speed", k.speed.toDouble())
                            if (!k.easing.isNullOrBlank()) put("easing", k.easing)
                        })
                    }
                })
            })
            for (i in 0 until arr.length()) {
                put(arr.get(i))
            }
        }
        writeArray(context, next)
        preset
    }

    fun rename(context: Context, id: String, newName: String) = synchronized(lock) {
        val cleanName = newName.trim().takeIf { it.isNotBlank() } ?: return@synchronized
        val arr = readArray(context)
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id") == id) obj.put("name", cleanName)
            next.put(obj)
        }
        writeArray(context, next)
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
