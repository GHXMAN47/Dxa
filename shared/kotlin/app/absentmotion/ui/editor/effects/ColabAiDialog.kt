package app.absentmotion.ui.editor.effects

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.ai.ColabAiClient
import app.absentmotion.editor.EditorState
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private val BadgeConnected = Color(0xFF2E7D32)
private val BadgeOffline = Color(0xFFC62828)

@Composable
internal fun ColabAiDialog(state: EditorState) {
    if (!state.colabAiOpen) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf(ColabAiClient.getServerUrl(context)) }
    var checkingHealth by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf<ColabAiClient.HealthStatus?>(null) }

    var scale by remember { mutableFloatStateOf(2.0f) }
    var faceRestore by remember { mutableStateOf(true) }
    var sharpen by remember { mutableFloatStateOf(0.35f) }
    var interpolate60Fps by remember { mutableStateOf(false) }

    var runningMode by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val selectedLayer = state.selected
    val mediaFill = selectedLayer?.mediaFill
    val hasMedia = mediaFill != null
    val isVideo = mediaFill?.video == true

    LaunchedEffect(Unit) {
        if (serverUrl.isNotBlank() && health == null) {
            checkingHealth = true
            health = ColabAiClient.checkHealth(serverUrl)
            checkingHealth = false
        }
    }

    fun testConnection() {
        ColabAiClient.saveServerUrl(context, serverUrl)
        scope.launch {
            checkingHealth = true
            health = ColabAiClient.checkHealth(serverUrl)
            checkingHealth = false
        }
    }

    fun startJob(mode: String) {
        val url = ColabAiClient.normalizeUrl(serverUrl)
        if (url.isEmpty()) {
            errorMessage = "Enter your Colab server URL first"
            return
        }
        if (!hasMedia) {
            errorMessage = "Select an image or video layer on the timeline"
            return
        }
        ColabAiClient.saveServerUrl(context, url)
        errorMessage = null
        runningMode = mode
        progress = 0
        statusMessage = "Starting..."
        val options = ColabAiClient.ProcessOptions(
            mode = mode,
            scale = scale,
            faceRestore = faceRestore,
            sharpen = sharpen,
            targetFps = if (mode == "topaz" && interpolate60Fps) 60 else 0,
        )
        scope.launch {
            try {
                ColabAiClient.processClip(context, state, url, options) { pct, msg ->
                    progress = pct
                    statusMessage = msg
                }
                Toast.makeText(context, "Colab AI processing complete!", Toast.LENGTH_SHORT).show()
                state.colabAiOpen = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message ?: "Colab AI processing failed"
            } finally {
                runningMode = null
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (runningMode == null) state.colabAiOpen = false },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
        title = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("AI Tools (Colab GPU)", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Am.OnDark)
                val connected = health?.ok == true
                val badgeColor = when {
                    checkingHealth -> Am.Caption
                    connected -> BadgeConnected
                    else -> BadgeOffline
                }
                val badgeLabel = when {
                    checkingHealth -> "Checking..."
                    connected -> "Connected"
                    else -> "Offline"
                }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(badgeColor.copy(alpha = 0.18f))
                        .border(1.dp, badgeColor, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(7.dp).background(badgeColor, CircleShape))
                    Spacer(Modifier.width(5.dp))
                    Text(badgeLabel, color = badgeColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Server URL & Connection
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Am.PanelInset)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Colab Server URL", color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = {
                            serverUrl = it
                            ColabAiClient.saveServerUrl(context, it)
                        },
                        placeholder = { Text("https://xxxx.loca.lt", color = Am.Caption, fontSize = 13.sp) },
                        singleLine = true,
                        enabled = runningMode == null,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Am.OnDark,
                            unfocusedTextColor = Am.OnDark,
                            focusedBorderColor = Am.Accent,
                            unfocusedBorderColor = Am.Caption,
                            cursorColor = Am.Accent,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { testConnection() },
                            enabled = !checkingHealth && runningMode == null,
                            colors = ButtonDefaults.buttonColors(containerColor = Am.Accent, contentColor = Color.Black),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Test Connection", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ColabAiClient.COLAB_NOTEBOOK_URL))
                                runCatching { context.startActivity(intent) }.onFailure {
                                    Toast.makeText(context, "Could not open browser", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Open Colab Notebook", color = Am.OnDark, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                    health?.let { h ->
                        val infoText = if (h.ok) {
                            val gpuPart = h.gpuName?.let { " ($it)" }.orEmpty()
                            "Device: ${h.device.uppercase()}$gpuPart"
                        } else {
                            "Status: ${h.error ?: "Offline"}"
                        }
                        Text(infoText, color = if (h.ok) BadgeConnected else Am.Caption, fontSize = 11.sp)
                    }
                }

                if (!hasMedia) {
                    Text(
                        "Select an image or video layer on the timeline to run Topaz Enhancer or Background Remover.",
                        color = Am.Warning,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }

                // Topaz AI Enhancer Section
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Am.PanelInset)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Topaz AI Enhancer", color = Am.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Scale", color = Am.OnDark, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(2.0f to "2x", 4.0f to "4x").forEach { (value, label) ->
                                val active = scale == value
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) Am.Accent else Am.Field)
                                        .clickable(enabled = runningMode == null) { scale = value }
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        label,
                                        color = if (active) Color.Black else Am.OnDark,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Face Restore", color = Am.OnDark, fontSize = 13.sp)
                        Switch(
                            checked = faceRestore,
                            onCheckedChange = { faceRestore = it },
                            enabled = runningMode == null,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Am.Accent),
                        )
                    }

                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Sharpen", color = Am.OnDark, fontSize = 13.sp)
                            Text(String.format(Locale.US, "%.2f", sharpen), color = Am.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = sharpen,
                            onValueChange = { sharpen = it },
                            valueRange = 0f..1f,
                            enabled = runningMode == null,
                            colors = SliderDefaults.colors(thumbColor = Am.Accent, activeTrackColor = Am.Accent),
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("60 FPS Interpolation", color = Am.OnDark, fontSize = 13.sp)
                        Switch(
                            checked = interpolate60Fps,
                            onCheckedChange = { interpolate60Fps = it },
                            enabled = runningMode == null,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Am.Accent),
                        )
                    }

                    Button(
                        onClick = { startJob("topaz") },
                        enabled = hasMedia && runningMode == null,
                        colors = ButtonDefaults.buttonColors(containerColor = Am.Accent, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Enhance Selected Clip", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }

                    if (runningMode == "topaz") {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = Am.Accent,
                            trackColor = Am.Field,
                        )
                        Text("$statusMessage ($progress%)", color = Am.OnDarkDim, fontSize = 11.sp)
                    }
                }

                // AI Background Remover Section
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Am.PanelInset)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("AI Background Remover", color = Am.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (isVideo) "Outputs a green-screen MP4 for the selected video clip."
                        else "Outputs a transparent PNG cutout for the selected image clip.",
                        color = Am.Caption,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                    Button(
                        onClick = { startJob("bg_remove") },
                        enabled = hasMedia && runningMode == null,
                        colors = ButtonDefaults.buttonColors(containerColor = Am.Accent, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Remove Background (Cutout)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    if (runningMode == "bg_remove") {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = Am.Accent,
                            trackColor = Am.Field,
                        )
                        Text("$statusMessage ($progress%)", color = Am.OnDarkDim, fontSize = 11.sp)
                    }
                }

                errorMessage?.let { err ->
                    Text(err, color = BadgeOffline, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            OutlinedButton(
                onClick = { state.colabAiOpen = false },
                enabled = runningMode == null,
            ) {
                Text("Close", color = Am.OnDark)
            }
        },
    )
}
