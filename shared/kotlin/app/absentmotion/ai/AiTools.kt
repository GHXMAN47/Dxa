package app.absentmotion.ai

import androidx.annotation.StringRes
import app.absentmotion.Feature
import app.absentmotion.R
import app.absentmotion.Risk
import app.absentmotion.RiskAsk
import app.absentmotion.Tier
import app.absentmotion.Unlock
import app.absentmotion.export.SmoothLevel
import app.absentmotion.i18n.AppText
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.Smoothing
import app.absentmotion.export.holdingVideo
import app.absentmotion.library.CrashLogs
import app.absentmotion.media.setExtractorDataSource
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.XmlNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.sqrt

enum class AiAction(@StringRes val title: Int) {
    Background(R.string.ai_remove_background), Noise(R.string.ai_reduce_noise), Video(R.string.ai_remove_background_video), Smooth(R.string.smooth_clip),
    Enhance(R.string.ai_enhance), FpsBoost(R.string.fps_boost_title), Reverse(R.string.speed_reverse);

    val offered: Boolean get() = when (this) {
        Noise -> true
        Enhance -> true
        FpsBoost -> true
        Video -> BackgroundRemoval.AVAILABLE
        Background -> BackgroundRemoval.AVAILABLE
        Smooth, Reverse -> false
    }

    fun unavailable(layer: Layer?): UiText? = when (this) {
        Background -> when {
            layer?.mediaFill?.video != false -> txt(R.string.ai_select_image_layer)
            layer.aiBuried(AiKind.Background) -> txt(R.string.ai_undo_newer_first)
            else -> null
        }
        Noise -> if (layer?.kind == "audio") null else txt(R.string.ai_select_audio_layer)
        Enhance -> when {
            layer?.mediaFill == null -> txt(R.string.ai_select_media_layer)
            layer.aiBuried(AiKind.Enhance) -> txt(R.string.ai_undo_newer_first)
            else -> null
        }
        FpsBoost -> videoReason(layer, AiKind.FpsBoost)
        Smooth -> videoReason(layer, AiKind.Smooth)
        Reverse -> videoReason(layer, null) ?: if (layer?.aiMarks.orEmpty().any { it.kind == AiKind.Smooth || it.kind == AiKind.Enhance }) txt(R.string.speed_reverse_remove_ai) else null
        Video -> videoReason(layer, null) ?: if (layer?.shape.isNullOrEmpty()) txt(R.string.ai_select_video_layer) else null
    }

    private fun videoReason(layer: Layer?, kind: AiKind?): UiText? = when {
        layer?.mediaFill?.video != true -> txt(R.string.ai_select_video_layer)
        kind != null && layer.aiBuried(kind) -> txt(R.string.ai_undo_newer_first)
        else -> null
    }
}

internal data class AiMedia(val file: File, val declaration: MediaDeclaration)
internal typealias AiProgress = suspend (Float, String) -> Unit

class AiTools(private val context: Context, internal val state: EditorState, private val scope: CoroutineScope) {
    /** Project this toolset belongs to; jobs are keyed by canonical (projectId, layerId, taskType). */
    val projectId: String get() = BackgroundAiManager.normalizeProjectId(state.projectId)

    var running by mutableStateOf<AiAction?>(null)
        private set
    var last by mutableStateOf<AiAction?>(null)
        private set
    var progress by mutableStateOf(0f)
        private set
    var message by mutableStateOf("")
        private set
    var retry by mutableStateOf<AiAction?>(null)
        private set
    var videoSetup by mutableStateOf<Layer?>(null)
    var noiseSetup by mutableStateOf<Layer?>(null)
    var noiseSource by mutableStateOf(NoiseSource.Voice)
    var noiseAmount by mutableIntStateOf(100)
    var smoothSetup by mutableStateOf<Layer?>(null)
    var smoothing by mutableStateOf(Smoothing(FrameInterpolation.Flow))
    var videoSide by mutableIntStateOf(MatteSides[1])
    internal var videoMatteOptions by mutableStateOf(VideoMatteOptions())
    var enhanceSetup by mutableStateOf<Layer?>(null)
    var enhance by mutableStateOf(EnhanceOptions())
    var fpsBoostSetup by mutableStateOf<Layer?>(null)
    internal var fpsBoostOptions by mutableStateOf(RifeBoostOptions())
    var cutoutSetup by mutableStateOf<Layer?>(null)
    var cutoutQuality by mutableStateOf(CutoutQuality.Standard)
    var beatSyncSetup by mutableStateOf<Layer?>(null)
    var beatSensitivity by mutableIntStateOf(60)
    var beatDetecting by mutableStateOf(false)
        private set
    var beatStatus by mutableStateOf("")
        private set
    internal var subject by mutableStateOf<List<Tap>>(emptyList())
    internal var edge by mutableStateOf(MatteEdge())
    private var job: Job? = null
    private var jobKey: BackgroundAiManager.JobKey? = null
    private val unlock = Unlock()
    var risk by mutableStateOf<RiskAsk?>(null)

    fun ask(risk: Risk?, go: () -> Unit) {
        if (risk == null) go() else this.risk = RiskAsk(listOf(risk)) { unlock.confirm(listOf(risk, struggle)); go() }
    }

    private val struggle = Risk(AiVerdict.Cannot, txt(R.string.ai_phone_cannot))

    private fun risks(action: AiAction, confirmed: Boolean, struggles: Boolean): List<Risk> = listOfNotNull(
        Tier.risk(Feature.AiEnhance).takeIf { action == AiAction.Enhance },
        Tier.risk(Feature.AiSmooth).takeIf { confirmed && action == AiAction.Smooth && smoothing.method == FrameInterpolation.Ai },
        Tier.risk(Feature.FlowHigh).takeIf { confirmed && action == AiAction.Smooth && smoothing.method == FrameInterpolation.Flow && smoothing.level == SmoothLevel.High },
        Tier.risk(Feature.BestCutout).takeIf { confirmed && action == AiAction.Background && cutoutSetup != null && BestCutout.offered && cutoutQuality == CutoutQuality.Best },
        struggle.takeIf { struggles },
    )

    private suspend fun <T> holdingPreview(action: AiAction, block: suspend () -> T): T =
        if (action == AiAction.Noise || action == AiAction.Background) block() else holdingVideo(state.engine::holdVideo, state.engine::releaseVideo, block)

    fun cancel() {
        jobKey?.let { BackgroundAiManager.cancel(it) }
        job?.cancel()
        message = AppText.get(R.string.ai_cancelling)
    }
    fun dismiss() { message = ""; retry = null }

    fun openBeatSync(layer: Layer?) {
        if (layer == null || (layer.kind != "audio" && layer.mediaFill?.video != true)) return
        beatStatus = ""
        beatSyncSetup = layer
    }

    fun detectBeats(layer: Layer) {
        if (beatDetecting) return
        val sensitivity = beatSensitivity
        beatDetecting = true
        beatStatus = "Detecting 40Hz–160Hz beats…"
        scope.launch {
            try {
                val markers = detectBeatMarkersForLayer(context, state.scene, layer, sensitivity)
                state.playing = false
                state.edit { it.withoutBeatMarkers().withBeatMarkers(markers) }
                beatStatus = if (markers.isEmpty()) "No beats detected" else "Placed ${markers.size} beat markers"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                beatStatus = e.message ?: "Beat detection failed"
            } finally {
                beatDetecting = false
            }
        }
    }

    fun clearBeatMarkers() {
        if (beatDetecting) return
        state.playing = false
        state.edit { it.withoutBeatMarkers() }
        beatStatus = "Cleared beat markers"
    }

    fun toggleBeatAtPlayhead() {
        if (beatDetecting) return
        state.playing = false
        val ms = state.sampleMs
        val near = state.scene.beatMarkerNear(ms, 80)
        state.edit { it.withBeatMarkerToggled(ms, 80) }
        beatStatus = if (near != null) "Removed beat at ${ms}ms" else "Added beat at ${ms}ms"
    }

    fun removeBeatNearPlayhead() {
        if (beatDetecting) return
        val near = state.scene.beatMarkerNear(state.sampleMs, 80) ?: return
        state.playing = false
        state.edit { it.withoutBeatMarker(near) }
        beatStatus = "Removed beat at ${near}ms"
    }

    fun addBeatAtPlayhead() {
        if (beatDetecting) return
        val ms = state.sampleMs.coerceAtLeast(0)
        if (state.scene.beatMarkerNear(ms, 80) != null) return
        state.playing = false
        state.edit { it.withBeatMarkers(listOf(ms)) }
        beatStatus = "Added beat at ${ms}ms"
    }

    fun gotoBeat(direction: Int) {
        val beats = state.scene.beatMarkers
        if (beats.isEmpty()) return
        val now = state.sampleMs
        val target = if (direction < 0) beats.lastOrNull { it < now - 20 } else beats.firstOrNull { it > now + 20 }
        if (target != null) {
            state.playing = false
            state.frame = state.scene.frameAt(target).coerceIn(0, maxOf(state.scene.lastFrame, 0))
        }
    }

    fun thinBeatMarkers() {
        if (beatDetecting || state.scene.beatMarkers.size <= 1) return
        state.playing = false
        state.edit { it.withThinnedBeatMarkers() }
        beatStatus = "Kept every 2nd beat (${state.scene.beatMarkers.size} left)"
    }

    fun apply(action: AiAction, confirmed: Boolean = false, target: Long? = null, struggles: Boolean = false) {
        if (running != null || BackgroundAiManager.anyRunning(projectId)) return
        val layer = (target ?: state.selectedId)?.let(state.scene::layer)
        action.unavailable(layer)?.let { message = AppText.get(it); return }
        layer ?: return
        val risks = risks(action, confirmed, struggles)
        unlock.pending(risks).takeIf { it.isNotEmpty() }?.let { open ->
            risk = RiskAsk(open) { unlock.confirm(open + struggle); apply(action, confirmed, target, struggles) }
            return
        }
        if (action == AiAction.Reverse && layer.reverseMark != null) {
            dismiss()
            state.playing = false
            state.edit { it.unreversed(layer.id) }
            return
        }
        if (action == AiAction.Video && !confirmed) {
            if (retry != action) subject = emptyList()
            dismiss()
            videoSetup = layer
            return
        }
        if (action == AiAction.Noise && !confirmed) {
            dismiss()
            noiseSetup = layer
            return
        }
        if (action == AiAction.Smooth && !confirmed) {
            dismiss()
            if (risks(action, true, false).isNotEmpty()) smoothing = smoothing.copy(method = FrameInterpolation.Flow, level = SmoothLevel.Medium)
            smoothSetup = layer
            return
        }
        if (action == AiAction.Enhance && !confirmed) {
            dismiss()
            enhance = EnhanceOptions(max = !layer.mediaFill!!.video && app.absentmotion.platform.PlatformFeatures.desktop)
            enhanceSetup = layer
            return
        }
        if (action == AiAction.FpsBoost && !confirmed) {
            dismiss()
            fpsBoostSetup = layer
            return
        }
        if (action == AiAction.Background && !confirmed) {
            if (retry != action) Cutout.parse(layer.backgroundMark?.node?.get("option")).let { subject = it.keep; edge = it.edge }
            dismiss()
            cutoutQuality = CutoutQuality.Standard
            cutoutSetup = layer
            return
        }
        if (action == AiAction.Background && cutoutSetup != null && CutoutChoice.of(context).asks(BestCutout.kept)) CutoutChoice.of(context).choose(cutoutQuality)
        val quality = if (BestCutout.kept) CutoutChoice.of(context).quality(true) else cutoutQuality.takeIf { BestCutout.offered && cutoutSetup != null } ?: CutoutQuality.Standard
        unlock.spend()
        cutoutSetup = null
        videoSetup = null
        noiseSetup = null
        smoothSetup = null
        enhanceSetup = null
        fpsBoostSetup = null
        state.playing = false
        state.effectBrowserOpen = false
        running = action; last = action; progress = 0f; message = AppText.get(R.string.ai_preparing); retry = null
        val taskType = when (action) {
            AiAction.Background -> BackgroundAiManager.TASK_BACKGROUND_REMOVE
            AiAction.Video -> BackgroundAiManager.TASK_VIDEO_BACKGROUND_REMOVE
            AiAction.Noise -> BackgroundAiManager.TASK_REDUCE_NOISE
            AiAction.Enhance -> BackgroundAiManager.TASK_AI_ENHANCE
            AiAction.FpsBoost -> BackgroundAiManager.TASK_FPS_BOOST
            AiAction.Smooth -> BackgroundAiManager.TASK_TWIXTOR
            AiAction.Reverse -> BackgroundAiManager.TASK_REVERSE
        }
        val key = BackgroundAiManager.JobKey(projectId, layer.id, taskType)
        val taskName = AppText.get(action.title)
        jobKey = key
        BackgroundAiManager.begin(context, key, taskName)
        job = scope.launch(Dispatchers.Main.immediate) {
            var result: AiMedia? = null
            var committed = false
            var fallback: Int? = null
            try { CrashLogs.during("running AI ${action.name.lowercase()}") { Tier.unlocking(risks.mapNotNull { it.key as? Feature }) { holdingPreview(action) {
                val report: AiProgress = { fraction, text ->
                    withContext(Dispatchers.Main) { progress = fraction.coerceIn(0f, 1f); message = text }
                    BackgroundAiManager.progress(key, fraction.coerceIn(0f, 1f), text)
                }
                fun ensureTargetStillValid() {
                    if (BackgroundAiManager.isProjectOpen(projectId) && state.activeEditor) {
                        check(state.scene.layer(layer.id) != null) { AppText.get(R.string.ai_layer_changed) }
                    }
                }
                val completedJob: BackgroundAiManager.CompletedJob = if (action == AiAction.Enhance) {
                    val options = enhance.forPlatform(layer.mediaFill?.video == false, app.absentmotion.platform.PlatformFeatures.desktop)
                    val media = checkNotNull(state.scene.media(layer.mediaFill!!.uri)) { AppText.get(R.string.ai_video_missing) }
                    val downloadingText = AppText.get(R.string.ai_downloading_model)
                    for (model in options.models) if (!model.installed(context)) {
                        report(0f, downloadingText)
                        model.download(context) { fraction ->
                            progress = fraction.coerceIn(0f, 1f)
                            BackgroundAiManager.progress(key, fraction.coerceIn(0f, 1f), downloadingText)
                        }
                    }
                    val image = !layer.mediaFill!!.video
                    val output = withContext(Dispatchers.IO) {
                        (if (image) AiEnhance.image(context, layer.mediaFill!!.uri, media, options, report) else AiEnhance.run(context, layer, media, options, report)).also { result = it }
                    }
                    ensureActive()
                    ensureTargetStillValid()
                    val attribute = if (image) "fillImage" else "fillVideo"
                    val extra = if (image) mapOf("attribute" to attribute) else emptyMap()
                    BackgroundAiManager.CompletedJob(
                        projectId = projectId,
                        layerId = layer.id,
                        taskType = BackgroundAiManager.TASK_AI_ENHANCE,
                        outputPath = output.file.absolutePath,
                        outputUri = output.declaration.uri,
                        mediaXml = output.declaration.node.toXml(),
                        originalUri = layer.node[attribute],
                        originalMediaXml = media.node.toXml(),
                        option = options.xml,
                        attribute = attribute,
                        extraJson = BackgroundAiManager.encodeStringMap(extra),
                    )
                } else if (action == AiAction.FpsBoost) {
                    val fillUri = layer.mediaFill!!.uri
                    val media = checkNotNull(
                        state.scene.media(fillUri)
                            ?: state.project.media(fillUri)
                            ?: layer.aiMarks.firstOrNull { it.result == fillUri }?.media
                            ?: withContext(Dispatchers.IO) { probeVideoMedia(context, fillUri) },
                    ) { AppText.get(R.string.ai_video_missing) }
                    val chosen = fpsBoostOptions
                    if (!RifeV46Model.isInstalled(context)) {
                        val downloadingText = AppText.get(R.string.fps_boost_downloading)
                        report(0f, downloadingText)
                        RifeV46Model.download(context) { fraction ->
                            progress = fraction.coerceIn(0f, 1f)
                            BackgroundAiManager.progress(key, fraction.coerceIn(0f, 1f), downloadingText)
                        }
                    }
                    val output = withContext(BackgroundAiManager.backgroundDispatcher) {
                        RifeFpsBoost.run(context, layer, media, chosen, report).also { result = it }
                    }
                    ensureActive()
                    ensureTargetStillValid()
                    BackgroundAiManager.CompletedJob(
                        projectId = projectId,
                        layerId = layer.id,
                        taskType = BackgroundAiManager.TASK_FPS_BOOST,
                        outputPath = output.file.absolutePath,
                        outputUri = output.declaration.uri,
                        mediaXml = output.declaration.node.toXml(),
                        originalUri = layer.node["fillVideo"],
                        originalMediaXml = media.node.toXml(),
                        option = chosen.optionString,
                        attribute = "fillVideo",
                    )
                } else if (action == AiAction.Video) {
                    val media = checkNotNull(state.scene.media(layer.mediaFill!!.uri)) { AppText.get(R.string.ai_video_missing) }
                    val keep = subject
                    val matteOpts = videoMatteOptions
                    val matte = withContext(Dispatchers.IO) { VideoBackground.run(context, layer, media, videoSide, keep, matteOpts, report).also { result = it.media } }
                    ensureActive()
                    ensureTargetStillValid()
                    val groupId = Layer.newId()
                    var matteId = Layer.newId()
                    if (matteId == groupId) matteId = Layer.newId()
                    BackgroundAiManager.CompletedJob(
                        projectId = projectId,
                        layerId = layer.id,
                        taskType = BackgroundAiManager.TASK_VIDEO_BACKGROUND_REMOVE,
                        outputPath = matte.media.file.absolutePath,
                        outputUri = matte.media.declaration.uri,
                        mediaXml = matte.media.declaration.node.toXml(),
                        frameWidth = matte.frameWidth,
                        frameHeight = matte.frameHeight,
                        matteId = matteId,
                        groupId = groupId,
                    )
                } else if (action == AiAction.Smooth) {
                    val previous = layer.aiMarks.firstOrNull { it.kind == AiKind.Smooth }
                    val base = layer.smoothSource(previous)
                    val source = base.mediaFill!!.uri
                    val media = checkNotNull(previous?.media ?: state.scene.media(source)) { AppText.get(R.string.ai_video_missing) }
                    val chosen = smoothing
                    val downloadingText = AppText.get(R.string.ai_downloading_model)
                    if (chosen.method == FrameInterpolation.Ai && !AiSmooth.installed(context, chosen.level)) {
                        report(0f, downloadingText)
                        AiSmooth.download(context, chosen.level) { fraction ->
                            progress = fraction.coerceIn(0f, 1f)
                            BackgroundAiManager.progress(key, fraction.coerceIn(0f, 1f), downloadingText)
                        }
                    }
                    val fps = state.scene.fps
                    val facts = smoothPlan(base, media, fps, chosen)?.let { smoothFacts(base, it, fps) }.orEmpty()
                    val output = withContext(BackgroundAiManager.backgroundDispatcher) {
                        ClipSmooth.run(context, state.engine, base, media, fps, chosen, report).also { result = it }
                    }
                    ensureActive()
                    ensureTargetStillValid()
                    BackgroundAiManager.CompletedJob(
                        projectId = projectId,
                        layerId = layer.id,
                        taskType = BackgroundAiManager.TASK_TWIXTOR,
                        outputPath = output.file.absolutePath,
                        outputUri = output.declaration.uri,
                        mediaXml = output.declaration.node.toXml(),
                        originalUri = source,
                        originalMediaXml = media.node.toXml(),
                        option = chosen.option,
                        attribute = "fillVideo",
                        shift = base.processFromMs,
                        factsJson = BackgroundAiManager.encodeStringMap(facts),
                    )
                } else if (action == AiAction.Reverse) {
                    val media = checkNotNull(state.scene.media(layer.mediaFill!!.uri)) { AppText.get(R.string.ai_video_missing) }
                    val output = withContext(Dispatchers.IO) { ClipReverse.run(context, layer, media, report).also { result = it.media } }
                    ensureActive()
                    ensureTargetStillValid()
                    BackgroundAiManager.CompletedJob(
                        projectId = projectId,
                        layerId = layer.id,
                        taskType = BackgroundAiManager.TASK_REVERSE,
                        outputPath = output.media.file.absolutePath,
                        outputUri = output.media.declaration.uri,
                        mediaXml = output.media.declaration.node.toXml(),
                        originalMediaXml = media.node.toXml(),
                        mirrorUs = output.mirrorUs,
                    )
                } else {
                    val mark = layer.backgroundMark?.takeIf { action == AiAction.Background }
                    val source = if (action == AiAction.Noise) layer.node["src"]!! else mark?.original ?: layer.node["fillImage"]!!
                    val original = state.scene.media(source) ?: mark?.media
                    val cutout = Cutout(subject, edge)
                    var note: Int? = null
                    val downloadingText = AppText.get(R.string.ai_downloading_model)
                    withContext(Dispatchers.IO) {
                        result = when (action) {
                            AiAction.Background -> {
                                val limit = state.engine.maxPictureSize()
                                bestOrStandard(quality,
                                    install = {
                                        if (!AiModel.Cutout.installed(context)) report(0f, downloadingText)
                                        BestCutout.install(context) { fraction ->
                                            progress = fraction.coerceIn(0f, 1f)
                                            BackgroundAiManager.progress(key, fraction.coerceIn(0f, 1f), downloadingText)
                                        }
                                    },
                                    best = { BestCutout.run(context, source, original, limit, cutout, report) },
                                    standard = { BackgroundRemoval.run(context, source, original, limit, cutout, report) },
                                ).also { note = it.note }.value
                            }
                            else -> {
                                val model = try {
                                    if (!AiModel.Noise.installed(context)) {
                                        report(0f, downloadingText)
                                        AiModel.Noise.download(context) { fraction ->
                                            progress = fraction.coerceIn(0f, 1f)
                                            BackgroundAiManager.progress(key, fraction.coerceIn(0f, 1f), downloadingText)
                                        }
                                    }
                                    AiModel.Noise.verify(context)
                                    AiModel.Noise.file(context, NOISE_MODEL)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    note = R.string.ai_noise_fallback_download
                                    null
                                }
                                NoiseReduction.run(context, source, noiseSource, noiseAmount / 100.0, model, report)
                            }
                        }
                    }
                    ensureActive()
                    ensureTargetStillValid()
                    val output = result!!
                    val kind = if (action == AiAction.Noise) AiKind.Noise else AiKind.Background
                    val attr = kind.attribute!!
                    val usedOption = if (kind == AiKind.Noise) noiseSource.xml else cutout.option
                    fallback = note
                    BackgroundAiManager.CompletedJob(
                        projectId = projectId,
                        layerId = layer.id,
                        taskType = taskType,
                        outputPath = output.file.absolutePath,
                        outputUri = output.declaration.uri,
                        mediaXml = output.declaration.node.toXml(),
                        originalUri = source,
                        originalMediaXml = original?.node?.toXml(),
                        option = (usedOption ?: ""),
                        attribute = attr,
                    )
                }
                committed = true
                BackgroundAiManager.completeJob(context, completedJob)
                message = fallback?.let { AppText.get(it) } ?: ""
                if (BackgroundAiManager.isProjectOpen(projectId) && state.activeEditor && fallback == null && action != AiAction.Reverse && state.panel != EditorPanel.Speed) {
                    state.panel = EditorPanel.Tools
                    state.effectBrowserOpen = false
                }
            } } } } catch (_: CancellationException) {
                message = AppText.get(R.string.ai_cancelled)
            } catch (e: ModelNotReady) {
                message = e.message ?: AppText.get(R.string.ai_model_not_ready_default); retry = action
            } catch (e: Exception) {
                message = app.absentmotion.i18n.failureText(AppText.get(R.string.ai_unable_to_process), e); retry = action
            } catch (_: OutOfMemoryError) {
                message = AppText.get(if (action == AiAction.Background) R.string.ai_out_of_memory_image else R.string.ai_out_of_memory_media); retry = action
            } catch (_: LinkageError) {
                message = AppText.get(when (action) {
                    AiAction.Noise -> R.string.ai_noise_unavailable
                    AiAction.Enhance, AiAction.FpsBoost -> R.string.ai_runtime_unavailable
                    else -> R.string.ai_background_unavailable
                })
            } finally {
                if (!committed) result?.file?.delete()
                running = null
                BackgroundAiManager.end(key, false)
                BackgroundAiManager.unregister(key)
                if (jobKey == key) jobKey = null
            }
        }
        job?.let { BackgroundAiManager.register(key, it) }
    }
}

internal const val MAX_MATTE_PIXELS = 16_000_000L

internal fun matteLimit(width: Int, height: Int, limit: Int, maxPixels: Long = MAX_MATTE_PIXELS): Int {
    val side = maxOf(width, height)
    val fit = (side * sqrt(maxPixels.toDouble() / (width.toLong() * height))).toLong()
    return minOf(limit.toLong(), fit).toInt().coerceAtLeast(1)
}

internal fun aiFile(context: Context, extension: String): File {
    val directory = File(checkNotNull(context.getExternalFilesDir(null)) { AppText.get(R.string.ai_storage_unavailable) }, "ai")
    check(directory.isDirectory || directory.mkdirs()) { AppText.get(R.string.ai_storage_cannot_create) }
    return File(directory, "${UUID.randomUUID()}.$extension")
}

internal fun aiMedia(context: Context, file: File, type: String, extra: Map<String, String>): AiMedia {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file).toString()
    return AiMedia(file, MediaDeclaration(XmlNode("media", linkedMapOf(
        "uri" to uri, "filename" to file.name, "title" to file.name, "type" to type,
        "size" to "${file.length()}", "infoUpdated" to "${System.currentTimeMillis()}",
    ) + extra)))
}

private fun probeVideoMedia(context: Context, uri: String): MediaDeclaration? {
    val extractor = MediaExtractor()
    return try {
        setExtractorDataSource(extractor, context, uri)
        val idx = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: return null
        val fmt = extractor.getTrackFormat(idx)
        val w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
        val h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
        val dur = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        val fps = if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() else 30f
        MediaDeclaration(XmlNode("media", linkedMapOf(
            "uri" to uri,
            "type" to "video/mp4",
            "width" to "$w",
            "height" to "$h",
            "duration" to "$dur",
            "fps" to app.absentmotion.model.fpsText(fps),
        )))
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { extractor.release() }
    }
}
