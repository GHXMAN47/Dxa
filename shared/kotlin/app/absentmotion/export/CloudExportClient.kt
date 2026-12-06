package app.absentmotion.export

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

data class CloudHealth(
    val ok: Boolean,
    val gpu: String,
    val version: String,
    val maxJobBytes: Long,
)

data class CloudJobCreated(
    val id: String,
    val uploadUrl: String,
)

data class CloudJobStatus(
    val id: String,
    val state: String,
    val progress: Float = 0f,
    val error: String? = null,
    val downloadUrl: String? = null,
    val estimatedSeconds: Int = 0,
)

data class CloudJobResult(
    val downloadUrl: String,
    val size: Long,
    val mime: String,
)

class CloudExportClient(
    private val baseUrl: String,
    private val pin: String,
) {
    private val timeoutMs = 30_000

    suspend fun health(): CloudHealth = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/health")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "GET"
        try {
            val code = conn.responseCode
            if (code != 200) throw CloudError("Health check failed: $code")
            val json = JSONObject(readString(conn.inputStream))
            CloudHealth(
                ok = json.getBoolean("ok"),
                gpu = json.optString("gpu", "unknown"),
                version = json.optString("version", "0"),
                maxJobBytes = json.optLong("maxJobBytes", 2L shl 30),
            )
        } finally {
            conn.disconnect()
        }
    }

    suspend fun createJob(packageSize: Long, sceneTitle: String): CloudJobCreated = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/jobs")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("X-Dxa-Token", pin)

        val body = JSONObject().put("size", packageSize).put("title", sceneTitle).toString()
        conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }

        try {
            val code = conn.responseCode
            if (code != 200 && code != 201) throw CloudError("Create job failed: $code - ${readError(conn)}")
            val json = JSONObject(readString(conn.inputStream))
            CloudJobCreated(
                id = json.getString("id"),
                uploadUrl = json.optString("uploadUrl", "$baseUrl/jobs/${json.getString("id")}/chunk"),
            )
        } finally {
            conn.disconnect()
        }
    }

    suspend fun uploadChunks(
        jobId: String,
        data: ByteArray,
        progress: (Float) -> Unit = {},
    ) {
        val totalChunks = (data.size + CloudExportClient.CloudChunkSize - 1) / CloudExportClient.CloudChunkSize
        var offset = 0
        var chunkIndex = 0

        while (offset < data.size) {
            val chunkSize = minOf(CloudExportClient.CloudChunkSize, data.size - offset)
            val chunk = data.copyOfRange(offset, offset + chunkSize)

            uploadChunk(jobId, chunkIndex, totalChunks, chunk)
            offset += chunkSize
            chunkIndex++
            progress(chunkIndex.toFloat() / totalChunks)
        }
    }

    private suspend fun uploadChunk(jobId: String, index: Int, totalChunks: Int, chunk: ByteArray) = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/jobs/$jobId/chunk")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "PUT"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        conn.setRequestProperty("X-Dxa-Token", pin)
        conn.setRequestProperty("X-Chunk-Index", index.toString())
        conn.setRequestProperty("X-Chunk-Total", totalChunks.toString())

        conn.outputStream.use { it.write(chunk) }

        try {
            val code = conn.responseCode
            if (code != 200 && code != 204) throw CloudError("Upload chunk $index failed: $code - ${readError(conn)}")
        } finally {
            conn.disconnect()
        }
    }

    suspend fun startJob(jobId: String) = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/jobs/$jobId/start")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "POST"
        conn.setRequestProperty("X-Dxa-Token", pin)

        try {
            val code = conn.responseCode
            if (code != 200 && code != 202) throw CloudError("Start job failed: $code - ${readError(conn)}")
        } finally {
            conn.disconnect()
        }
    }

    suspend fun pollJob(jobId: String): CloudJobStatus = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/jobs/$jobId")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "GET"
        conn.setRequestProperty("X-Dxa-Token", pin)

        try {
            val code = conn.responseCode
            if (code != 200) throw CloudError("Poll job failed: $code - ${readError(conn)}")
            val json = JSONObject(readString(conn.inputStream))
            CloudJobStatus(
                id = json.getString("id"),
                state = json.getString("state"),
                progress = json.optDouble("progress", 0.0).toFloat(),
                error = json.optString("error", null).takeIf { it.isNotBlank() },
                downloadUrl = json.optString("downloadUrl", null).takeIf { it.isNotBlank() },
                estimatedSeconds = json.optInt("estimatedSeconds", 0),
            )
        } finally {
            conn.disconnect()
        }
    }

    suspend fun downloadResult(jobId: String, downloadUrl: String, progress: (Float) -> Unit = {}): ByteArray = withContext(Dispatchers.IO) {
        val url = URL(downloadUrl)
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = 300_000
        conn.requestMethod = "GET"
        conn.setRequestProperty("X-Dxa-Token", pin)

        try {
            val code = conn.responseCode
            if (code != 200) throw CloudError("Download failed: $code - ${readError(conn)}")

            val contentLength = conn.contentLengthLong
            val input = conn.inputStream
            val buffer = ByteArray(1 shl 20)
            val output = ByteArrayOutputStream()
            var totalRead = 0L

            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                totalRead += count
                if (contentLength > 0) progress(totalRead.toFloat() / contentLength)
            }
            output.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    suspend fun deleteJob(jobId: String) = withContext(Dispatchers.IO) {
        val url = URL("$baseUrl/jobs/$jobId")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "DELETE"
        conn.setRequestProperty("X-Dxa-Token", pin)

        try {
            val code = conn.responseCode
            if (code != 200 && code != 204 && code != 404) {
                // Non-fatal, just log
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun readString(input: InputStream): String = input.use { it.readBytes().decodeToString(StandardCharsets.UTF_8) }

    private fun readError(conn: HttpURLConnection): String = runCatching { readString(conn.errorStream) }.getOrNull()?.takeIf { it.isNotBlank() } ?: conn.responseMessage ?: "Unknown error"

    companion object {
        internal const val CloudChunkSize = 32L * 1024 * 1024

        suspend fun testConnection(_context: Context, tunnelUrl: String, pin: String): CloudHealth {
            return CloudExportClient(tunnelUrl, pin).health()
        }
    }
}

class CloudError(message: String) : Exception(message)