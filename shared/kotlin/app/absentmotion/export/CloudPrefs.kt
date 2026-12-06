package app.absentmotion.export

import android.content.Context
import org.json.JSONObject

class CloudPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cloud_settings", Context.MODE_PRIVATE)

    data class CloudSettings(
        val tunnelUrl: String = "",
        val pin: String = "",
        val lastKnownGpu: String = "",
        val rememberedAt: Long = 0,
    )

    fun load(): CloudSettings {
        val saved = prefs.getString("settings", null)?.let { runCatching { settingsFromJson(JSONObject(it)) }.getOrNull() } ?: return CloudSettings()
        return saved
    }

    fun save(settings: CloudSettings) {
        prefs.edit().putString("settings", settingsToJson(settings).toString()).apply()
    }

    internal fun settingsToJson(s: CloudSettings): JSONObject = JSONObject()
        .put("tunnelUrl", s.tunnelUrl)
        .put("pin", s.pin)
        .put("lastKnownGpu", s.lastKnownGpu)
        .put("rememberedAt", s.rememberedAt)

    internal fun settingsFromJson(o: JSONObject): CloudSettings = CloudSettings(
        tunnelUrl = o.optString("tunnelUrl", ""),
        pin = o.optString("pin", ""),
        lastKnownGpu = o.optString("lastKnownGpu", ""),
        rememberedAt = o.optLong("rememberedAt", 0),
    )
}
