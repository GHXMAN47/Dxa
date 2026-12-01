package app.absentmotion.ai

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.absentmotion.R
import app.absentmotion.i18n.inAppLanguage
import kotlinx.coroutines.flow.StateFlow

/**
 * Foreground service backing [BackgroundAiManager].
 *
 * Holds a partial [PowerManager.WAKE_LOCK] while any app-scoped Twixtor/AI job
 * runs, shows an ongoing notification with the task name, live 0%–100% progress
 * and a working **Cancel** action. Registered in AndroidManifest with
 * `FOREGROUND_SERVICE` + `WAKE_LOCK`.
 */
class AiForegroundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { update() }
    private var shownPercent = -1
    private var shownTitle: String? = null
    private var lock: PowerManager.WakeLock? = null

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) BackgroundAiManager.cancelAll()
        ensureChannel()
        startForegroundNow()
        acquireLock()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MS)
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val channel = NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.ai_preparing)).build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }

    private fun startForegroundNow() {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, progressNotification(), serviceType())
            else startForeground(NOTIFICATION_ID, progressNotification())
        } catch (e: Exception) {
            android.util.Log.w("AMAi", "AI job runs without its notification", e)
            stopSelf()
        }
    }

    private fun serviceType(): Int =
        if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

    private fun acquireLock() {
        if (lock != null) return
        lock = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "absentmotion:ai")
                .apply { setReferenceCounted(false); acquire(WAKE_MS) }
        }.getOrNull()
    }

    private fun unlock() {
        lock?.takeIf { it.isHeld }?.release()
        lock = null
    }

    private fun update() {
        val running = runningJobs()
        if (running.isEmpty()) return finish()
        val percent = percent(running)
        val title = title(running)
        if (percent != shownPercent || title != shownTitle) {
            shownPercent = percent
            shownTitle = title
            post(progressNotification())
        }
        handler.postDelayed(tick, TICK_MS)
    }

    private fun finish() {
        unlock()
        handler.removeCallbacks(tick)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun post(notification: Notification) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            android.util.Log.w("AMAi", "notifications are off", e)
        }
    }

    private fun runningJobs(): List<BackgroundAiManager.JobInfo> =
        states().value.values.filter { it.running }

    private fun states(): StateFlow<Map<BackgroundAiManager.JobKey, BackgroundAiManager.JobInfo>> =
        BackgroundAiManager.states

    private fun percent(running: List<BackgroundAiManager.JobInfo>): Int {
        if (running.isEmpty()) return 100
        val avg = running.sumOf { it.progress.toDouble() } / running.size
        return (avg * 100).toInt().coerceIn(0, 100)
    }

    private fun title(running: List<BackgroundAiManager.JobInfo>): String {
        val first = running.firstOrNull()?.taskName?.takeIf { it.isNotEmpty() }
        return first ?: getString(R.string.ai_preparing)
    }

    private fun progressNotification(): Notification {
        val running = runningJobs()
        val percent = percent(running)
        val taskName = title(running)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(taskName)
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp())
            .addAction(0, getString(R.string.cancel), cancelIntent())
            .build()
    }

    private fun cancelIntent(): PendingIntent =
        PendingIntent.getService(this, 1, Intent(this, AiForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun openApp(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Cannot keep running: stop without cancelling app-scoped work.
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        unlock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "app.absentmotion.ai.CANCEL"
        private const val CHANNEL = "ai"
        private const val NOTIFICATION_ID = 7102
        private const val TICK_MS = 500L
        private const val WAKE_MS = 6L * 60 * 60 * 1000
    }
}
