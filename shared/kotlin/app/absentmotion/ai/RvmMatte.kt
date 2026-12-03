package app.absentmotion.ai

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class VideoMatteOptions(
    val lowLightBoost: Boolean = true,
    val shiftEdge: Float = -0.8f,
    val feather: Float = 1.5f,
    val contrastPercent: Int = 20,
    val decontaminatePercent: Int = 45,
)

internal object RvmModel {
    private val PARAM_URLS = listOf(
        "https://github.com/JiPaix/webcam-blur/releases/download/ncnn-models-1/rvm_mobilenetv3.ncnn.param",
        "https://ghfast.top/https://github.com/JiPaix/webcam-blur/releases/download/ncnn-models-1/rvm_mobilenetv3.ncnn.param",
    )
    private val BIN_URLS = listOf(
        "https://github.com/JiPaix/webcam-blur/releases/download/ncnn-models-1/rvm_mobilenetv3.ncnn.bin",
        "https://ghfast.top/https://github.com/JiPaix/webcam-blur/releases/download/ncnn-models-1/rvm_mobilenetv3.ncnn.bin",
    )
    private const val PARAM_NAME = "rvm_mobilenetv3_fp16.param"
    private const val BIN_NAME = "rvm_mobilenetv3_fp16.bin"
    private const val MIN_PARAM_BYTES = 10L * 1024L
    private const val MIN_BIN_BYTES = 1024L * 1024L
    private const val EXPECTED_TOTAL_BYTES = 7_600_000L
    private const val MAX_REDIRECTS = 8

    var revision by mutableIntStateOf(0)

    fun dir(context: Context): File = File(context.filesDir, "models/rvm")
    fun paramFile(context: Context): File = File(dir(context), PARAM_NAME)
    fun binFile(context: Context): File = File(dir(context), BIN_NAME)

    fun isInstalled(context: Context): Boolean {
        val p = paramFile(context)
        val b = binFile(context)
        return p.isFile && p.length() > MIN_PARAM_BYTES && b.isFile && b.length() > MIN_BIN_BYTES
    }

    suspend fun download(context: Context, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val targetDir = dir(context)
        check(targetDir.isDirectory || targetDir.mkdirs()) {
            AppText.get(R.string.ai_cannot_create_model_storage)
        }
        val paramPart = File(targetDir, "$PARAM_NAME.part")
        val binPart = File(targetDir, "$BIN_NAME.part")
        paramPart.delete()
        binPart.delete()

        app.absentmotion.platform.MobileData.check()
        try {
            downloadWithFallback(PARAM_URLS, paramPart, MIN_PARAM_BYTES, 0f, 0.05f, onProgress)
            downloadWithFallback(BIN_URLS, binPart, MIN_BIN_BYTES, 0.05f, 1.0f, onProgress)
            val paramDest = paramFile(context)
            val binDest = binFile(context)
            paramDest.delete()
            binDest.delete()
            check(paramPart.renameTo(paramDest) && binPart.renameTo(binDest)) {
                AppText.get(R.string.ai_cannot_create_model_storage)
            }
            onProgress(1f)
            revision++
        } catch (e: CancellationException) {
            paramPart.delete()
            binPart.delete()
            throw e
        } catch (e: IOException) {
            paramPart.delete()
            binPart.delete()
            throw IOException(AppText.get(R.string.rvm_download_offline), e)
        } catch (t: Throwable) {
            paramPart.delete()
            binPart.delete()
            throw t
        }
    }

    private suspend fun downloadWithFallback(
        urls: List<String>,
        dest: File,
        minBytes: Long,
        startFrac: Float,
        endFrac: Float,
        onProgress: (Float) -> Unit,
    ) {
        var lastError: Throwable? = null
        for (url in urls) {
            try {
                dest.delete()
                downloadFile(url, dest, minBytes, startFrac, endFrac, onProgress)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
                dest.delete()
            }
        }
        throw (lastError ?: IOException(AppText.get(R.string.rvm_download_offline)))
    }

    private suspend fun downloadFile(
        url: String,
        dest: File,
        minBytes: Long,
        startFrac: Float,
        endFrac: Float,
        onProgress: (Float) -> Unit,
    ) {
        var currentUrl = url
        var redirects = 0
        var conn: HttpURLConnection? = null
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val nextConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "AbsentMotion/1.0")
                }
                conn = nextConn
                val code = nextConn.responseCode
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 ||
                    code == 308
                ) {
                    val location = nextConn.getHeaderField("Location")
                        ?: throw IOException(AppText.get(R.string.ai_download_failed_http, code.toString()))
                    nextConn.disconnect()
                    conn = null
                    redirects++
                    check(redirects <= MAX_REDIRECTS) {
                        AppText.get(R.string.ai_download_failed_http, code.toString())
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                check(code == HttpURLConnection.HTTP_OK) {
                    AppText.get(R.string.ai_download_failed_http, code.toString())
                }
                val total = nextConn.contentLengthLong.takeIf { it > 0L } ?: EXPECTED_TOTAL_BYTES
                var read = 0L
                val buf = ByteArray(16 * 1024)
                BufferedInputStream(nextConn.inputStream, 32 * 1024).use { input ->
                    FileOutputStream(dest).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            read += n
                            val f = (read.toFloat() / total).coerceIn(0f, 1f)
                            onProgress(startFrac + (endFrac - startFrac) * f)
                        }
                    }
                }
                check(dest.length() > minBytes) { AppText.get(R.string.rvm_download_offline) }
                break
            }
        } finally {
            conn?.disconnect()
        }
    }
}
