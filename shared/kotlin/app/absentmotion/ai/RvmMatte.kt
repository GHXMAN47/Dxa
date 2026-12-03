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
    private const val PARAM_URL =
        "https://github.com/DefTruth/lite.ai.toolkit/releases/download/v0.1.0/rvm_mobilenetv3_fp16.param"
    private const val BIN_URL =
        "https://github.com/DefTruth/lite.ai.toolkit/releases/download/v0.1.0/rvm_mobilenetv3_fp16.bin"
    private const val PARAM_NAME = "rvm_mobilenetv3_fp16.param"
    private const val BIN_NAME = "rvm_mobilenetv3_fp16.bin"
    private const val EXPECTED_TOTAL_BYTES = 15_000_000L

    var revision by mutableIntStateOf(0)

    fun dir(context: Context): File = File(context.filesDir, "models/rvm")
    fun paramFile(context: Context): File = File(dir(context), PARAM_NAME)
    fun binFile(context: Context): File = File(dir(context), BIN_NAME)

    fun isInstalled(context: Context): Boolean {
        val p = paramFile(context)
        val b = binFile(context)
        return p.isFile && p.length() > 0L && b.isFile && b.length() > 0L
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
            downloadFile(PARAM_URL, paramPart, 0f, 0.05f, onProgress)
            downloadFile(BIN_URL, binPart, 0.05f, 1.0f, onProgress)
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

    private suspend fun downloadFile(
        url: String,
        dest: File,
        startFrac: Float,
        endFrac: Float,
        onProgress: (Float) -> Unit,
    ) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            check(code == HttpURLConnection.HTTP_OK) {
                AppText.get(R.string.ai_download_failed_http, code.toString())
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: EXPECTED_TOTAL_BYTES
            var read = 0L
            val buf = ByteArray(16 * 1024)
            BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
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
            check(dest.length() > 0L) { AppText.get(R.string.rvm_download_offline) }
        } finally {
            conn.disconnect()
        }
    }
}
