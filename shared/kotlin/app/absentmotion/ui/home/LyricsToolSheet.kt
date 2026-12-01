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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
        scope.launch {
            loading = true
            error = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val a = URLEncoder.encode(artist.trim(), "UTF-8")
                    val t = URLEncoder.encode(title.trim(), "UTF-8")
                    val url = URL("https://api.lyrics.ovh/v1/$a/$t")
                    val conn = url.openConnection() as HttpURLConnection
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.inputStream.bufferedReader().use { it.readText() }
                }
            }
            loading = false
            result.onSuccess { body ->
                lyrics = runCatching { JSONObject(body).optString("lyrics") }.getOrDefault(body)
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