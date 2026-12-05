package app.absentmotion.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.i18n.text
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.runCatching

@Composable
fun DiagnosticsScreen(onClose: () -> Unit) {
    var filter by remember { mutableStateOf<DiagnosticsFilter>(DiagnosticsFilter.AMPerf) }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var crashFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var selectedCrashFile by remember { mutableStateOf<File?>(null) }
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        refresh()
    }

    fun refresh() {
        loading = true
        scope.launch {
            val lines = withContext(Dispatchers.IO) { readLogcat(filter) }
            val files = withContext(Dispatchers.IO) { listCrashFiles() }
            logLines = lines
            crashFiles = files
            loading = false
        }
    }

    fun listCrashFiles(): List<File> {
        val diagDir = File(LocalContext.current.filesDir, "diag")
        if (!diagDir.exists()) return emptyList()
        return diagDir.listFiles { f -> f.isFile && f.name.startsWith("crash_") && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.name }
            ?.toList() ?: emptyList()
    }

    Column(Modifier.fillMaxSize().background(Am.HomeBg)) {
        // Title bar
        Box(
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 16.dp)
                .background(Am.HomeBg),
            contentAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.diagnostics_title),
                color = Am.HomeInk,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            )
            IconButton(onClick = onClose) {
                Icon(
                    Close,
                    contentDescription = stringResource(R.string.action_close),
                    tint = Am.HomeInk
                )
            }
        }

        // Filter row
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .background(Am.HomeBg)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.diagnostics_filter_label),
                    color = Am.HomeInk,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                DiagnosticsFilter.entries.forEach { f ->
                    Row(
                        Modifier
                            .fillMaxWidth(0f)
                            .clickable { filter = f }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = (filter == f),
                            onClick = { filter = f },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = Am.Navy,
                                unselectedColor = Am.HomeMid
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when (f) {
                                DiagnosticsFilter.AMPerf -> stringResource(R.string.diagnostics_filter_amperf)
                                DiagnosticsFilter.Errors -> stringResource(R.string.diagnostics_filter_errors)
                                DiagnosticsFilter.All -> stringResource(R.string.diagnostics_filter_all)
                            },
                            color = Am.HomeInk,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        // Action buttons
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, bottom = 8.dp)
                .background(Am.HomeBg)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ActionButton(
                    label = stringResource(R.string.diagnostics_refresh),
                    onClick = { refresh() },
                    loading = loading
                )
                ActionButton(
                    label = stringResource(R.string.diagnostics_copy_all),
                    onClick = {
                        copyAllToClipboard()
                    }
                )
                ActionButton(
                    label = stringResource(R.string.diagnostics_share),
                    onClick = {
                        shareAll()
                    }
                )
                ActionButton(
                    label = stringResource(R.string.diagnostics_save),
                    onClick = {
                        saveToDownload()
                    }
                )
            }
        }

        // Content
        Column(
            Modifier
                .fillMaxSize()
                .fillMaxWidth()
                .background(Am.HomeBg)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, bottom = 16.dp)
        ) {
            // Logcat section
            Text(
                stringResource(R.string.diagnostics_logcat),
                color = Am.HomeInk,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp)
            )

            if (loading) {
                Box(
                    Modifier.fillMaxWidth().height(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = Am.Navy)
                }
            } else if (logLines.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp)
                        .background(Am.Card)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.diagnostics_no_logs),
                        color = Am.HomeMid,
                        fontSize = 13.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            } else {
                SelectionContainer {
                    LazyColumn(
                        Modifier
                            .fillMaxWidth()
                            .height(400.dp)
                            .background(Am.Card)
                            .clip(RoundedCornerShape(12.dp)),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(logLines, key = { it }) { line ->
                            Text(
                                line,
                                color = Am.HomeInk,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 14.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 1.dp)
                                    .selectable(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Crash files section
            Text(
                stringResource(R.string.diagnostics_crash_files),
                color = Am.HomeInk,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp)
            )

            if (crashFiles.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp)
                        .background(Am.Card)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.diagnostics_empty_crash_files),
                        color = Am.HomeMid,
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .background(Am.Card)
                        .clip(RoundedCornerShape(12.dp)),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(crashFiles, key = { it.name }) { file ->
                        CrashFileRow(
                            file = file,
                            onClick = { selectedCrashFile = file },
                            onLongClick = { copyCrashFile(file) }
                        )
                    }
                }
            }
        }
    }

    // Crash file detail dialog
    selectedCrashFile?.let { file ->
        CrashFileDialog(
            file = file,
            onDismiss = { selectedCrashFile = null },
            onCopy = { copyCrashFile(file) },
            onShare = { shareCrashFile(file) },
            onSave = { saveCrashFile(file) }
        )
    }
}

@Composable
private fun ActionButton(
    label: String,
    onClick: () -> Unit,
    loading: Boolean = false
) {
    Box(
        Modifier
            .fillMaxWidth(0f)
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Am.Navy.copy(alpha = 0.9f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                Modifier.size(18.dp),
                color = Am.OnNavy,
                strokeWidth = 2.dp
            )
        } else {
            Text(
                label,
                color = Am.OnNavy,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CrashFileRow(
    file: File,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(file.lastModified()))
    Box(
        Modifier
            .fillMaxWidth()
            .background(Am.HomePanel)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        contentAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                file.name,
                color = Am.HomeInk,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                date,
                color = Am.HomeMid,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        Icon(
            ChevronRight,
            contentDescription = null,
            tint = Am.HomeMid,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun CrashFileDialog(
    file: File,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit
) {
    val context = LocalContext.current
    val detail by androidx.compose.runtime.produceState("", file) {
        value = withContext(Dispatchers.IO) {
            runCatching { file.readText() }.getOrDefault("")
        }
    }
    val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(file.lastModified()))

    androidx.compose.material3.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Card(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            elevation = 8.dp,
            colors = androidx.compose.material3.CardDefaults.cardColors(
                containerColor = Am.Card
            )
        ) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            file.name,
                            color = Am.HomeInk,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            date,
                            color = Am.HomeMid,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = Am.HomeMid
                        )
                    }
                }

                // Content
                SelectionContainer {
                    androidx.compose.foundation.text.BasicText(
                        text = androidx.compose.ui.text.AnnotatedString(detail),
                        style = androidx.compose.ui.text.TextStyle(
                            color = Am.HomeInk,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 14.sp
                        ),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, bottom = 16.dp)
                            .verticalScroll(rememberScrollState())
                            .selectable(),
                        maxLines = Int.MAX_VALUE
                    )
                }

                // Actions
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedActionButton(label = stringResource(R.string.crash_copy), onClick = {
                        onCopy()
                        onDismiss()
                    })
                    OutlinedActionButton(label = stringResource(R.string.diagnostics_share), onClick = {
                        onShare()
                        onDismiss()
                    })
                    OutlinedActionButton(label = stringResource(R.string.diagnostics_save), onClick = {
                        onSave()
                        onDismiss()
                    })
                }
            }
        }
    }
}

@Composable
private fun OutlinedActionButton(label: String, onClick: () -> Unit) {
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(0f).padding(vertical = 8.dp),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            contentColor = Am.Navy,
            containerColor = Am.Card,
            disabledContentColor = Am.HomeMid.copy(alpha = 0.38f)
        ),
        shape = RoundedCornerShape(20.dp)
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

enum class DiagnosticsFilter {
    AMPerf,
    Errors,
    All
}

private fun readLogcat(filter: DiagnosticsFilter): List<String> {
    return try {
        val process = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "2000").start()
        val input = process.inputStream.bufferedReader()
        val lines = mutableListOf<String>()
        var line: String?
        while (input.readLine().also { line = it } != null) {
            lines.add(line)
        }
        process.waitFor(5, TimeUnit.SECONDS)
        
        val filtered = lines.filter { l ->
            when (filter) {
                DiagnosticsFilter.AMPerf -> l.contains("AMPerf") || l.contains("AMEngine") || l.contains("interactivePreview")
                DiagnosticsFilter.Errors -> l.contains("AndroidRuntime") || l.contains("libc") || 
                    l.contains("DEBUG") || l.contains("FATAL") || 
                    l.contains(" E/") || l.contains(" F/")
                DiagnosticsFilter.All -> true
            }
        }
        filtered.take(2000)
    } catch (e: Exception) {
        emptyList()
    }
}

private fun copyAllToClipboard() {
    val context = LocalContext.current
    val allText = logLines.joinToString("\n")
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText("Diagnostics", allText))
    Toast(stringResource(R.string.diagnostics_copied))
}

private fun copyCrashFile(file: File) {
    val context = LocalContext.current
    val text = runCatching { file.readText() }.getOrDefault("")
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText("Crash Log", text))
    Toast(stringResource(R.string.diagnostics_copied))
}

private fun shareAll() {
    val context = LocalContext.current
    val allText = logLines.joinToString("\n")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, allText)
        putExtra(Intent.EXTRA_SUBJECT, "Dxa Diagnostics - Logcat")
    }
    context.startActivity(Intent.createChooser(intent, "Share diagnostics"))
}

private fun shareCrashFile(file: File) {
    val context = LocalContext.current
    val text = runCatching { file.readText() }.getOrDefault("")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, "Dxa Crash Log - ${file.name}")
    }
    context.startActivity(Intent.createChooser(intent, "Share crash log"))
}

private fun saveToDownload() {
    val context = LocalContext.current
    val allText = logLines.joinToString("\n")
    val fileName = "diag_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
    
    scope.launch {
        try {
            val path = withContext(Dispatchers.IO) {
                saveToPublicDownloads(context, fileName, allText)
            }
            Toast(stringResource(R.string.diagnostics_saved, path))
        } catch (e: Exception) {
            Toast("Failed to save: ${e.message}")
        }
    }
}

private fun saveCrashFile(file: File) {
    val context = LocalContext.current
    val text = runCatching { file.readText() }.getOrDefault("")
    val fileName = "crash_${file.name.removeSuffix(".txt")}.txt"
    
    scope.launch {
        try {
            val path = withContext(Dispatchers.IO) {
                saveToPublicDownloads(context, fileName, text)
            }
            Toast(stringResource(R.string.diagnostics_saved, path))
        } catch (e: Exception) {
            Toast("Failed to save: ${e.message}")
        }
    }
}

private suspend fun saveToPublicDownloads(context: android.content.Context, fileName: String, content: String): String = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        resolver.openOutputStream(uri).use { it?.write(content.toByteArray()) }
        return@withContext fileName
    } else {
        val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) 
            ?: context.getExternalFilesDir(null) 
            ?: context.filesDir
        val file = File(downloadsDir, fileName)
        file.writeText(content)
        return@withContext file.absolutePath
    }
}
