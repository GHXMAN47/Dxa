package app.absentmotion.ai

import android.content.Context
import android.net.Uri
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.addImage
import app.absentmotion.editor.addVideo
import app.absentmotion.editor.keepCopy
import app.absentmotion.media.imageDeclaration
import app.absentmotion.media.videoDeclaration
import app.absentmotion.model.replaceMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.coroutines.coroutineContext

object ColabAiClient {
    private const val PREFS_NAME = "colab_ai"
    const val KEY_SERVER_URL = "colab_server_url"
    const val COLAB_NOTEBOOK_URL = "https://colab.research.google.com/"
    private const val TUNNEL_HEADER = "Bypass-Tunnel-Reminder"
    private const val TUNNEL_HEADER_VALUE = "true"
    private const val POLL_INTERVAL_MS = 1500L

    data class HealthStatus(
        val ok: Boolean,
        val device: String = "unknown",
        val gpuName: String? = null,
        val error: String? = null,
    )

    data class ProcessOptions(
        val mode: String, // "topaz" or "bg_remove"
        val scale: Float = 2.0f,
        val faceRestore: Boolean = true,
        val sharpen: Float = 0.35f,
        val targetFps: Int = 0, // 0 or 60
    )

    data class JobStatus(
        val status: String,
        val progress: Int,
        val message: String,
        val filename: String? = null,
    )

    fun getServerUrl(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SERVER_URL, "")
            .orEmpty()
            .trim()

    fun saveServerUrl(context: Context, url: String) {
        val normalized = normalizeUrl(url)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SERVER_URL, normalized)
            .apply()
    }

    fun normalizeUrl(raw: String): String =
        raw.trim().trimEnd('/')

    private fun openConnection(urlString: String, method: String, connectMs: Int = 15_000, readMs: Int = 30_000): HttpURLConnection {
        val conn = (URL(urlString).openConnection() as HttpURLConnection)
        conn.requestMethod = method
        conn.connectTimeout = connectMs
        conn.readTimeout = readMs
        conn.setRequestProperty(TUNNEL_HEADER, TUNNEL_HEADER_VALUE)
        conn.setRequestProperty("Accept", "application/json")
        return conn
    }

    private fun readBody(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
        return stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    }

    suspend fun checkHealth(serverUrl: String): HealthStatus = withContext(Dispatchers.IO) {
        val base = normalizeUrl(serverUrl)
        if (base.isEmpty()) return@withContext HealthStatus(ok = false, error = "Server URL is empty")
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection("$base/health", "GET", connectMs = 10_000, readMs = 15_000)
            val code = conn.responseCode
            val body = readBody(conn)
            if (code !in 200..299) {
                return@withContext HealthStatus(ok = false, error = "HTTP $code")
            }
            val json = JSONObject(body)
            val ok = json.optString("status") == "ok"
            val device = json.optString("device", if (json.optBoolean("gpu", false)) "gpu" else "cpu")
            val gpu = json.optString("gpu_name", "").ifEmpty { json.optString("gpu", "") }.ifEmpty { null }
            HealthStatus(ok = ok, device = device, gpuName = gpu, error = if (ok) null else json.optString("error", "Unhealthy"))
        } catch (e: Exception) {
            HealthStatus(ok = false, error = e.message ?: "Connection failed")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun submitProcess(
        serverUrl: String,
        inputFile: File,
        mimeType: String,
        options: ProcessOptions,
    ): String = withContext(Dispatchers.IO) {
        val base = normalizeUrl(serverUrl)
        require(base.isNotEmpty()) { "Colab server URL is not configured" }
        val boundary = "----DxaColabBoundary${UUID.randomUUID().toString().replace("-", "")}"
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection("$base/process", "POST", connectMs = 20_000, readMs = 120_000)
            conn.doOutput = true
            conn.doInput = true
            conn.useCaches = false
            conn.setChunkedStreamingMode(16 * 1024)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            DataOutputStream(conn.outputStream).use { out ->
                fun writeField(name: String, value: String) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
                    out.writeBytes("$value\r\n")
                }

                writeField("mode", options.mode)
                writeField("scale", options.scale.toString())
                writeField("face_restore", options.faceRestore.toString())
                writeField("sharpen", options.sharpen.toString())
                writeField("target_fps", options.targetFps.toString())

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"${inputFile.name}\"\r\n")
                out.writeBytes("Content-Type: $mimeType\r\n\r\n")
                BufferedInputStream(FileInputStream(inputFile)).use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }

            val code = conn.responseCode
            val body = readBody(conn)
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(body).optString("detail", "") }.getOrDefault("")
                throw IllegalStateException(detail.ifEmpty { "Server returned HTTP $code" })
            }
            val json = JSONObject(body)
            val jobId = json.optString("job_id", "")
            check(jobId.isNotEmpty()) { "Missing job_id in server response" }
            jobId
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun pollStatus(serverUrl: String, jobId: String): JobStatus = withContext(Dispatchers.IO) {
        val base = normalizeUrl(serverUrl)
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection("$base/status/$jobId", "GET", connectMs = 15_000, readMs = 30_000)
            val code = conn.responseCode
            val body = readBody(conn)
            if (code !in 200..299) {
                throw IllegalStateException("Status check failed (HTTP $code)")
            }
            val json = JSONObject(body)
            val status = json.optString("status", "processing").lowercase()
            val rawProgress = json.optDouble("progress", 0.0)
            val progress = if (rawProgress in 0.0..1.0 && status != "completed" && status != "done") {
                (rawProgress * 100.0).toInt().coerceIn(0, 100)
            } else {
                rawProgress.toInt().coerceIn(0, 100)
            }
            val message = json.optString("message", "")
                .ifEmpty { json.optString("detail", "") }
                .ifEmpty { json.optString("error", "") }
            val filename = json.optString("filename", "")
                .ifEmpty { json.optString("output_filename", "") }
                .ifEmpty { null }
            JobStatus(status = status, progress = progress, message = message, filename = filename)
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadResult(serverUrl: String, jobId: String, destFile: File): File = withContext(Dispatchers.IO) {
        val base = normalizeUrl(serverUrl)
        destFile.parentFile?.mkdirs()
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection("$base/download/$jobId", "GET", connectMs = 20_000, readMs = 180_000)
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = readBody(conn)
                throw IllegalStateException("Download failed (HTTP $code): $err")
            }
            val temp = File(destFile.parentFile, "${destFile.name}.part")
            conn.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!temp.renameTo(destFile)) {
                temp.copyTo(destFile, overwrite = true)
                temp.delete()
            }
            destFile
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun processClip(
        context: Context,
        state: EditorState,
        serverUrl: String,
        options: ProcessOptions,
        onProgress: (Int, String) -> Unit,
    ) {
        val layer = state.selected ?: error("No layer selected")
        val mediaFill = layer.mediaFill ?: error("Selected layer has no image or video media")
        val isVideo = mediaFill.video
        val sourceUri = Uri.parse(mediaFill.uri)

        onProgress(5, "Preparing clip for upload...")
        val cacheIn = File(context.cacheDir, "colab_ai_in").apply { mkdirs() }
        val inExt = if (isVideo) "mp4" else "png"
        val inputFile = File(cacheIn, "input_${UUID.randomUUID()}.$inExt")
        withContext(Dispatchers.IO) {
            val stream = if (sourceUri.scheme == "file") {
                val f = sourceUri.path?.let(::File)
                if (f != null && f.exists()) FileInputStream(f) else null
            } else {
                context.contentResolver.openInputStream(sourceUri)
            } ?: error("Could not read clip media")
            stream.use { input ->
                FileOutputStream(inputFile).use { output ->
                    input.copyTo(output)
                }
            }
        }

        try {
            val mimeType = if (isVideo) "video/mp4" else "image/png"
            onProgress(10, "Uploading to Colab GPU...")
            val jobId = submitProcess(serverUrl, inputFile, mimeType, options)

            var finalFilename: String? = null
            while (true) {
                coroutineContext.ensureActive()
                delay(POLL_INTERVAL_MS)
                val status = pollStatus(serverUrl, jobId)
                val statusText = status.message.ifEmpty {
                    when (status.status) {
                        "queued" -> "Queued on Colab..."
                        "processing", "running" -> "Processing on Colab GPU (${status.progress}%)..."
                        "completed", "done", "success" -> "Downloading result..."
                        else -> "Status: ${status.status}"
                    }
                }
                onProgress(status.progress.coerceIn(10, 95), statusText)
                if (status.status in setOf("completed", "done", "success")) {
                    finalFilename = status.filename
                    break
                }
                if (status.status in setOf("failed", "error")) {
                    error(status.message.ifEmpty { "Colab job failed" })
                }
            }

            onProgress(96, "Downloading output to project cache...")
            val outExt = when {
                finalFilename?.endsWith(".png", ignoreCase = true) == true -> "png"
                finalFilename?.endsWith(".mp4", ignoreCase = true) == true -> "mp4"
                options.mode == "bg_remove" && !isVideo -> "png"
                options.mode == "bg_remove" && isVideo -> "mp4"
                isVideo -> "mp4"
                else -> "png"
            }
            val cacheOut = File(context.cacheDir, "colab_ai_out").apply { mkdirs() }
            val outFile = File(cacheOut, "colab_${options.mode}_${System.currentTimeMillis()}.$outExt")
            downloadResult(serverUrl, jobId, outFile)

            val outUri = Uri.fromFile(outFile)
            val isOutVideo = outExt == "mp4"
            val decl = if (isOutVideo) videoDeclaration(context, outUri) else imageDeclaration(context, outUri)
            checkNotNull(decl) { "Downloaded output is not a valid media file" }

            val kept = state.keepCopy(context, decl, always = true)
            withContext(Dispatchers.Main) {
                val hasMediaRecord = state.scene.media(mediaFill.uri) != null
                if (hasMediaRecord && isOutVideo == isVideo) {
                    state.edit { s -> s.replaceMedia(mediaFill.uri, kept, dropMarks = true) }
                } else {
                    if (isOutVideo) state.addVideo(kept) else state.addImage(kept)
                }
                onProgress(100, "Done!")
            }
            outFile.delete()
        } finally {
            inputFile.delete()
        }
    }
}
