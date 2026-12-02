package app.absentmotion.ui.editor

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.library.ImportedPreset
import app.absentmotion.library.copyPresetCode
import app.absentmotion.library.importPresetFromText
import app.absentmotion.library.sharePresetJsonFile
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.withUiFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SharePresetDialog(
    title: String,
    json: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share Preset", color = Am.OnDark, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    title,
                    color = Am.OnDarkDim,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Am.Panel)
                        .border(1.dp, Am.Line, RoundedCornerShape(10.dp))
                        .clickable {
                            copyPresetCode(context, title, json)
                            onDismiss()
                        }
                        .padding(12.dp),
                ) {
                    Text("Copy Preset Code", color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    Text("Copies compact DXA_PRESET:... code to clipboard", color = Am.OnDarkDim, fontSize = 11.sp)
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Am.Panel)
                        .border(1.dp, Am.Line, RoundedCornerShape(10.dp))
                        .clickable {
                            runCatching { sharePresetJsonFile(context, title, json) }
                                .onFailure { Toast.makeText(context, "Could not share preset file", Toast.LENGTH_SHORT).show() }
                            onDismiss()
                        }
                        .padding(12.dp),
                ) {
                    Text("Share / Save .json File", color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    Text("Exports a portable .json preset file", color = Am.OnDarkDim, fontSize = 11.sp)
                }
            }
        },
        confirmButton = { DialogPill("Close", primary = false, editor = true, onClick = onDismiss) },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
    )
}

@Composable
internal fun ImportPresetDialog(
    onDismiss: () -> Unit,
    onImported: (ImportedPreset) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var codeText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun runImport(raw: String) {
        if (busy) return
        busy = true
        errorText = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { importPresetFromText(context, raw) } }
            busy = false
            result.onSuccess { imported ->
                Toast.makeText(context, "Imported \"${imported.title}\"", Toast.LENGTH_SHORT).show()
                onImported(imported)
            }.onFailure { err ->
                errorText = err.message ?: "Invalid preset file or code"
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (raw.isNullOrBlank()) {
                errorText = "Unable to read selected file"
            } else {
                runImport(raw)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import Preset", color = Am.OnDark, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Preset Code or JSON", color = Am.OnDarkDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(
                        "Paste",
                        color = Am.AccentLit,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                val clip = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = clip?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (pasted.isNotBlank()) {
                                    codeText = pasted
                                    errorText = null
                                } else {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                BasicTextField(
                    value = codeText,
                    onValueChange = {
                        codeText = it
                        errorText = null
                    },
                    textStyle = TextStyle(color = Am.OnDark, fontSize = 12.sp).withUiFont(),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 84.dp, max = 140.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Am.Panel)
                        .border(1.dp, Am.Line, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    decorationBox = { inner ->
                        Box {
                            if (codeText.isEmpty()) {
                                Text("Paste DXA_PRESET:... or JSON here", color = Am.OnDarkDim, fontSize = 12.sp)
                            }
                            inner()
                        }
                    },
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Am.Panel)
                        .border(1.dp, Am.Line, RoundedCornerShape(8.dp))
                        .clickable(enabled = !busy) {
                            filePicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                        }
                        .padding(vertical = 10.dp, horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Pick .json File", color = Am.AccentLit, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                errorText?.let { msg ->
                    Text(msg, color = Color(0xFFE27C7C), fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            Row {
                DialogPill("Cancel", primary = false, editor = true, onClick = onDismiss)
                Spacer(Modifier.width(8.dp))
                DialogPill(if (busy) "Importing..." else "Import") {
                    if (codeText.isNotBlank()) runImport(codeText)
                    else errorText = "Paste a preset code or pick a .json file"
                }
            }
        },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
    )
}
