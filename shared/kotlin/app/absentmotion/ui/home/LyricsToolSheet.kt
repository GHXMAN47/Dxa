package app.absentmotion.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private fun encodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8")

private fun encodePathSegment(value: String): String = encodeQuery(value).replace("+", "%20")

private fun httpGetJson(urlString: String): String? {
    val conn = (URL(urlString).openConnection() as? HttpURLConnection) ?: return null
    return try {
        conn.requestMethod = "GET"
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "AbsentMotion/1.0 (Android)")
        val code = conn.responseCode
        if (code !in 200..299) return null
        conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

private fun stripSyncedTimestamps(synced: String): String =
    synced.lines()
        .map { it.replace(Regex("^(\\[\\d{1,2}:\\d{2}(?:\\.\\d{1,3})?\\]\\s*)+"), "").trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

private fun extractLrclibLyrics(obj: JSONObject): String? {
    val plain = obj.optString("plainLyrics").trim()
    if (plain.isNotEmpty()) return plain
    val synced = obj.optString("syncedLyrics").trim()
    if (synced.isNotEmpty()) return stripSyncedTimestamps(synced).ifBlank { null }
    return null
}

private fun fetchLyricsFromSources(artistRaw: String, titleRaw: String): String? {
    val artist = artistRaw.trim()
    val title = titleRaw.trim()
    if (artist.isNotEmpty() && title.isNotEmpty()) {
        val ovhUrl = "https://api.lyrics.ovh/v1/${encodePathSegment(artist)}/${encodePathSegment(title)}"
        runCatching { httpGetJson(ovhUrl) }.getOrNull()?.let { body ->
            val found = runCatching { JSONObject(body).optString("lyrics").trim() }.getOrNull()
            if (!found.isNullOrEmpty()) return found
        }
        val lrclibGet = "https://lrclib.net/api/get?artist_name=${encodeQuery(artist)}&track_name=${encodeQuery(title)}"
        runCatching { httpGetJson(lrclibGet) }.getOrNull()?.let { body ->
            val found = runCatching { extractLrclibLyrics(JSONObject(body)) }.getOrNull()
            if (!found.isNullOrEmpty()) return found
        }
    }
    val combined = listOf(artist, title).filter { it.isNotEmpty() }.joinToString(" ")
    if (combined.isNotEmpty()) {
        val lrclibSearch = "https://lrclib.net/api/search?q=${encodeQuery(combined)}"
        runCatching { httpGetJson(lrclibSearch) }.getOrNull()?.let { body ->
            val arr = runCatching { JSONArray(body) }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val found = extractLrclibLyrics(item)
                    if (!found.isNullOrEmpty()) return found
                }
            }
        }
    }
    return null
}

@Composable
fun LyricsToolSheet(
    onAddLines: (List<String>) -> Unit = {},
    onCopy: (String) -> Unit = {},
) {
    var artist by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var lyrics by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun fetch() {
        if (artist.isBlank() && title.isBlank()) {
            error = "Enter an artist or song title."
            return
        }
        scope.launch {
            loading = true
            error = null
            val result = withContext(Dispatchers.IO) {
                runCatching { fetchLyricsFromSources(artist, title) }
            }
            loading = false
            result.onSuccess { found ->
                if (!found.isNullOrBlank()) {
                    lyrics = found
                } else {
                    error = "No lyrics found. Check spelling or paste manually."
                }
            }.onFailure {
                error = "Offline or unavailable. Paste lyrics manually."
            }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Lyrics", color = Am.OnDark, fontSize = 18.sp)
        OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Song") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { fetch() }, enabled = !loading) { Text(if (loading) "Loading..." else "Fetch") }
            TextButton(onClick = { error = null }) { Text("Clear") }
        }
        error?.let { Text(it, color = Color.Red, fontSize = 12.sp) }
        OutlinedTextField(
            value = lyrics,
            onValueChange = { lyrics = it },
            label = { Text("Lyrics") },
            modifier = Modifier.fillMaxWidth().height(160.dp),
        )
        SelectionContainer {
            Text(
                lyrics,
                color = Am.OnDark,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState()),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onCopy(lyrics) }) { Text("Copy All / Selected") }
            Button(onClick = {
                val lines = lyrics.lines().map { it.trim() }.filter { it.isNotEmpty() }
                onAddLines(lines)
            }) { Text("Add Lines to Timeline") }
        }
    }
}