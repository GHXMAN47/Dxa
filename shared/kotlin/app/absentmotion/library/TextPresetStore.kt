package app.absentmotion.library

import app.absentmotion.model.Keyframe
import app.absentmotion.model.RangeSelector
import app.absentmotion.model.TextAnimator
import app.absentmotion.model.TextAnimatorShape
import app.absentmotion.model.TextPreset
import app.absentmotion.model.TextPresets
import app.absentmotion.platform.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persists user edits to built-in Text Animator presets (overrides) and
 * user-created custom Text Animator presets in `<filesDir>/presets/text_presets.json`.
 */
object TextPresetStore {
    private val lock = Any()

    private fun storeFile(context: Context): File =
        File(File(context.filesDir, "presets"), "text_presets.json")

    private fun readRoot(context: Context): JSONObject {
        val file = storeFile(context)
        if (!file.isFile) return JSONObject()
        return runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
    }

    private fun writeRoot(context: Context, root: JSONObject) {
        val file = storeFile(context)
        file.parentFile?.mkdirs()
        writeAtomically(file, root.toString(2))
    }

    fun list(context: Context): List<TextPreset> = synchronized(lock) {
        val root = readRoot(context)
        val overrides = root.optJSONObject("overrides")
        val builtIns = TextPresets.map { factory ->
            val ov = overrides?.optJSONObject(factory.id)
            if (ov != null) fromJson(ov, factory) ?: factory else factory
        }
        val customArr = root.optJSONArray("custom") ?: JSONArray()
        val customs = buildList {
            for (i in 0 until customArr.length()) {
                val obj = customArr.optJSONObject(i) ?: continue
                fromJson(obj, null)?.let(::add)
            }
        }
        builtIns + customs
    }

    fun isOverridden(context: Context, id: String): Boolean = synchronized(lock) {
        readRoot(context).optJSONObject("overrides")?.has(id) == true
    }

    fun save(context: Context, preset: TextPreset) = synchronized(lock) {
        val root = readRoot(context)
        if (preset.isBuiltIn) {
            val overrides = root.optJSONObject("overrides") ?: JSONObject()
            overrides.put(preset.id, toJson(preset))
            root.put("overrides", overrides)
        } else {
            val custom = root.optJSONArray("custom") ?: JSONArray()
            val next = JSONArray()
            var replaced = false
            for (i in 0 until custom.length()) {
                val item = custom.optJSONObject(i) ?: continue
                if (item.optString("id") == preset.id) {
                    next.put(toJson(preset))
                    replaced = true
                } else {
                    next.put(item)
                }
            }
            if (!replaced) next.put(toJson(preset))
            root.put("custom", next)
        }
        writeRoot(context, root)
    }

    fun saveAsNew(context: Context, preset: TextPreset, newName: String): TextPreset = synchronized(lock) {
        val created = preset.copy(
            id = "custom.${UUID.randomUUID()}",
            name = newName.ifBlank { "${preset.name} Copy" },
            isBuiltIn = false,
        )
        save(context, created)
        created
    }

    fun reset(context: Context, id: String) = synchronized(lock) {
        val root = readRoot(context)
        val overrides = root.optJSONObject("overrides") ?: return@synchronized
        if (overrides.has(id)) {
            overrides.remove(id)
            root.put("overrides", overrides)
            writeRoot(context, root)
        }
    }

    fun deleteCustom(context: Context, id: String) = synchronized(lock) {
        val root = readRoot(context)
        val custom = root.optJSONArray("custom") ?: return@synchronized
        val next = JSONArray()
        for (i in 0 until custom.length()) {
            val item = custom.optJSONObject(i) ?: continue
            if (item.optString("id") != id) next.put(item)
        }
        root.put("custom", next)
        writeRoot(context, root)
    }

    internal fun toJson(p: TextPreset): JSONObject {
        val a = p.animator
        val rs = a.rangeSelector
        return JSONObject().apply {
            put("id", p.id)
            put("category", p.category)
            put("name", p.name)
            put("isBuiltIn", p.isBuiltIn)
            put("perCharacter3D", p.perCharacter3D)
            put("rangeSelector", JSONObject().apply {
                put("start", rs.start.toDouble())
                put("end", rs.end.toDouble())
                put("offset", rs.offset.toDouble())
                put("shape", rs.shape.name)
                put("randomizeOrder", rs.randomizeOrder)
            })
            put("animator", JSONObject().apply {
                a.position?.let { put("position", floatsToJson(it)) }
                a.scale?.let { put("scale", floatsToJson(it)) }
                a.rotation?.let { put("rotation", floatsToJson(it)) }
                a.opacity?.let { put("opacity", it.toDouble()) }
                a.trackingAmount?.let { put("trackingAmount", it.toDouble()) }
                a.blurX?.let { put("blurX", it.toDouble()) }
                a.blurY?.let { put("blurY", it.toDouble()) }
                a.fillColor?.let { put("fillColor", it) }
                a.flickerAmount?.let { put("flickerAmount", it.toDouble()) }
                a.flickerSpeed?.let { put("flickerSpeed", it.toDouble()) }
            })
            p.offsetKeyframes?.let { put("offsetKeyframes", keyframesToJson(it)) }
            p.startKeyframesSeconds?.let { put("startKeyframesSeconds", keyframesToJson(it)) }
        }
    }

    internal fun fromJson(obj: JSONObject, base: TextPreset?): TextPreset? = runCatching {
        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: base?.id ?: return null
        val category = obj.optString("category").takeIf { it.isNotBlank() } ?: base?.category ?: "Animate In"
        val name = obj.optString("name").takeIf { it.isNotBlank() } ?: base?.name ?: "Custom Preset"
        val isBuiltIn = if (base != null) base.isBuiltIn else obj.optBoolean("isBuiltIn", false)
        val perChar3D = obj.optBoolean("perCharacter3D", base?.perCharacter3D ?: false)
        val rsObj = obj.optJSONObject("rangeSelector")
        val baseRs = base?.animator?.rangeSelector ?: RangeSelector()
        val shape = rsObj?.optString("shape")?.let { s ->
            TextAnimatorShape.entries.firstOrNull { it.name == s }
        } ?: baseRs.shape
        val rs = baseRs.copy(
            start = rsObj?.optDouble("start", baseRs.start.toDouble())?.toFloat() ?: baseRs.start,
            end = rsObj?.optDouble("end", baseRs.end.toDouble())?.toFloat() ?: baseRs.end,
            offset = rsObj?.optDouble("offset", baseRs.offset.toDouble())?.toFloat() ?: baseRs.offset,
            shape = shape,
            randomizeOrder = rsObj?.optBoolean("randomizeOrder", baseRs.randomizeOrder) ?: baseRs.randomizeOrder,
        )
        val aObj = obj.optJSONObject("animator")
        val baseA = base?.animator ?: TextAnimator()
        val anim = baseA.copy(
            rangeSelector = rs,
            position = aObj?.optJSONArray("position")?.let(::jsonToFloats) ?: baseA.position,
            scale = aObj?.optJSONArray("scale")?.let(::jsonToFloats) ?: baseA.scale,
            rotation = aObj?.optJSONArray("rotation")?.let(::jsonToFloats) ?: baseA.rotation,
            opacity = if (aObj != null && aObj.has("opacity")) aObj.getDouble("opacity").toFloat() else baseA.opacity,
            trackingAmount = if (aObj != null && aObj.has("trackingAmount")) aObj.getDouble("trackingAmount").toFloat() else baseA.trackingAmount,
            blurX = if (aObj != null && aObj.has("blurX")) aObj.getDouble("blurX").toFloat() else baseA.blurX,
            blurY = if (aObj != null && aObj.has("blurY")) aObj.getDouble("blurY").toFloat() else baseA.blurY,
            fillColor = if (aObj != null && aObj.has("fillColor")) aObj.getInt("fillColor") else baseA.fillColor,
            flickerAmount = if (aObj != null && aObj.has("flickerAmount")) aObj.getDouble("flickerAmount").toFloat() else baseA.flickerAmount,
            flickerSpeed = if (aObj != null && aObj.has("flickerSpeed")) aObj.getDouble("flickerSpeed").toFloat() else baseA.flickerSpeed,
        )
        val offsetKeys = if (obj.has("offsetKeyframes")) jsonToKeyframes(obj.optJSONArray("offsetKeyframes")) else base?.offsetKeyframes
        val startKeys = if (obj.has("startKeyframesSeconds")) jsonToKeyframes(obj.optJSONArray("startKeyframesSeconds")) else base?.startKeyframesSeconds
        TextPreset(
            category = category,
            name = name,
            animator = anim,
            perCharacter3D = perChar3D,
            offsetKeyframes = offsetKeys,
            startKeyframesSeconds = startKeys,
            id = id,
            isBuiltIn = isBuiltIn,
        )
    }.getOrNull()

    private fun floatsToJson(arr: FloatArray): JSONArray = JSONArray().apply {
        for (v in arr) put(v.toDouble())
    }

    private fun jsonToFloats(arr: JSONArray): FloatArray = FloatArray(arr.length()) { i ->
        arr.optDouble(i, 0.0).toFloat()
    }

    private fun keyframesToJson(keys: List<Keyframe>): JSONArray = JSONArray().apply {
        for (k in keys) {
            put(JSONObject().apply {
                put("t", k.t.toDouble())
                put("v", k.v)
                k.e?.let { put("e", it) }
            })
        }
    }

    private fun jsonToKeyframes(arr: JSONArray?): List<Keyframe>? {
        if (arr == null) return null
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    Keyframe(
                        t = obj.optDouble("t", 0.0).toFloat(),
                        v = obj.optString("v", "0"),
                        e = obj.optString("e").takeIf { it.isNotBlank() },
                    )
                )
            }
        }
    }
}
