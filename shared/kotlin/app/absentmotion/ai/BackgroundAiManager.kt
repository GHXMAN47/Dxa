package app.absentmotion.ai

import android.content.Context
import android.content.Intent
import android.os.Process
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Application-scoped background AI & Twixtor runner.
 *
 * Every Twixtor (Smooth) processing/caching job and every AI tool
 * (Background Remove, Video Background Remove, Reduce Noise, AI Enhance, …)
 * runs inside this singleton [scope]. Nothing here is cancelled when a project
 * is closed, the user returns Home, another project is opened, or Dxa is
 * minimized. Jobs are tracked by [JobKey] = (normalized projectId, layerId, taskType).
 *
 * Completed outputs are persisted in app storage and recorded in a persistent
 * store before being applied immediately to either the live open editor or the
 * closed project XML on disk via [ProjectStore] (and also re-checked when any
 * project opens in EditorState).
 */
object BackgroundAiManager {
    private val workerSeq = AtomicInteger(1)

    /** Dedicated low-priority background dispatcher so UI and Skia preview always win scheduling. */
    val backgroundDispatcher: CoroutineDispatcher = Executors.newCachedThreadPool { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "am-ai-bg-${workerSeq.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()

    /** Application-level scope; never cancelled on project exit. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + backgroundDispatcher)

    // taskType constants -----------------------------------------------------
    const val TASK_BACKGROUND_REMOVE = "BackgroundRemove"
    const val TASK_VIDEO_BACKGROUND_REMOVE = "VideoBackgroundRemove"
    const val TASK_REDUCE_NOISE = "ReduceNoise"
    const val TASK_AI_ENHANCE = "AiEnhance"
    const val TASK_TWIXTOR = "Twixtor"
    const val TASK_TWIXTOR_CACHE = "TwixtorCache"
    const val TASK_FPS_BOOST = "FpsBoost"
    const val TASK_REVERSE = "Reverse"

    /** (projectId, layerId, taskType). */
    data class JobKey(val projectId: String, val layerId: Long, val taskType: String)

    data class JobInfo(
        val key: JobKey,
        val taskName: String,
        val progress: Float,
        val running: Boolean,
        val cancel: () -> Unit,
        val message: String = "",
    )

    data class CompletedJob(
        val projectId: String,
        val layerId: Long,
        val taskType: String,
        val outputPath: String,
        val outputUri: String,
        val mediaXml: String,
        val originalUri: String? = null,
        val originalMediaXml: String? = null,
        val option: String = "",
        val attribute: String = "",
        val shift: Int = 0,
        val frameWidth: Int = 0,
        val frameHeight: Int = 0,
        val matteId: Long = 0L,
        val groupId: Long = 0L,
        val extraJson: String = "",
        val factsJson: String = "",
        val mirrorUs: Long = 0L,
        val completedAtMs: Long = System.currentTimeMillis(),
    )

    private data class CompletedKey(val projectId: String, val layerId: Long, val taskType: String)

    /** Normalizes any path/filename/whitespace variant to the canonical saved project folder/file ID. */
    fun normalizeProjectId(id: String): String {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".xml")
    }

    fun normalizeKey(key: JobKey): JobKey {
        val pid = normalizeProjectId(key.projectId)
        return if (pid == key.projectId) key else key.copy(projectId = pid)
    }

    private val _turboMode = MutableStateFlow(false)
    val turboMode: StateFlow<Boolean> = _turboMode.asStateFlow()

    private val _isPausedByUser = MutableStateFlow(false)
    val isPausedByUser: StateFlow<Boolean> = _isPausedByUser.asStateFlow()

    private val _isAutoPaused = MutableStateFlow(false)
    val isAutoPaused: StateFlow<Boolean> = _isAutoPaused.asStateFlow()

    private val lastInteractionNs = AtomicLong(Long.MIN_VALUE)
    private val editorPlaying = AtomicBoolean(false)

    val isUserInteracting: Boolean
        get() {
            if (editorPlaying.get()) return true
            val last = lastInteractionNs.get()
            return last != Long.MIN_VALUE && (System.nanoTime() - last) < 1_500_000_000L
        }

    fun notifyUserInteraction() {
        lastInteractionNs.set(System.nanoTime())
    }

    fun setEditorPlaying(playing: Boolean) {
        editorPlaying.set(playing)
        if (playing) notifyUserInteraction()
    }

    fun togglePause() {
        _isPausedByUser.value = !_isPausedByUser.value
    }

    fun toggleTurbo() {
        _turboMode.value = !_turboMode.value
    }

    suspend fun awaitExecutionSlot(isInteractiveUiActive: Boolean = openProjectId != null) {
        currentCoroutineContext().ensureActive()
        while (_isPausedByUser.value) {
            _isAutoPaused.value = false
            delay(100L)
            currentCoroutineContext().ensureActive()
        }
        if (!_turboMode.value) {
            if (isInteractiveUiActive && isUserInteracting) {
                _isAutoPaused.value = true
                while (!_turboMode.value && !_isPausedByUser.value && isUserInteracting) {
                    delay(100L)
                    currentCoroutineContext().ensureActive()
                }
                _isAutoPaused.value = false
                while (_isPausedByUser.value) {
                    delay(100L)
                    currentCoroutineContext().ensureActive()
                }
            }
            if (!_turboMode.value) {
                delay(if (isInteractiveUiActive) 120L else 80L)
            }
        } else {
            _isAutoPaused.value = false
        }
        currentCoroutineContext().ensureActive()
    }

    /** Which project is currently open in the editor (canonical ID); null on Home. */
    @Volatile var openProjectId: String? = null

    /** Project store used to patch closed projects' XML on disk. */
    @Volatile var projectStore: ProjectStore? = null

    @Volatile var applicationContext: Context? = null

    private val jobs = ConcurrentHashMap<JobKey, Job>()
    private val liveAppliers = ConcurrentHashMap<String, (CompletedJob) -> Boolean>()
    private val _states = MutableStateFlow<Map<JobKey, JobInfo>>(emptyMap())
    val states: StateFlow<Map<JobKey, JobInfo>> = _states.asStateFlow()

    private val completedLock = Any()
    private val pendingCompleted = LinkedHashMap<CompletedKey, CompletedJob>()
    private var completedLoaded = false

    fun isRunning(key: JobKey): Boolean = jobs[normalizeKey(key)]?.isActive == true

    fun isProjectOpen(projectId: String): Boolean {
        val pid = normalizeProjectId(projectId)
        return pid.isNotEmpty() && openProjectId == pid
    }

    /** Jobs for a project, for Home badges / Editor ring. */
    fun jobsForProject(projectId: String): List<JobInfo> {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty()) return emptyList()
        return _states.value.values.filter { it.running && normalizeProjectId(it.key.projectId) == pid }
    }

    fun jobForLayer(projectId: String, layerId: Long): JobInfo? {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty()) return null
        return _states.value.values.firstOrNull { it.running && normalizeProjectId(it.key.projectId) == pid && it.key.layerId == layerId }
    }

    fun anyRunning(projectId: String): Boolean {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty()) return false
        return _states.value.values.any { it.running && normalizeProjectId(it.key.projectId) == pid }
    }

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
        val canonicalKey = normalizeKey(key)
        cancel(canonicalKey)
        publish(canonicalKey, taskName, 0f, true)
        startService(app)
        val job = scope.launch {
            try {
                work { fraction, text -> publish(canonicalKey, taskName, fraction.coerceIn(0f, 1f), true, text) }
                publish(canonicalKey, taskName, 1f, false)
            } catch (e: CancellationException) {
                publish(canonicalKey, taskName, progressOf(canonicalKey), false)
                throw e
            } catch (_: Throwable) {
                publish(canonicalKey, taskName, progressOf(canonicalKey), false)
            } finally {
                jobs.remove(canonicalKey)
            }
        }
        jobs[canonicalKey] = job
        return job
    }

    /** Begin tracking a job launched by [AiTools] or [SmoothKeeper]; pairs with [register]. */
    fun begin(context: Context, key: JobKey, taskName: String) {
        val app = context.applicationContext
        applicationContext = app
        val canonicalKey = normalizeKey(key)
        publish(canonicalKey, taskName, 0f, true, "")
        startService(app)
    }

    fun register(key: JobKey, job: Job) { jobs[normalizeKey(key)] = job }

    fun unregister(key: JobKey) { jobs.remove(normalizeKey(key)) }

    fun progress(key: JobKey, fraction: Float, message: String = "") {
        val canonicalKey = normalizeKey(key)
        val current = _states.value[canonicalKey] ?: return
        publish(canonicalKey, current.taskName, fraction.coerceIn(0f, 1f), true, message)
    }

    fun end(key: JobKey, running: Boolean = false) {
        val canonicalKey = normalizeKey(key)
        val current = _states.value[canonicalKey]
        publish(canonicalKey, current?.taskName.orEmpty(), if (running) current?.progress ?: 0f else 1f, running)
        jobs.remove(canonicalKey)
    }

    fun cancel(key: JobKey) {
        val canonicalKey = normalizeKey(key)
        jobs.remove(canonicalKey)?.cancel()
        val current = _states.value[canonicalKey]
        publish(canonicalKey, current?.taskName.orEmpty(), current?.progress ?: 0f, false)
    }

    fun cancelAll() {
        val snapshot = jobs.values.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
        _states.value = _states.value.mapValues { it.value.copy(running = false) }
    }

    fun projectOpened(projectId: String, applier: ((CompletedJob) -> Boolean)? = null) {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty()) return
        openProjectId = pid
        if (applier != null) liveAppliers[pid] = applier
    }

    /** Never cancels application scope; called when a project closes. */
    fun projectClosed(projectId: String) {
        val pid = normalizeProjectId(projectId)
        liveAppliers.remove(pid)
        if (openProjectId == pid) openProjectId = null
        // Intentionally no cancellation.
    }

    fun patchClosedProject(projectId: String, transform: (Scene) -> Scene?): Boolean {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty()) return false
        val store = projectStore ?: applicationContext?.let(::ProjectStore) ?: return false
        return store.patch(pid, transform)
    }

    suspend fun completeJob(context: Context, rawJob: CompletedJob): Boolean = withContext(NonCancellable) {
        val app = context.applicationContext
        applicationContext = app
        val job = rawJob.copy(projectId = normalizeProjectId(rawJob.projectId))
        if (job.projectId.isEmpty()) return@withContext false

        // Persist finished result metadata + output path immediately before trying live/disk apply.
        recordCompleted(app, job)

        val applier = if (isProjectOpen(job.projectId)) liveAppliers[job.projectId] else null
        if (applier != null) {
            val appliedLive = withContext(Dispatchers.Main.immediate) {
                if (isProjectOpen(job.projectId)) runCatching { applier(job) }.getOrDefault(false) else false
            }
            if (appliedLive) {
                markCompletedApplied(app, listOf(job))
                return@withContext true
            }
        }

        // If editor is closed (or closing), immediately patch the saved project XML via ProjectStore.
        if (!isProjectOpen(job.projectId)) {
            val patched = withContext(Dispatchers.IO) {
                patchClosedProject(job.projectId) { scene -> applyCompletedJobToScene(scene, job) ?: scene }
            }
            if (patched) {
                markCompletedApplied(app, listOf(job))
                return@withContext true
            }
        }
        false
    }

    fun flushPendingToClosedProject(projectId: String): Boolean {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty() || isProjectOpen(pid)) return false
        val pending = unappliedCompletedJobs(pid)
        if (pending.isEmpty()) return false
        val patched = patchClosedProject(pid) { scene ->
            var cur = scene
            for (job in pending) {
                if (job.outputPath.isNotEmpty() && !File(job.outputPath).isFile) continue
                cur = applyCompletedJobToScene(cur, job) ?: cur
            }
            cur
        }
        if (patched) markCompletedApplied(applicationContext, pending)
        return patched
    }

    fun unappliedCompletedJobs(projectId: String): List<CompletedJob> {
        val pid = normalizeProjectId(projectId)
        if (pid.isEmpty()) return emptyList()
        synchronized(completedLock) {
            ensureCompletedLoaded(applicationContext)
            return pendingCompleted.values.filter { it.projectId == pid }
        }
    }

    fun markCompletedApplied(context: Context?, applied: List<CompletedJob>) {
        if (applied.isEmpty()) return
        val app = context?.applicationContext ?: applicationContext
        synchronized(completedLock) {
            ensureCompletedLoaded(app)
            var removed = false
            for (job in applied) {
                val key = CompletedKey(normalizeProjectId(job.projectId), job.layerId, job.taskType)
                val existing = pendingCompleted[key]
                if (existing != null && existing.outputUri == job.outputUri) {
                    pendingCompleted.remove(key)
                    removed = true
                }
            }
            if (removed) writeCompletedLocked(app)
        }
    }

    fun applyCompletedJobToScene(scene: Scene, job: CompletedJob): Scene? {
        val outputDecl = runCatching { MediaDeclaration(XmlNode.parse(job.mediaXml)) }.getOrNull() ?: return null
        val originalDecl = job.originalMediaXml?.let { runCatching { MediaDeclaration(XmlNode.parse(it)) }.getOrNull() }

        fun updateAnywhere(root: Scene, targetId: Long, change: (Layer) -> Layer): Scene {
            if (root.layer(targetId) != null) return root.update(targetId, change = change)
            return Scene(
                root.node.copy(
                    children = root.node.children.map { child ->
                        if (child.name != "embedScene") child
                        else {
                            val inner = child.child("scene")?.let(::Scene) ?: return@map child
                            val updated = updateAnywhere(inner, targetId, change)
                            if (updated.node === inner.node) child else child.withChild("scene", updated.node)
                        }
                    },
                ),
            )
        }

        fun findAnywhere(root: Scene, targetId: Long): Layer? {
            root.layer(targetId)?.let { return it }
            for (child in root.node.children) {
                if (child.name == "embedScene") {
                    child.child("scene")?.let(::Scene)?.let { findAnywhere(it, targetId) }?.let { return it }
                }
            }
            return null
        }

        if (job.taskType == TASK_VIDEO_BACKGROUND_REMOVE) {
            val target = scene.layer(job.layerId)
            if (target == null) {
                if (job.groupId != 0L && scene.layer(job.groupId) != null) return scene
                return applyNestedVideoMatte(scene, job, outputDecl)
            }
            if (target.aiMarks.any { it.kind == AiKind.Video } || scene.media(job.outputUri) != null && job.groupId != 0L && scene.layer(job.groupId) != null) {
                return scene
            }
            val groupId = job.groupId.takeIf { it != 0L && scene.layer(it) == null } ?: scene.freeLayerId()
            var matteId = job.matteId.takeIf { it != 0L && it != groupId && scene.layer(it) == null } ?: scene.freeLayerId()
            if (matteId == groupId) matteId = scene.freeLayerId()
            val withMatte = scene.withVideoMatte(target, outputDecl, job.frameWidth, job.frameHeight, matteId, groupId) ?: return null
            return withMatte.update(groupId) { it.withAiMark(AiKind.Video, null, null) }
        }

        val existing = findAnywhere(scene, job.layerId) ?: return null
        return when (job.taskType) {
            TASK_AI_ENHANCE -> {
                val attr = job.attribute.ifEmpty { if (existing.mediaFill?.video == false) "fillImage" else "fillVideo" }
                if (existing.node[attr] == job.outputUri && existing.aiMarks.any { it.kind == AiKind.Enhance && it.result == job.outputUri }) return scene
                val extra = parseStringMap(job.extraJson)
                updateAnywhere(scene, job.layerId) { current ->
                    current.copy(node = current.node.with(attr, job.outputUri))
                        .withAiMark(AiKind.Enhance, current.node[attr] ?: job.originalUri, job.outputUri, job.option, originalDecl, extra = extra)
                }.withMedia(outputDecl)
            }
            TASK_FPS_BOOST -> {
                if (existing.node["fillVideo"] == job.outputUri && existing.aiMarks.any { it.kind == AiKind.FpsBoost && it.result == job.outputUri }) return scene
                val source = job.originalUri ?: existing.node["fillVideo"] ?: return null
                updateAnywhere(scene, job.layerId) { current ->
                    current.copy(node = current.node.with("fillVideo", job.outputUri))
                        .withAiMark(AiKind.FpsBoost, source, job.outputUri, job.option, originalDecl)
                }.withMedia(outputDecl)
            }
            TASK_TWIXTOR, TASK_TWIXTOR_CACHE -> {
                if (existing.node["fillVideo"] == job.outputUri && existing.aiMarks.any { it.kind == AiKind.Smooth && it.result == job.outputUri }) return scene
                val source = job.originalUri ?: existing.node["fillVideo"] ?: return null
                val facts = parseStringMap(job.factsJson)
                updateAnywhere(scene, job.layerId) { current ->
                    current.copy(node = current.node.with("fillVideo", job.outputUri))
                        .shiftedMedia(-job.shift)
                        .withAiMark(AiKind.Smooth, source, job.outputUri, job.option, originalDecl, job.shift, facts)
                }.withMedia(outputDecl)
            }
            TASK_BACKGROUND_REMOVE, TASK_REDUCE_NOISE -> {
                val kind = if (job.taskType == TASK_REDUCE_NOISE) AiKind.Noise else AiKind.Background
                val attr = job.attribute.ifEmpty { kind.attribute ?: "fillImage" }
                if (existing.node[attr] == job.outputUri && existing.aiMarks.any { it.kind == kind && it.result == job.outputUri }) return scene
                updateAnywhere(scene, job.layerId) { current ->
                    val base = if (kind == AiKind.Background && current.backgroundMark == null) current.withoutAiMark(kind) else current
                    base.copy(node = base.node.with(attr, job.outputUri))
                        .withAiMark(kind, base.node[attr] ?: job.originalUri, job.outputUri, job.option, originalDecl)
                }.withMedia(outputDecl)
            }
            TASK_REVERSE -> {
                if (existing.reverseMark?.result == job.outputUri) return scene
                updateAnywhere(scene, job.layerId) { current ->
                    current.reversedTo(job.outputUri, job.mirrorUs, originalDecl)
                }.withMedia(outputDecl)
            }
            else -> null
        }
    }

    private fun applyNestedVideoMatte(scene: Scene, job: CompletedJob, outputDecl: MediaDeclaration): Scene? {
        for (child in scene.node.children) {
            if (child.name != "embedScene") continue
            val inner = child.child("scene")?.let(::Scene) ?: continue
            val nextInner = applyCompletedJobToScene(inner, job) ?: continue
            return Scene(
                scene.node.copy(
                    children = scene.node.children.map {
                        if (it === child) child.withChild("scene", nextInner.node) else it
                    },
                ),
            )
        }
        return null
    }

    fun startService(context: Context) {
        try {
            context.startForegroundService(Intent().setClassName(context.packageName, SERVICE_CLASS))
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

    private fun progressOf(key: JobKey): Float = _states.value[normalizeKey(key)]?.progress ?: 0f

    private fun publish(key: JobKey, taskName: String, progress: Float, running: Boolean, message: String = "") {
        val canonicalKey = normalizeKey(key)
        val current = _states.value.toMutableMap()
        val prev = current[canonicalKey]
        val resolvedName = taskName.ifEmpty { prev?.taskName.orEmpty() }
        val resolvedMessage = if (message.isNotEmpty() || !running) message else prev?.message.orEmpty()
        current[canonicalKey] = JobInfo(canonicalKey, resolvedName, progress.coerceIn(0f, 1f), running, { cancel(canonicalKey) }, resolvedMessage)
        _states.value = current
    }

    private fun recordCompleted(context: Context?, job: CompletedJob) {
        val app = context?.applicationContext ?: applicationContext
        synchronized(completedLock) {
            ensureCompletedLoaded(app)
            val key = CompletedKey(job.projectId, job.layerId, job.taskType)
            pendingCompleted[key] = job
            writeCompletedLocked(app)
        }
    }

    private fun ensureCompletedLoaded(context: Context?) {
        if (completedLoaded) return
        val file = completedStoreFile(context) ?: return
        completedLoaded = true
        if (!file.isFile) return
        runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pid = normalizeProjectId(obj.optString("projectId"))
                val layerId = obj.optLong("layerId", 0L)
                val taskType = obj.optString("taskType")
                val outputPath = obj.optString("outputPath")
                val outputUri = obj.optString("outputUri")
                val mediaXml = obj.optString("mediaXml")
                if (pid.isEmpty() || layerId == 0L || taskType.isEmpty() || outputUri.isEmpty() || mediaXml.isEmpty()) continue
                val parsed = CompletedJob(
                    projectId = pid,
                    layerId = layerId,
                    taskType = taskType,
                    outputPath = outputPath,
                    outputUri = outputUri,
                    mediaXml = mediaXml,
                    originalUri = obj.optString("originalUri").takeIf { it.isNotEmpty() },
                    originalMediaXml = obj.optString("originalMediaXml").takeIf { it.isNotEmpty() },
                    option = obj.optString("option"),
                    attribute = obj.optString("attribute"),
                    shift = obj.optInt("shift", 0),
                    frameWidth = obj.optInt("frameWidth", 0),
                    frameHeight = obj.optInt("frameHeight", 0),
                    matteId = obj.optLong("matteId", 0L),
                    groupId = obj.optLong("groupId", 0L),
                    extraJson = obj.optString("extraJson"),
                    factsJson = obj.optString("factsJson"),
                    mirrorUs = obj.optLong("mirrorUs", 0L),
                    completedAtMs = obj.optLong("completedAtMs", 0L),
                )
                pendingCompleted[CompletedKey(pid, layerId, taskType)] = parsed
            }
        }
    }

    private fun writeCompletedLocked(context: Context?) {
        val file = completedStoreFile(context) ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            for (job in pendingCompleted.values) {
                arr.put(
                    JSONObject()
                        .put("projectId", job.projectId)
                        .put("layerId", job.layerId)
                        .put("taskType", job.taskType)
                        .put("outputPath", job.outputPath)
                        .put("outputUri", job.outputUri)
                        .put("mediaXml", job.mediaXml)
                        .put("originalUri", job.originalUri.orEmpty())
                        .put("originalMediaXml", job.originalMediaXml.orEmpty())
                        .put("option", job.option)
                        .put("attribute", job.attribute)
                        .put("shift", job.shift)
                        .put("frameWidth", job.frameWidth)
                        .put("frameHeight", job.frameHeight)
                        .put("matteId", job.matteId)
                        .put("groupId", job.groupId)
                        .put("extraJson", job.extraJson)
                        .put("factsJson", job.factsJson)
                        .put("mirrorUs", job.mirrorUs)
                        .put("completedAtMs", job.completedAtMs),
                )
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    private fun completedStoreFile(context: Context?): File? {
        val dir = context?.filesDir ?: return null
        return File(dir, "ai/completed_jobs.json")
    }

    internal fun encodeStringMap(map: Map<String, String>): String {
        if (map.isEmpty()) return ""
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        return obj.toString()
    }

    private fun parseStringMap(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            for (key in obj.keys()) out[key] = obj.optString(key)
            out
        }.getOrDefault(emptyMap())
    }

    private const val SERVICE_CLASS = "app.absentmotion.ai.AiForegroundService"
}
