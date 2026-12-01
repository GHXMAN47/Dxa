package app.absentmotion.ai

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.absentmotion.library.ProjectStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Application-scoped background AI & Twixtor runner.
 *
 * Every Twixtor (Smooth) processing/caching job and every AI tool
 * (Background Remove, Video Background Remove, Reduce Noise, AI Enhance, …)
 * runs inside this singleton [scope]. Nothing here is cancelled when a project
 * is closed, the user returns Home, another project is opened, or Dxa is
 * minimized. Jobs are tracked by [JobKey] = (projectId, layerId, taskType).
 *
 * On completion [AiTools] applies the produced output; if the owning project
 * is still open in the editor it refreshes the live canvas, otherwise the
 * target project's XML on disk is patched and saved (see [projectStore]).
 */
object BackgroundAiManager {
    /** Application-level scope; never cancelled on project exit. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // taskType constants -----------------------------------------------------
    const val TASK_BACKGROUND_REMOVE = "BackgroundRemove"
    const val TASK_VIDEO_BACKGROUND_REMOVE = "VideoBackgroundRemove"
    const val TASK_REDUCE_NOISE = "ReduceNoise"
    const val TASK_AI_ENHANCE = "AiEnhance"
    const val TASK_TWIXTOR = "Twixtor"
    const val TASK_TWIXTOR_CACHE = "TwixtorCache"

    /** (projectId, layerId, taskType). */
    data class JobKey(val projectId: String, val layerId: Long, val taskType: String)

    data class JobInfo(
        val key: JobKey,
        val taskName: String,
        val progress: Float,
        val running: Boolean,
        val cancel: () -> Unit,
    )

    /** Which project is currently open in the editor; null on Home. */
    @Volatile var openProjectId: String? = null

    /** Project store used to patch closed projects' XML on disk. */
    @Volatile var projectStore: ProjectStore? = null

    @Volatile var applicationContext: Context? = null

    private val jobs = ConcurrentHashMap<JobKey, Job>()
    private val _states = MutableStateFlow<Map<JobKey, JobInfo>>(emptyMap())
    val states: StateFlow<Map<JobKey, JobInfo>> = _states.asStateFlow()

    fun isRunning(key: JobKey): Boolean = jobs[key]?.isActive == true

    fun isProjectOpen(projectId: String): Boolean = openProjectId == projectId

    /** Jobs for a project, for Home badges / Editor ring. */
    fun jobsForProject(projectId: String): List<JobInfo> =
        _states.value.values.filter { it.running && it.key.projectId == projectId }

    fun jobForLayer(projectId: String, layerId: Long): JobInfo? =
        _states.value.values.firstOrNull { it.running && it.key.projectId == projectId && it.key.layerId == layerId }

    fun anyRunning(projectId: String): Boolean =
        _states.value.values.any { it.running && it.key.projectId == projectId }

    fun anyRunning(): Boolean = _states.value.values.any { it.running }

    /** Launch app-scoped work tracked by [key]; result handling stays with the caller. */
    fun start(
        context: Context,
        key: JobKey,
        taskName: String,
        work: suspend (report: suspend (Float, String) -> Unit) -> Unit,
    ): Job {
        val app = context.applicationContext
        applicationContext = app
        cancel(key)
        publish(key, taskName, 0f, true)
        startService(app)
        val job = scope.launch {
            try {
                work { fraction, _ -> publish(key, taskName, fraction.coerceIn(0f, 1f), true) }
                publish(key, taskName, 1f, false)
            } catch (e: CancellationException) {
                publish(key, taskName, progressOf(key), false)
                throw e
            } catch (e: Throwable) {
                publish(key, taskName, progressOf(key), false)
            } finally {
                jobs.remove(key)
            }
        }
        jobs[key] = job
        return job
    }

    /** Begin tracking a job launched by [AiTools]; pairs with [register]. */
    fun begin(context: Context, key: JobKey, taskName: String) {
        val app = context.applicationContext
        applicationContext = app
        publish(key, taskName, 0f, true)
        startService(app)
    }

    fun register(key: JobKey, job: Job) { jobs[key] = job }

    fun unregister(key: JobKey) { jobs.remove(key) }

    fun progress(key: JobKey, fraction: Float) {
        val current = _states.value[key] ?: return
        publish(key, current.taskName, fraction.coerceIn(0f, 1f), true)
    }

    fun end(key: JobKey, running: Boolean = false) {
        val current = _states.value[key]
        publish(key, current?.taskName.orEmpty(), if (running) current?.progress ?: 0f else 1f, running)
        jobs.remove(key)
    }

    fun cancel(key: JobKey) {
        jobs.remove(key)?.cancel()
        val current = _states.value[key]
        publish(key, current?.taskName.orEmpty(), current?.progress ?: 0f, false)
    }

    fun cancelAll() {
        val snapshot = jobs.values.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
        _states.value = _states.value.mapValues { it.value.copy(running = false) }
    }

    /** Never cancels application scope; called when a project closes. */
    fun projectClosed(projectId: String) {
        if (openProjectId == projectId) openProjectId = null
        // Intentionally no cancellation.
    }

    fun projectOpened(projectId: String) { openProjectId = projectId }

    fun patchClosedProject(projectId: String, transform: (app.absentmotion.model.Scene) -> app.absentmotion.model.Scene): Boolean {
        val store = projectStore ?: return false
        val scene = store.load(projectId) ?: return false
        val next = transform(scene)
        return try {
            store.save(projectId, next)
            true
        } catch (e: Exception) {
            android.util.Log.w("BackgroundAiManager", "cannot patch closed project $projectId", e)
            false
        }
    }

    fun startService(context: Context) {
        try {
            ContextCompat.startForegroundService(context, Intent().setClassName(context.packageName, SERVICE_CLASS))
        } catch (e: Exception) {
            android.util.Log.w("BackgroundAiManager", "AI foreground service unavailable", e)
        }
    }

    fun stopService(context: Context) {
        try {
            context.stopService(Intent().setClassName(context.packageName, SERVICE_CLASS))
        } catch (e: Exception) {
            android.util.Log.w("BackgroundAiManager", "cannot stop AI service", e)
        }
    }

    private fun progressOf(key: JobKey): Float = _states.value[key]?.progress ?: 0f

    private fun publish(key: JobKey, taskName: String, progress: Float, running: Boolean) {
        val current = _states.value.toMutableMap()
        current[key] = JobInfo(key, taskName.ifEmpty { current[key]?.taskName.orEmpty() }, progress.coerceIn(0f, 1f), running, { cancel(key) })
        _states.value = current
    }

    private const val SERVICE_CLASS = "app.absentmotion.ai.AiForegroundService"
}
