package android.app

open class ActivityManager {
    val memoryClass: Int get() = (Runtime.getRuntime().maxMemory() / 1048576).toInt().coerceIn(256, 2048)
    val largeMemoryClass: Int get() = memoryClass
    val isLowRamDevice: Boolean get() = false
    class MemoryInfo { @JvmField var availMem = Runtime.getRuntime().maxMemory(); @JvmField var totalMem = physicalMemory; @JvmField var lowMemory = false; @JvmField var threshold = 0L }
    fun getMemoryInfo(info: MemoryInfo) {}
    class RunningAppProcessInfo { @JvmField var importance = IMPORTANCE_FOREGROUND; @JvmField var lastTrimLevel = 0; companion object { const val IMPORTANCE_FOREGROUND = 100; const val IMPORTANCE_VISIBLE = 200; const val IMPORTANCE_CACHED = 400 } }
    fun getHistoricalProcessExitReasons(pkg: String?, pid: Int, max: Int): List<ApplicationExitInfo> = emptyList()
    fun setProcessStateSummary(bytes: ByteArray?) {}
    companion object {
        val Desktop = ActivityManager()
        @JvmStatic fun getMyMemoryState(info: RunningAppProcessInfo) {}
    }
}

class ApplicationExitInfo {
    var reason: Int = 0
    var timestamp: Long = 0
    var pid: Int = 0
    var importance: Int = 0
    var description: String? = null
}

private val physicalMemory: Long by lazy {
    runCatching { (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize }.getOrNull()?.takeIf { it > 0 }
        ?: Runtime.getRuntime().maxMemory()
}
