package app.absentmotion.library

import app.absentmotion.platform.Context
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SavedClip(
    val id: String,
    val name: String,
    val layerJson: String,
    val thumbnailPath: String?,
)

class SavedClipsStore(private val context: Context) {
    private val dir = File(context.filesDir, "saved_clips").apply { mkdirs() }
    private val index = File(dir, "index.json")

    fun save(layerJson: String, name: String, thumbnailBytes: ByteArray? = null): SavedClip {
        val id = UUID.randomUUID().toString()
        val thumb = if (thumbnailBytes != null) {
            File(dir, "$id.png").apply { writeBytes(thumbnailBytes) }.absolutePath
        } else null
        File(dir, "$id.json").writeText(layerJson)
        val clip = SavedClip(id, name, layerJson, thumb)
        val arr = readIndex().apply { put(JSONObject().put("id", id).put("name", name).put("thumb", thumb.orEmpty())) }
        index.writeText(arr.toString())
        return clip
    }

    fun list(): List<SavedClip> = readIndex().let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val file = File(dir, "$id.json")
            if (!file.exists()) null else SavedClip(id, o.optString("name", "Clip"), file.readText(), o.optString("thumb").takeIf { it.isNotBlank() })
        }
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
        File(dir, "$id.png").delete()
        writeIndex(readIndex().let { arr ->
            val out = org.json.JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("id") != id) out.put(o)
            }
            out
        })
    }

    private fun readIndex(): org.json.JSONArray {
        return runCatching { org.json.JSONArray(index.readText()) }.getOrDefault(org.json.JSONArray())
    }

    private fun writeIndex(arr: org.json.JSONArray) { index.writeText(arr.toString()) }
}