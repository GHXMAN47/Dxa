package app.absentmotion.export

import app.absentmotion.engine.EngineThread
import app.absentmotion.i18n.txt
import app.absentmotion.media.MediaEngine
import app.absentmotion.media.MediaSink
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import app.absentmotion.pc.platform.DesktopPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.runCatching
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure CLI export function that can run headless without Compose/AWT/Skiko window init.
 * Output protocol (stdout):
 *   DXA_PROGRESS <fraction 0.0-1.0>
 *   DXA_ENCODER <encoder name>
 *   DXA_DONE <output file path>
 * Error protocol (stderr):
 *   DXA_ERROR <message>
 */
fun cliExport(
    sceneXml: String,
    sceneBase: File,
    outputPath: File,
    settings: ExportSettings,
    assetDir: File,
    repoDir: File?,
    onProgress: (Float) -> Unit = {},
    onEncoder: (String) -> Unit = {},
    onError: (String) -> Unit = {},
    onDone: (File) -> Unit = {},
): Boolean = runBlocking(Dispatchers.IO) {
    try {
        // Use EngineThread which handles the native engine creation via GpuGuard
        val engine = EngineThread(background = 0xFF000000, context = null, preferOpenGl = { false })
        try {
            val desktopEngine = DesktopEngine(assetDir, repoDir)
            try {
                val scene = Scene.parse(sceneXml)
                desktopEngine.setScene(scene, sceneBase)
                
                val (width, height) = exportSize(scene, settings.shortSide, even = true)
                val frames = frameCount(scene, settings.fps)
                val totalUs = (scene.totalTime + 1L) * 1000L
                
                // Audio mix function
                val audioMix: AudioMix? = { startUs, endUs ->
                    val audioEngine = app.absentmotion.audio.AudioEngine.instance
                    val mix = audioEngine.mix(scene, startUs, endUs)
                    if (mix.isEmpty()) ShortArray(0) else mix
                }
                
                val outFd = FileOutputStream(outputPath).fd
                exportVideo(
                    engine = engine,
                    scene = scene,
                    xml = sceneXml,
                    s = settings,
                    out = outFd,
                    audio = audioMix,
                    progress = { fraction ->
                        onProgress(fraction)
                        println("DXA_PROGRESS $fraction")
                    },
                )
                
                onDone(outputPath)
                println("DXA_DONE ${outputPath.absolutePath}")
                return@runBlocking true
            } finally {
                desktopEngine.close()
            }
        } finally {
            engine.close()
        }
    } catch (e: ExportError) {
        val msg = e.message ?: e.cause?.message ?: "Unknown export error"
        onError(msg)
        System.err.println("DXA_ERROR $msg")
        return@runBlocking false
    } catch (e: Throwable) {
        val msg = e.message ?: e.toString()
        onError(msg)
        System.err.println("DXA_ERROR $msg")
        return@runBlocking false
    }
}

/**
 * GPU info probe for --gpu-info flag.
 * Output (stdout):
 *   DXA_GPU <available:0/1> <vendor> <renderer> <version>
 */
fun cliGpuInfo(): Boolean = runBlocking(Dispatchers.IO) {
    try {
        // Force headless mode
        System.setProperty("java.awt.headless", "true")
        
        val state = app.absentmotion.pc.engine.DesktopNative.gpuState()
        if (state == 1) {
            // Try to get more detailed GPU info via ncnn if available
            val gpuInfo = runCatching { app.absentmotion.ai.AiNative.nativeGpu() }.getOrNull()
            if (gpuInfo != null) {
                val parts = gpuInfo.split('\t')
                if (parts.size >= 6) {
                    println("DXA_GPU 1 ${parts[5]} vulkan ${parts[0]} type ${parts[1]} fp16 ${parts[2]}")
                    return@runBlocking true
                }
            }
            println("DXA_GPU 1 unknown vulkan unknown type 0 fp16 0")
        } else {
            println("DXA_GPU 0 software 0 0 0")
        }
        return@runBlocking true
    } catch (e: Throwable) {
        val msg = e.message ?: e.toString()
        System.err.println("DXA_ERROR $msg")
        return@runBlocking false
    }
}

private fun exportVideo(
    engine: EngineThread,
    scene: Scene,
    xml: String,
    s: ExportSettings,
    out: FileDescriptor,
    audio: AudioMix?,
    progress: (Float) -> Unit,
) {
    val (width, height) = exportSize(scene, s.shortSide, even = true)
    val frames = frameCount(scene, s.fps)
    if (DeskEncoders.available.isEmpty()) throw ExportError(txt(app.absentmotion.R.string.desk_export_no_ffmpeg))
    EncoderTrouble.last = null
    val names = DeskEncoders.video(s.codec).filter { it !in EncoderTrouble.bad && !(ExportDebug.refuseHardware && DeskEncoders.hardware(it)) }.toMutableList()
    val result = exportTemp(s.container.ext)
    val log = exportTemp("log")
    val pcm = audio?.let { exportTemp("pcm") }
    var ffmpeg: MediaSink? = null
    try {
        if (audio != null && pcm != null) writePcm(audio, (scene.totalTime + 1) * 1000L, s.audio.effectiveRate, pcm) { progress(0f) }
        var trouble: Throwable? = null
        while (true) {
            val encoder = withContext(Dispatchers.IO) { names.firstOrNull { DeskEncoders.works(it, s, width, height) } }
                ?: throw trouble ?: ExportError(txt(app.absentmotion.R.string.desk_export_no_encoder, s.codec.label, "${width}x$height"))
            names.subList(0, names.indexOf(encoder) + 1).clear()
            if (!DeskEncoders.hardware(encoder) && DeskEncoders.video(s.codec).any(DeskEncoders::hardware)) {
                progress(0f)
            }
            EncoderTrouble.last = encoder
            onEncoder(encoder)
            println("DXA_ENCODER $encoder")
            val running = app.absentmotion.media.MediaEngine.current.videoExport(encoder, s, width, height, pcm, result, log).also { ffmpeg = it }
            val buffers = frameBufferCount(width, height)
            val queue = java.util.concurrent.ArrayBlockingQueue<ByteArray>(buffers)
            val free = java.util.concurrent.ArrayBlockingQueue<ByteArray>(buffers)
            val end = ByteArray(0)
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
            val written = java.util.concurrent.atomic.AtomicInteger()
            fun <T : Any> waitFor(step: () -> T?): T? {
                while (failure.get() == null) step()?.let { return it }
                return null
            }
            val writer = Thread(name = "am-export-write") {
                try {
                    val stdin = running.output
                    while (true) {
                        val pixels = queue.take()
                        if (pixels === end) break
                        stdin.write(pixels)
                        free.offer(pixels)
                        written.incrementAndGet()
                    }
                    stdin.flush()
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                    queue.clear()
                }
            }
            val ok = try {
                try {
                    repeat(buffers) { free.add(ByteArray(width * height * 4)) }
                    engine.exportSession(xml, s.smoothing, s.fps) { session ->
                        suspend fun buffer() = runInterruptible(Dispatchers.IO) { waitFor { free.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS) } }
                        suspend fun send(pixels: ByteArray) { runInterruptible(Dispatchers.IO) { waitFor { pixels.takeIf { queue.offer(it, 50, java.util.concurrent.TimeUnit.MILLISECONDS) } } } }
                        try {
                            val count = frames
                            for (i in 0 until count) {
                                currentCoroutineContext().ensureActive()
                                failure.get()?.let { throw ExportError(txt(app.absentmotion.R.string.library_text_value, running.problem()), it) }
                                val pixels = buffer() ?: continue
                                when (session.frameInto(frameTimeMs(scene, s.fps, i), width, height, pixels)) {
                                    1 -> send(pixels)
                                    0 -> free.offer(pixels)
                                    else -> throw ExportError(txt(app.absentmotion.R.string.export_error_draw_frame, i.toString()))
                                }
                                progress((i + 1f) / count * 0.98f)
                                if (i % 30 == 0) ensureRoomFor(result)
                            }
                            buffer()?.let { pixels ->
                                if (session.lastFrameInto(pixels) != 1) throw ExportError(txt(app.absentmotion.R.string.export_error_draw_frame, (frames - 1).toString()))
                                send(pixels)
                            }
                        } finally {
                            session.lastFrameInto(null)
                        }
                    }
                    runInterruptible(Dispatchers.IO) { while (failure.get() == null && !queue.offer(end, 50, java.util.concurrent.TimeUnit.MILLISECONDS)) Unit }
                    runInterruptible(Dispatchers.IO) { writer.join() }
                } finally {
                    if (writer.isAlive) { running.close(); queue.clear(); queue.offer(end); writer.join() }
                }
                beating(progress, 0.98f) { runInterruptible(Dispatchers.IO) { running.finish() } }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException || failure.get() == null) throw t
                false
            }
            val problem = failure.get()?.let { ExportError(txt(app.absentmotion.R.string.library_text_value, running.problem()), it) }
                ?: if (!ok) ExportError(txt(app.absentmotion.R.string.desk_export_failed, running.problem())) else null
            if (problem != null && result.length() == 0L && names.isNotEmpty()) {
                app.absentmotion.media.MediaEngine.logWarn("AMExport", "$encoder failed at start, trying the next encoder", problem)
                running.close()
                EncoderTrouble.blameLast()
                trouble = problem
                continue
            }
            if (problem != null) throw problem
            app.absentmotion.media.MediaEngine.logInfo("AMExport", "${written.get()} frames written by $encoder")
            break
        }
        beating(progress, 0.99f) { withContext(Dispatchers.IO) { copyInto(result, out) } }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            ffmpeg?.close()
            result.delete(); log.delete(); pcm?.delete()
            (audio as? java.io.Closeable)?.close()
        }
    }
    progress(1f)
}