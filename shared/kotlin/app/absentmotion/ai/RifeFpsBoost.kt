package app.absentmotion.ai

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Process
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.media.setExtractorDataSource
import app.absentmotion.media.validateEncodedMp4
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.fpsText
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
import java.nio.ByteBuffer
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class RifeTargetFps(@StringRes val labelRes: Int) {
    Fps60(R.string.fps_boost_60),
    Fps120(R.string.fps_boost_120),
    Fps2x(R.string.fps_boost_2x),
}

internal enum class RifeResolution(@StringRes val labelRes: Int, val maxShortEdge: Int) {
    Fast540p(R.string.fps_boost_fast_540p, 540),
    Balanced720p(R.string.fps_boost_balanced_720p, 720),
    Original(R.string.fps_boost_original, Int.MAX_VALUE),
}

internal data class RifeBoostOptions(
    val target: RifeTargetFps = RifeTargetFps.Fps60,
    val resolution: RifeResolution = RifeResolution.Balanced720p,
    val fixChoppy: Boolean = true,
    val sceneCutProtection: Boolean = true,
    val motionBlurPercent: Int = 15,
    val saveToSavedClips: Boolean = false,
) {
    val optionString: String
        get() = "${target.name}:${resolution.name}:$fixChoppy:$sceneCutProtection:$motionBlurPercent:$saveToSavedClips"
}

internal object RifeV46Model {
    private const val ZIP_URL =
        "https://github.com/nihui/rife-ncnn-vulkan/releases/download/20221029/rife-ncnn-vulkan-20221029-ubuntu.zip"
    private const val ENTRY_PARAM = "rife-v4.6/flownet.param"
    private const val ENTRY_BIN = "rife-v4.6/flownet.bin"
    private const val EXPECTED_ZIP_BYTES = 28_000_000L

    var revision by mutableIntStateOf(0)

    fun dir(context: Context): File = File(context.filesDir, "models/rife-v4.6")
    fun paramFile(context: Context): File = File(dir(context), "flownet.param")
    fun binFile(context: Context): File = File(dir(context), "flownet.bin")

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
        val paramPart = File(targetDir, "flownet.param.part")
        val binPart = File(targetDir, "flownet.bin.part")
        paramPart.delete()
        binPart.delete()

        app.absentmotion.platform.MobileData.check()
        val conn = (URL(ZIP_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            check(code == HttpURLConnection.HTTP_OK) {
                AppText.get(R.string.ai_download_failed_http, code.toString())
            }
            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: EXPECTED_ZIP_BYTES
            var readBytes = 0L
            var gotParam = false
            var gotBin = false
            val buf = ByteArray(16 * 1024)

            val countingStream = object : java.io.FilterInputStream(BufferedInputStream(conn.inputStream, 32 * 1024)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) {
                        readBytes += n
                        onProgress((readBytes.toFloat() / totalBytes).coerceIn(0f, 0.96f))
                    }
                    return n
                }
            }

            ZipInputStream(countingStream).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.replace('\\', '/')
                    val outFile = when {
                        name.endsWith(ENTRY_PARAM) -> paramPart.also { gotParam = true }
                        name.endsWith(ENTRY_BIN) -> binPart.also { gotBin = true }
                        else -> null
                    }
                    if (outFile != null) {
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = zip.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                    }
                    zip.closeEntry()
                    if (gotParam && gotBin) break
                }
            }

            check(gotParam && gotBin && paramPart.length() > 0L && binPart.length() > 0L) {
                AppText.get(R.string.fps_boost_download_offline)
            }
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
            throw IOException(AppText.get(R.string.fps_boost_download_offline), e)
        } catch (t: Throwable) {
            paramPart.delete()
            binPart.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }
}

internal object RifeFpsBoost {
    private const val DUP_MAD_THRESHOLD = 1.8f
    private const val TIMEOUT_US = 10_000L
    private const val DRAIN_EOS_TIMEOUT_US = 25_000L
    private const val MAX_DRAIN_TRY_AGAIN = 200
    private val SOFTWARE_AVC_ENCODERS = listOf("c2.android.avc.encoder", "OMX.google.h264.encoder")

    private data class PassResult(
        val codecName: String,
        val outW: Int,
        val outH: Int,
        val targetFps: Int,
        val spanUs: Long,
        val decodedFrames: Int,
        val queuedToEncoder: Int,
        val encodedVideoFrames: Int,
    )

    suspend fun run(
        context: Context,
        layer: Layer,
        media: MediaDeclaration,
        options: RifeBoostOptions,
        progress: AiProgress,
    ): AiMedia = withContext(BackgroundAiManager.backgroundDispatcher) {
        val turboAtStart = BackgroundAiManager.turboMode.value
        Process.setThreadPriority(if (turboAtStart) Process.THREAD_PRIORITY_BACKGROUND else Process.THREAD_PRIORITY_LOWEST)
        check(AiNative.loaded) { AppText.get(R.string.ai_runtime_unavailable) }
        check(RifeV46Model.isInstalled(context)) { AppText.get(R.string.ai_model_not_ready_default) }

        val fill = checkNotNull(layer.mediaFill?.takeIf { it.video }) { AppText.get(R.string.ai_select_video_layer) }
        val paramPath = RifeV46Model.paramFile(context).absolutePath
        val binPath = RifeV46Model.binFile(context).absolutePath
        val canUseGpu = AiNative.gpu != null && AiDevice.gpuOn(context) && !app.absentmotion.Tier.openGl
        val useGpu = canUseGpu && turboAtStart
        val maxThreads = if (turboAtStart) 4 else 2

        var handle = AiNative.nativeRifeOpen(paramPath, binPath, useGpu, maxThreads)
        if (handle == 0L && useGpu) {
            handle = AiNative.nativeRifeOpen(paramPath, binPath, false, maxThreads)
        }
        check(handle != 0L) { AppText.get(R.string.ai_model_failed) }

        val outFile = aiFile(context, "mp4")
        val tmpFile = File(outFile.parentFile, "${outFile.name}.tmp")
        tmpFile.delete()
        var success = false

        try {
            var passResult: PassResult? = null
            var hwFailure: Throwable? = null
            try {
                passResult = runPass(
                    context = context,
                    fillUri = fill.uri,
                    inTimeMs = fill.inTime,
                    outTimeMs = fill.outTime,
                    media = media,
                    options = options,
                    handle = handle,
                    tmpFile = tmpFile,
                    preferSoftware = false,
                    progress = progress,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                hwFailure = t
            }

            if (passResult == null || (passResult.encodedVideoFrames == 0 && passResult.decodedFrames > 0)) {
                tmpFile.delete()
                try {
                    passResult = runPass(
                        context = context,
                        fillUri = fill.uri,
                        inTimeMs = fill.inTime,
                        outTimeMs = fill.outTime,
                        media = media,
                        options = options,
                        handle = handle,
                        tmpFile = tmpFile,
                        preferSoftware = true,
                        progress = progress,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (swFailure: Throwable) {
                    if (hwFailure != null) swFailure.addSuppressed(hwFailure)
                    throw swFailure
                }
            }

            val finalResult = checkNotNull(passResult)
            check(finalResult.encodedVideoFrames > 0) {
                "FPS Boost produced 0 encoded video frames (decoded=${finalResult.decodedFrames}, queued=${finalResult.queuedToEncoder}, encoded=${finalResult.encodedVideoFrames}, codec=${finalResult.codecName})"
            }
            validateEncodedMp4(tmpFile, finalResult.encodedVideoFrames, "FPS Boost")
            check(tmpFile.renameTo(outFile) || (tmpFile.copyTo(outFile, overwrite = true).let { tmpFile.delete(); true })) {
                "Failed to finalize FPS Boost MP4"
            }

            if (options.saveToSavedClips) {
                val clipsDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "saved_clips")
                if (clipsDir.isDirectory || clipsDir.mkdirs()) {
                    outFile.copyTo(File(clipsDir, "fps_boost_${System.currentTimeMillis()}.mp4"), overwrite = true)
                }
            }

            aiMedia(
                context,
                outFile,
                "video/mp4",
                mapOf(
                    "width" to "${finalResult.outW}",
                    "height" to "${finalResult.outH}",
                    "orientation" to "0",
                    "duration" to "${finalResult.spanUs}",
                    "fps" to fpsText(finalResult.targetFps.toFloat()),
                ),
            ).also { success = true }
        } finally {
            AiNative.nativeRifeClose(handle)
            tmpFile.delete()
            if (!success) outFile.delete()
        }
    }

    private suspend fun runPass(
        context: Context,
        fillUri: String,
        inTimeMs: Int,
        outTimeMs: Int,
        media: MediaDeclaration,
        options: RifeBoostOptions,
        handle: Long,
        tmpFile: File,
        preferSoftware: Boolean,
        progress: AiProgress,
    ): PassResult {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            progress(0f, AppText.get(R.string.ai_preparing))
            setExtractorDataSource(extractor, context, fillUri)
            val videoTrackIdx = findTrack(extractor, "video/")
            check(videoTrackIdx >= 0) { AppText.get(R.string.ai_video_missing) }
            val videoFormat = extractor.getTrackFormat(videoTrackIdx)
            val audioTrackIdx = findTrack(extractor, "audio/")

            val srcW = videoFormat.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) videoFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            val rotW = if (rotation == 90 || rotation == 270) srcH else srcW
            val rotH = if (rotation == 90 || rotation == 270) srcW else srcH

            val maxShortEdge = options.resolution.maxShortEdge
            val scale = if (maxShortEdge == Int.MAX_VALUE) {
                1.0
            } else {
                min(1.0, maxShortEdge.toDouble() / max(1, min(rotW, rotH)))
            }
            val outW = (((rotW * scale).roundToInt() / 2) * 2).coerceAtLeast(64)
            val outH = (((rotH * scale).roundToInt() / 2) * 2).coerceAtLeast(64)

            val srcFps = media.fps ?: (if (videoFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() else 30f)
            val targetFps = when (options.target) {
                RifeTargetFps.Fps60 -> 60
                RifeTargetFps.Fps120 -> 120
                RifeTargetFps.Fps2x -> (srcFps * 2f).roundToInt().coerceIn(24, 240)
            }
            val durationUs = if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) videoFormat.getLong(MediaFormat.KEY_DURATION) else (media.duration.coerceAtLeast(1L))
            val fromUs = (inTimeMs.toLong().coerceAtLeast(0L)) * 1000L
            val endTimeMs = outTimeMs.takeIf { it > 0 && it < Int.MAX_VALUE }?.toLong()
            val endUs = endTimeMs?.let { min(durationUs, it * 1000L) } ?: durationUs
            val spanUs = (endUs - fromUs).coerceAtLeast(100_000L)
            val totalOutFrames = max(2, ((spanUs / 1_000_000.0) * targetFps).roundToInt())

            // Configure decoder
            val mime = videoFormat.getString(MediaFormat.KEY_MIME)!!
            videoFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val dec = MediaCodec.createDecoderByType(mime).apply {
                configure(videoFormat, null, null, 0)
                start()
            }
            decoder = dec
            extractor.selectTrack(videoTrackIdx)
            if (fromUs > 0L) extractor.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            // Configure encoder (Samsung Exynos-safe: never force KEY_PROFILE without KEY_LEVEL)
            val bitrate = (outW.toLong() * outH * targetFps / 5L).coerceIn(2_000_000L, 120_000_000L).toInt()
            val (enc, codecName) = openAvcEncoder(outW, outH, targetFps, bitrate, preferSoftware)
            encoder = enc

            val mx = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mx
            val muxAudioFormat = if (audioTrackIdx >= 0) extractor.getTrackFormat(audioTrackIdx) else null
            var muxVideoTrack = -1
            var muxAudioTrack = -1
            var muxStarted = false
            var decodedFrames = 0
            var queuedToEncoder = 0
            var encodedVideoFrames = 0

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var decInputDone = false
            var decOutputDone = false

            val argbA = IntArray(outW * outH)
            val argbB = IntArray(outW * outH)
            val argbCandidate = IntArray(outW * outH)
            val argbOut = IntArray(outW * outH)
            var hasA = false
            var tA = 0L
            var hasB = false
            var tB = 0L
            var outIndex = 0
            val motionBlur = (options.motionBlurPercent.coerceIn(0, 100)) / 100f
            val engineLabel = if (AiNative.nativeRifeOnGpu(handle)) "Vulkan GPU" else "CPU (2T)"
            val boostStartNs = System.nanoTime()

            fun startMuxerIfNeeded() {
                if (!muxStarted) {
                    muxVideoTrack = mx.addTrack(enc.outputFormat)
                    if (muxAudioFormat != null) {
                        muxAudioTrack = runCatching { mx.addTrack(muxAudioFormat) }.getOrDefault(-1)
                    }
                    mx.start()
                    muxStarted = true
                }
            }

            fun drainEncoder(endOfStream: Boolean) {
                var eosQueued = !endOfStream
                var tryAgainCount = 0
                while (true) {
                    if (!eosQueued) {
                        val idx = enc.dequeueInputBuffer(TIMEOUT_US)
                        if (idx >= 0) {
                            enc.queueInputBuffer(idx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosQueued = true
                            tryAgainCount = 0
                        }
                    }
                    val outIdx = enc.dequeueOutputBuffer(encInfo, if (endOfStream) DRAIN_EOS_TIMEOUT_US else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            if (eosQueued) {
                                tryAgainCount++
                                if (tryAgainCount >= MAX_DRAIN_TRY_AGAIN) break
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> startMuxerIfNeeded()
                        outIdx >= 0 -> {
                            tryAgainCount = 0
                            val buf = enc.getOutputBuffer(outIdx)
                            if (buf != null && encInfo.size > 0 && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                startMuxerIfNeeded()
                                buf.position(encInfo.offset)
                                buf.limit(encInfo.offset + encInfo.size)
                                mx.writeSampleData(muxVideoTrack, buf, encInfo)
                                encodedVideoFrames++
                            }
                            val eos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            enc.releaseOutputBuffer(outIdx, false)
                            if (eos) break
                        }
                    }
                }
            }

            fun feedEncoderFrame(argb: IntArray, ptsUs: Long) {
                while (true) {
                    val inIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inputSize = checkNotNull(enc.getInputBuffer(inIdx)) { "Encoder input buffer was null ($codecName)" }.capacity()
                        val img = checkNotNull(enc.getInputImage(inIdx)) { AppText.get(R.string.ai_encoder_no_image) }
                        writeArgbToYuv420Image(argb, outW, outH, img)
                        enc.queueInputBuffer(inIdx, 0, inputSize, ptsUs, 0)
                        queuedToEncoder++
                        break
                    }
                    drainEncoder(false)
                }
                drainEncoder(false)
            }

            suspend fun nextDecodedFrame(dst: IntArray): Long? {
                var tryAgainCount = 0
                while (!decOutputDone) {
                    currentCoroutineContext().ensureActive()
                    BackgroundAiManager.awaitExecutionSlot(BackgroundAiManager.openProjectId != null)
                    Process.setThreadPriority(if (BackgroundAiManager.turboMode.value) Process.THREAD_PRIORITY_BACKGROUND else Process.THREAD_PRIORITY_LOWEST)
                    if (!decInputDone) {
                        val inIdx = dec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val buf = dec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(buf, 0)
                            if (sampleSize < 0) {
                                dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                decInputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                dec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = dec.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (decInputDone) {
                                tryAgainCount++
                                if (tryAgainCount >= MAX_DRAIN_TRY_AGAIN) {
                                    decOutputDone = true
                                    return null
                                }
                            }
                        }
                        outIdx >= 0 -> {
                            tryAgainCount = 0
                            val eos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val pts = decInfo.presentationTimeUs
                            var decoded = false
                            if (decInfo.size > 0 && pts >= fromUs && pts <= endUs) {
                                dec.getOutputImage(outIdx)?.use { img ->
                                    yuvImageToScaledArgb(img, rotation, dst, outW, outH)
                                    decoded = true
                                    decodedFrames++
                                }
                            }
                            dec.releaseOutputBuffer(outIdx, false)
                            if (eos) decOutputDone = true
                            if (decoded) return pts - fromUs
                            if (pts > endUs) {
                                decOutputDone = true
                                return null
                            }
                        }
                    }
                }
                return null
            }

            // Read first unique frame A
            val firstPts = nextDecodedFrame(argbA)
            if (firstPts != null) {
                hasA = true
                tA = 0L
            }

            // 2-frame sliding window
            while (hasA && !decOutputDone) {
                currentCoroutineContext().ensureActive()
                val nextPts = nextDecodedFrame(argbCandidate) ?: break
                if (options.fixChoppy) {
                    val mad = AiNative.nativeRifeMad(argbA, argbCandidate, outW, outH)
                    if (mad < DUP_MAD_THRESHOLD) {
                        continue // skip duplicate frame and interpolate across true unique span
                    }
                }
                System.arraycopy(argbCandidate, 0, argbB, 0, argbB.size)
                tB = max(tA + 1L, nextPts)
                hasB = true

                val isSceneCut = options.sceneCutProtection && AiNative.nativeRifeIsSceneCut(argbA, argbB, outW, outH)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    BackgroundAiManager.awaitExecutionSlot(BackgroundAiManager.openProjectId != null)
                    Process.setThreadPriority(if (BackgroundAiManager.turboMode.value) Process.THREAD_PRIORITY_BACKGROUND else Process.THREAD_PRIORITY_LOWEST)
                    val outUs = (outIndex.toLong() * 1_000_000L) / targetFps
                    if (outUs > tB) break
                    val normT = ((outUs - tA).toDouble() / (tB - tA).coerceAtLeast(1L)).toFloat().coerceIn(0f, 1f)
                    when {
                        normT <= 0.01f -> feedEncoderFrame(argbA, outUs)
                        normT >= 0.99f -> feedEncoderFrame(argbB, outUs)
                        isSceneCut -> feedEncoderFrame(if (normT < 0.5f) argbA else argbB, outUs)
                        else -> {
                            val code = AiNative.nativeRifeInterpolate(handle, argbA, argbB, outW, outH, normT, motionBlur, argbOut)
                            check(code != 1) { AppText.get(R.string.ai_cancelled) }
                            check(code == 0) { AppText.get(R.string.ai_model_failed) }
                            feedEncoderFrame(argbOut, outUs)
                        }
                    }
                    outIndex++
                    val frac = (outIndex.toFloat() / totalOutFrames).coerceIn(0f, 0.95f)
                    val elapsedSec = ((System.nanoTime() - boostStartNs) / 1_000_000_000.0).coerceAtLeast(0.001)
                    val speedFps = outIndex.toDouble() / elapsedSec
                    val speedLine = String.format(Locale.US, "%s • %.1f fps", engineLabel, speedFps)
                    progress(frac, "${AppText.get(R.string.fps_boost_processing, outIndex.toString(), totalOutFrames.toString())} ($speedLine)")
                }

                System.arraycopy(argbB, 0, argbA, 0, argbA.size)
                tA = tB
                hasB = false
            }

            if (hasA && !hasB) {
                val tailUs = (outIndex.toLong() * 1_000_000L) / targetFps
                feedEncoderFrame(argbA, tailUs)
            }
            drainEncoder(true)

            // Copy original audio track cleanly
            if (muxStarted && audioTrackIdx >= 0 && muxAudioTrack >= 0) {
                extractor.unselectTrack(videoTrackIdx)
                extractor.selectTrack(audioTrackIdx)
                if (fromUs > 0L) extractor.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val audioBuf = ByteBuffer.allocateDirect(1 shl 20)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (extractor.sampleTrackIndex != audioTrackIdx) break
                    val time = extractor.sampleTime
                    if (time >= endUs) break
                    if (time >= fromUs) {
                        val size = extractor.readSampleData(audioBuf, 0)
                        if (size < 0) break
                        val key = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        audioInfo.set(0, size, time - fromUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        mx.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
                    }
                    if (!extractor.advance()) break
                }
            }

            progress(0.99f, AppText.get(R.string.smooth_saving))
            runCatching { dec.stop() }
            runCatching { dec.release() }
            decoder = null
            runCatching { enc.stop() }
            runCatching { enc.release() }
            encoder = null
            if (muxStarted) {
                runCatching { mx.stop() }
            }
            runCatching { mx.release() }
            muxer = null

            return PassResult(
                codecName = codecName,
                outW = outW,
                outH = outH,
                targetFps = targetFps,
                spanUs = spanUs,
                decodedFrames = decodedFrames,
                queuedToEncoder = queuedToEncoder,
                encodedVideoFrames = encodedVideoFrames,
            )
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun openAvcEncoder(
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        preferSoftware: Boolean,
    ): Pair<MediaCodec, String> {
        fun buildEncFormat(limitBFrames: Boolean): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                if (limitBFrames && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

        val allAvc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
        }
        val softwareNames = allAvc.filter {
            it.isSoftwareOnly || it.name.startsWith("c2.android.", ignoreCase = true) || it.name.startsWith("OMX.google.", ignoreCase = true)
        }.map { it.name }
        val candidates = if (preferSoftware) {
            (SOFTWARE_AVC_ENCODERS + softwareNames).distinct()
        } else {
            val hwNames = allAvc.filter {
                !it.isSoftwareOnly && !it.name.startsWith("c2.android.", ignoreCase = true) && !it.name.startsWith("OMX.google.", ignoreCase = true)
            }.map { it.name }
            hwNames.distinct()
        }

        val bFrameAttempts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) listOf(true, false) else listOf(false)
        var lastError: Throwable? = null
        for (name in candidates) {
            val codec = try {
                MediaCodec.createByCodecName(name)
            } catch (t: Throwable) {
                lastError = t
                continue
            }
            for (limitBFrames in bFrameAttempts) {
                try {
                    codec.configure(buildEncFormat(limitBFrames), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()
                    return codec to codec.name
                } catch (e: Exception) {
                    if (e is MediaCodec.CodecException || e is IllegalArgumentException) {
                        lastError = e
                        runCatching { codec.reset() }
                    } else {
                        runCatching { codec.release() }
                        throw e
                    }
                }
            }
            runCatching { codec.release() }
        }

        if (!preferSoftware) {
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            for (limitBFrames in bFrameAttempts) {
                try {
                    codec.configure(buildEncFormat(limitBFrames), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()
                    return codec to codec.name
                } catch (e: Exception) {
                    if (e is MediaCodec.CodecException || e is IllegalArgumentException) {
                        lastError = e
                        runCatching { codec.reset() }
                    } else {
                        runCatching { codec.release() }
                        throw e
                    }
                }
            }
            runCatching { codec.release() }
        }

        throw IllegalStateException("No ${if (preferSoftware) "software" else "hardware"} AVC encoder accepted ${width}x$height", lastError)
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith(mimePrefix) == true) return i
        }
        return -1
    }

    private fun yuvImageToScaledArgb(image: Image, rotation: Int, dst: IntArray, dstW: Int, dstH: Int) {
        val srcW = image.width
        val srcH = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        val rotW = if (rotation == 90 || rotation == 270) srcH else srcW
        val rotH = if (rotation == 90 || rotation == 270) srcW else srcH

        for (dy in 0 until dstH) {
            val ry = (dy.toLong() * rotH / dstH).toInt().coerceIn(0, rotH - 1)
            val rowOff = dy * dstW
            for (dx in 0 until dstW) {
                val rx = (dx.toLong() * rotW / dstW).toInt().coerceIn(0, rotW - 1)
                val sx: Int
                val sy: Int
                when (rotation) {
                    90 -> { sx = ry; sy = srcH - 1 - rx }
                    180 -> { sx = srcW - 1 - rx; sy = srcH - 1 - ry }
                    270 -> { sx = srcW - 1 - ry; sy = rx }
                    else -> { sx = rx; sy = ry }
                }
                val yVal = (yBuf.get(sy * yRowStride + sx * yPixStride).toInt() and 0xFF) - 16
                val uvx = sx ushr 1
                val uvy = sy ushr 1
                val uVal = (uBuf.get(uvy * uRowStride + uvx * uPixStride).toInt() and 0xFF) - 128
                val vVal = (vBuf.get(uvy * vRowStride + uvx * vPixStride).toInt() and 0xFF) - 128

                val y1192 = 1192 * max(0, yVal)
                val r = ((y1192 + 1634 * vVal) shr 10).coerceIn(0, 255)
                val g = ((y1192 - 833 * vVal - 400 * uVal) shr 10).coerceIn(0, 255)
                val b = ((y1192 + 2066 * uVal) shr 10).coerceIn(0, 255)
                dst[rowOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun writeArgbToYuv420Image(argb: IntArray, width: Int, height: Int, image: Image) {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        for (y in 0 until height) {
            val rowOff = y * width
            val yBase = y * yRowStride
            for (x in 0 until width) {
                val p = argb[rowOff + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val luma = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                yBuf.put(yBase + x * yPixStride, luma.toByte())
                if ((y and 1) == 0 && (x and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val uvRow = y ushr 1
                    val uvCol = x ushr 1
                    uBuf.put(uvRow * uRowStride + uvCol * uPixStride, u.toByte())
                    vBuf.put(uvRow * vRowStride + uvCol * vPixStride, v.toByte())
                }
            }
        }
    }
}
