package app.absentmotion

import android.app.Application
import android.os.Build
import android.util.Log
import app.absentmotion.platform.versionCodeLong
import app.absentmotion.platform.versionName
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.runCatching

class DxaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        cleanOldCrashes()
        installUncaughtExceptionHandler()
    }

    private fun cleanOldCrashes() {
        runCatching {
            val diagDir = File(filesDir, "diag")
            if (diagDir.exists()) {
                val files = diagDir.listFiles { f -> f.isFile && f.name.startsWith("crash_") && f.name.endsWith(".txt") }
                if (files != null && files.size > 20) {
                    files.sortByDescending { it.name }
                    for (i in 20 until files.size) {
                        files[i].delete()
                    }
                }
            }
        }
    }

    private fun installUncaughtExceptionHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val diagDir = File(filesDir, "diag")
                diagDir.mkdirs()
                val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                val timeStr = dateFormat.format(Date())
                val crashFile = File(diagDir, "crash_$timeStr.txt")

                val vName = versionName(this)
                val vCode = runCatching {
                    packageManager.getPackageInfo(packageName, 0).versionCodeLong
                }.getOrDefault(0L)

                val timeFormatted = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                val content = buildString {
                    append("Timestamp: ").append(timeFormatted).append("\n")
                    append("VersionName: ").append(vName).append("\n")
                    append("VersionCode: ").append(vCode).append("\n")
                    append("Manufacturer: ").append(Build.MANUFACTURER).append("\n")
                    append("Model: ").append(Build.MODEL).append("\n")
                    append("SDK_INT: ").append(Build.VERSION.SDK_INT).append("\n")
                    append("Thread: ").append(thread.name).append("\n\n")
                    append("Stack Trace:\n")
                    append(Log.getStackTraceString(throwable))
                }
                crashFile.writeText(content)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
