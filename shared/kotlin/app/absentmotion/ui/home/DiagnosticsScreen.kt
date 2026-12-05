package app.absentmotion.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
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
internal fun DiagnosticsScreen(onClose: () -> Unit) {
    var filter by remember { mutableStateOf<DiagnosticsFilter>(DiagnosticsFilter.AMPerf) }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var crashFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var selectedCrashFile by remember { mutableStateOf<File?>(null) }
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    // Resolve context and string resources in composable scope
    val context = LocalContext.current
    val titleStr = stringResource(R.string.diagnostics_title)
    val filterLabelStr = stringResource(R.string.diagnostics_filter_label)
    val filterAmperfStr = stringResource(R.string.diagnostics_filter_amperf)
    val filterErrorsStr = stringResource(R.string.diagnostics_filter_errors)
    val filterAllStr = stringResource(R.string.diagnostics_filter_all)
    val refreshStr = stringResource(R.string.diagnostics_refresh)
    val copyAllStr = stringResource(R.string.diagnostics_copy_all)
    val shareStr = stringResource(R.string.diagnostics_share)
    val saveStr = stringResource(R.string.diagnostics_save)
    val logcatStr = stringResource(R.string.diagnostics_logcat)
    val crashFilesStr = stringResource(R.string.diagnostics_crash_files)
    val noLogsStr = stringResource(R.string.diagnostics_no_logs)
    val emptyCrashFilesStr = stringResource(R.string.diagnostics_empty_crash_files)
    val copiedStr = stringResource(R.string.diagnostics_copied)
    val actionCloseStr = stringResource(R.string.action_close)
    val crashCopyStr = stringResource(R.string.crash_copy)

    fun refresh(context: Context, scope: kotlinx.coroutines.CoroutineScope, currentFilter: DiagnosticsFilter, onResult: (List<String>, List<File>) -> Unit) {
        loading = true
        scope.launch {
            val lines = withContext(Dispatchers.IO) { readLogcat(currentFilter) }
            val files = withContext(Dispatchers.IO) { listCrashFiles(context) }
            onResult(lines, files)
        }
    }

    LaunchedEffect(Unit) {
        refresh(context, scope, filter) { lines, files ->
            logLines = lines
            crashFiles = files
            loading = false
        }
    }

    Column(Modifier.fillMaxSize().background(Am.HomeBg)) {
        // Title bar
        Box(
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(start = 16.dp, end = 16.dp)
                .background(Am.HomeBg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                titleStr,
                color = Am.HomeInk,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold
            )
            IconButton(onClick = onClose) {
                Icon(
                    HomeIcons.Close,
                    contentDescription = actionCloseStr,
                    tint = Am.HomeInk
                )
            }
        }

        // Filter row
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                .background(Am.HomeBg)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    filterLabelStr,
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
                                DiagnosticsFilter.AMPerf -> filterAmperfStr
                                DiagnosticsFilter.Errors -> filterErrorsStr
                                DiagnosticsFilter.All -> filterAllStr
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
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                .background(Am.HomeBg)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ActionButton(
                    label = refreshStr,
                    onClick = { refresh(context, scope, filter) { lines, files ->
                        logLines = lines
                        crashFiles = files
                        loading = false
                    } },
                    loading = loading
                )
                ActionButton(
                    label = copyAllStr,
                    onClick = { copyAllToClipboard(context, logLines, copiedStr) }
                )
                ActionButton(
                    label = shareStr,
                    onClick = { shareAll(context, logLines) }
                )
                ActionButton(
                    label = saveStr,
                    onClick = { saveToDownload(context, scope, logLines) }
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
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
        ) {
            // Logcat section
            Text(
                logcatStr,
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
                        noLogsStr,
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
                                    .padding(vertical = 1.dp),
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
                crashFilesStr,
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
                        emptyCrashFilesStr,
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
                            onLongClick = { copyCrashFile(context, file, copiedStr) },
                            dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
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
            context = context,
            onDismiss = { selectedCrashFile = null },
            onCopy = { copyCrashFile(context, file, copiedStr); selectedCrashFile = null },
            onShare = { shareCrashFile(context, file); selectedCrashFile = null },
            onSave = { saveCrashFile(context, scope, file); selectedCrashFile = null },
            crashCopyStr = crashCopyStr,
            shareStr = shareStr,
            saveStr = saveStr,
            actionCloseStr = actionCloseStr,
            dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CrashFileRow(
    file: File,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    dateFormat: SimpleDateFormat
) {
    val date = dateFormat.format(Date(file.lastModified()))
    Row(
        Modifier
            .fillMaxWidth()
            .background(Am.HomePanel)
            .clip(RoundedCornerShape(8.dp))
            .padding(12.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        verticalAlignment = Alignment.CenterVertically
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
        Text(
            ">",
            color = Am.HomeMid,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun CrashFileDialog(
    file: File,
    context: Context,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    crashCopyStr: String,
    shareStr: String,
    saveStr: String,
    actionCloseStr: String,
    dateFormat: SimpleDateFormat
) {
    val date = dateFormat.format(Date(file.lastModified()))
    val detail by produceState(initialValue = "", key1 = file) {
        value = withContext(Dispatchers.IO) {
            runCatching { file.readText() }.getOrDefault("")
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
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
                        HomeIcons.Close,
                        contentDescription = actionCloseStr,
                        tint = Am.HomeMid
                    )
                }
            }
        },
        text = {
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
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                        .verticalScroll(rememberScrollState()),
                    maxLines = Int.MAX_VALUE
                )
            }
        },
        confirmButton = {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedActionButton(label = crashCopyStr, onClick = onCopy)
                OutlinedActionButton(label = shareStr, onClick = onShare)
                OutlinedActionButton(label = saveStr, onClick = onSave)
            }
        },
        containerColor = Am.Card
    )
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

// ---- Non-composable I/O helpers ----

private fun readLogcat(filter: DiagnosticsFilter): List<String> {
    val pid = android.os.Process.myPid()
    val lines = mutableListOf<String>()
    var process: Process? = null
    try {
        // Try with --pid first (API 28+)
        process = if (Build.VERSION.SDK_INT >= 28) {
            ProcessBuilder("logcat", "-d", "-v", "time", "--pid", pid.toString()).start()
        } else {
            ProcessBuilder("logcat", "-d", "-v", "time").start()
        }
        val input = process.inputStream.bufferedReader()
        var line: String?
        while (input.readLine().also { line = it } != null) {
            if (line != null) lines.add(line)
        }
        process.waitFor(5, TimeUnit.SECONDS)
    } catch (e: Exception) {
        return emptyList()
    } finally {
        process?.destroy()
    }

    // If we used --pid, we're done. Otherwise filter by PID in Kotlin.
    val filtered: List<String>
    if (Build.VERSION.SDK_INT >= 28) {
        filtered = lines
    } else {
        val pidPattern = Regex("\\s+${pid}\\s+")
        filtered = lines.filter { pidPattern.containsMatchIn(it) }
    }

    return filtered.filter { l ->
        when (filter) {
            DiagnosticsFilter.AMPerf -> l.contains("AMPerf") || l.contains("AMEngine") || l.contains("interactivePreview") || l.contains("sglow") || l.contains("ssharpen")
            DiagnosticsFilter.Errors -> l.contains("AndroidRuntime") || l.contains("libc") ||
                l.contains("DEBUG") || l.contains("FATAL") ||
                l.contains(" E/") || l.contains(" F/")
            DiagnosticsFilter.All -> true
        }
    }.take(2000)
}

private fun listCrashFiles(context: Context): List<File> {
    val diagDir = File(context.filesDir, "diag")
    if (!diagDir.exists()) return emptyList()
    return diagDir.listFiles { f -> f.isFile && f.name.startsWith("crash_") && f.name.endsWith(".txt") }
        ?.sortedByDescending { it.name }
        ?.toList() ?: emptyList()
}

private fun copyAllToClipboard(context: Context, logLines: List<String>, copiedMsg: String) {
    val allText = logLines.joinToString("\n")
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText("Diagnostics", allText))
    Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
}

private fun copyCrashFile(context: Context, file: File, copiedMsg: String) {
    val text = runCatching { file.readText() }.getOrDefault("")
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText("Crash Log", text))
    Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
}

private fun shareAll(context: Context, logLines: List<String>) {
    val allText = logLines.joinToString("\n")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, allText)
        putExtra(Intent.EXTRA_SUBJECT, "Dxa Diagnostics - Logcat")
    }
    try {
        context.startActivity(Intent.createChooser(intent, "Share diagnostics"))
    } catch (e: Exception) {
        Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
    }
}

private fun shareCrashFile(context: Context, file: File) {
    val text = runCatching { file.readText() }.getOrDefault("")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, "Dxa Crash Log - ${file.name}")
    }
    try {
        context.startActivity(Intent.createChooser(intent, "Share crash log"))
    } catch (e: Exception) {
        Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
    }
}

private fun saveToDownload(context: Context, scope: kotlinx.coroutines.CoroutineScope, logLines: List<String>) {
    val allText = logLines.joinToString("\n")
    val fileName = "diag_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
    
    scope.launch {
        try {
            val path = withContext(Dispatchers.IO) {
                saveToPublicDownloads(context, fileName, allText)
            }
            Toast.makeText(context, context.getString(R.string.diagnostics_saved, path), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to save: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun saveCrashFile(context: Context, scope: kotlinx.coroutines.CoroutineScope, file: File) {
    val text = runCatching { file.readText() }.getOrDefault("")
    val fileName = "crash_${file.name.removeSuffix(".txt")}.txt"
    
    scope.launch {
        try {
            val path = withContext(Dispatchers.IO) {
                saveToPublicDownloads(context, fileName, text)
            }
            Toast.makeText(context, context.getString(R.string.diagnostics_saved, path), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to save: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

private suspend fun saveToPublicDownloads(context: Context, fileName: String, content: String): String = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to create MediaStore entry")
        resolver.openOutputStream(uri).use { it?.write(content.toByteArray()) }
        fileName
    } else {
        val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.getExternalFilesDir(null)
            ?: context.filesDir
        val file = File(downloadsDir, fileName)
        file.writeText(content)
        file.absolutePath
    }
}
