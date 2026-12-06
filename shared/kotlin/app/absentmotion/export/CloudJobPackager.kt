package app.absentmotion.export

import android.content.Context
import app.absentmotion.effects.AddedEffectStore
import app.absentmotion.export.checkAddedEffectBundleSize
import app.absentmotion.library.ImportLimits
import app.absentmotion.library.MediaAccess
import app.absentmotion.library.modelFolder
import app.absentmotion.model.Scene
import app.absentmotion.model.fontNames
import app.absentmotion.model.storedMediaUris
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.HashMap
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class CloudJobPackage(
    val zipBytes: ByteArray,
    val mediaBytes: Long,
    val sceneXml: String,
)

suspend fun packageSceneForCloud(
    context: Context,
    scene: Scene,
    access: MediaAccess = MediaAccess.forApp(context),
    includeAddedEffects: Boolean = true,
    progress: (Float) -> Unit = {},
): CloudJobPackage = withContext(Dispatchers.IO) {
    val effects = if (includeAddedEffects) {
        val added = AddedEffectStore(context.filesDir)
        checkAddedEffectBundleSize(added.bundleBytes(scene))
        added.bundled(scene)
    } else emptyMap()

    val xml = scene.toXml()
    val uris = scene.node.storedMediaUris().toList()
    val fonts = scene.fontNames()

    val limit = ImportLimits().unpacked
    val effectBytes = effects.values.sumOf { it.size.toLong() }
    checkAddedEffectBundleSize(effectBytes)

    val entries = 2 + effects.size + fonts.mapNotNull { access.importedFont(it) }.size +
        uris.sumOf { uri -> if (access.allows(uri)) modelFolder(uri)?.listFiles { f -> f.isFile }?.size ?: 1 else 0 }
    if (entries > ImportLimits().entries) throw PackagingError("Too many files for cloud export")

    val shared = uris.withIndex().associate { (i, uri) ->
        val folder = if (access.allows(uri)) modelFolder(uri) else null
        uri to when {
            folder != null -> "media/${i + 1}_model/${File(java.net.URI(uri)).canonicalFile.name}"
            access.allows(uri) -> "media/${i + 1}_${safeName(scene.mediaName(uri))}"
            uri.startsWith("file:", ignoreCase = true) -> scene.mediaName(uri)
            else -> uri
        }
    }

    val portableXml = if (shared.all { (old, new) -> old == new }) xml
    else Scene(scene.node.mapMediaUris { shared[it] ?: if (it.startsWith("file:", ignoreCase = true)) scene.mediaName(it) else it }).toXml()

    val mediaStream = ByteArrayOutputStream()
    var mediaTotal = 0L

    ZipOutputStream(mediaStream).use { zip ->
        zip.setLevel(Deflater.NO_COMPRESSION)

        zip.putNextEntry(ZipEntry("project.xml"))
        zip.write(portableXml.toByteArray(StandardCharsets.UTF_8))
        zip.closeEntry()

        uris.forEachIndexed { i, uri ->
            progress((i + 1f) / uris.size * 0.8f)
            val file = scene.mediaName(uri)
            val folder = if (access.allows(uri)) modelFolder(uri) else null

            if (folder != null) {
                val main = File(java.net.URI(uri)).canonicalFile
                val parts = folder.listFiles { f -> f.isFile }.orEmpty().sortedBy { it.name }
                val total = parts.sumOf { it.length() }.coerceAtLeast(1)
                var copied = 0L
                for (part in parts) {
                    zip.putNextEntry(ZipEntry("media/${i + 1}_model/${part.name}"))
                    copied = part.inputStream().use { it.copyTo(zip, copied) { done -> progress((i + done.toFloat() / total) / uris.size * 0.8f) } }
                    zip.closeEntry()
                }
            } else {
                val entry = "media/${i + 1}_${safeName(file)}"
                val input = if (access.allows(uri)) openUri(context, uri) else null
                if (input != null) {
                    zip.putNextEntry(ZipEntry(entry))
                    val total = scene.media(uri)?.size?.takeIf { it > 0 }
                    input.use { it.copyTo(zip, 0) { done -> progress((i + (if (total == null) 0f else done.toFloat() / total)) / uris.size * 0.8f) } }
                    zip.closeEntry()
                }
            }
        }

        val packedFonts = HashMap<File, String>()
        for (font in fonts) {
            val file = access.importedFont(font) ?: continue
            val entry = packedFonts.getOrPut(file) {
                "fonts/imported/${packedFonts.size + 1}_${safeName(file.name)}".also { entry ->
                    zip.putNextEntry(ZipEntry(entry))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }

        for ((entry, bytes) in effects) {
            zip.putNextEntry(ZipEntry(entry))
            zip.write(bytes)
            zip.closeEntry()
        }

        val manifest = buildManifest(scene, portableXml, shared, packedFonts, effects)
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(manifest.toString(1).toByteArray(StandardCharsets.UTF_8))
        zip.closeEntry()
    }

    mediaTotal = mediaStream.size().toLong()
    progress(1f)

    CloudJobPackage(
        zipBytes = mediaStream.toByteArray(),
        mediaBytes = mediaTotal,
        sceneXml = portableXml,
    )
}

private fun buildManifest(
    scene: Scene,
    xml: String,
    shared: Map<String, String>,
    packedFonts: Map<File, String>,
    effects: Map<String, ByteArray>,
): org.json.JSONObject = org.json.JSONObject().apply {
    put("format", "absentmotion-cloud-job").put("version", 1)
    put("title", scene.title)
    put("project", "project.xml")
    put("width", scene.width).put("height", scene.height).put("fps", scene.fps).put("lengthMs", scene.totalTime)

    val media = org.json.JSONArray()
    shared.forEach { (uri, entry) ->
        val record = org.json.JSONObject().put("uri", entry).put("file", scene.mediaName(uri))
        if (entry.startsWith("media/")) record.put("entry", entry)
        media.put(record)
    }
    put("media", media)

    val fonts = org.json.JSONArray()
    packedFonts.forEach { (file, entry) ->
        fonts.put(org.json.JSONObject().put("font", file.nameWithoutExtension).put("entry", entry))
    }
    put("fonts", fonts)

    val effectEntries = org.json.JSONArray()
    effects.keys.forEach { entry ->
        effectEntries.put(entry)
    }
    put("effects", effectEntries)
}

private fun safeName(name: String): String = name
    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
    .take(120)

private suspend fun openUri(context: Context, uri: String): InputStream? = withContext(Dispatchers.IO) {
    runCatching { context.contentResolver.openInputStream(android.net.Uri.parse(uri)) }.getOrNull()
}

private fun InputStream.copyTo(
    out: java.io.OutputStream,
    start: Long,
    copied: (Long) -> Unit,
): Long {
    val buffer = ByteArray(1 shl 20)
    var done = start
    while (true) {
        val count = read(buffer)
        if (count < 0) return done
        out.write(buffer, 0, count)
        done += count
        copied(done)
    }
}

private fun InputStream.copyTo(out: java.io.OutputStream) {
    val buffer = ByteArray(1 shl 20)
    while (true) {
        val count = read(buffer)
        if (count < 0) return
        out.write(buffer, 0, count)
    }
}

internal class PackagingError(message: String, cause: Throwable? = null) : Exception(message, cause)