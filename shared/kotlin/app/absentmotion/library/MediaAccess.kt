package app.absentmotion.library

import app.absentmotion.platform.Context
import java.io.File
import java.net.URI

fun openableUri(uri: String): String {
    if (uri.substringBefore(':', "").lowercase() !in OPENABLE_SCHEMES) throw SecurityException("Not a local media address")
    return uri
}

private val OPENABLE_SCHEMES = setOf("content", "file")

internal fun modelFolder(uri: String): File? {
    if (!uri.startsWith("file:", ignoreCase = true)) return null
    return runCatching { File(URI(uri)).canonicalFile.parentFile }.getOrNull()?.takeIf { it.name.startsWith("model-") && it.isDirectory }
}

internal fun resolveInternalMediaFile(context: Context, uri: String): File? {
    if (uri.isEmpty()) return null
    val lower = uri.lowercase()
    if (lower.startsWith("content://")) {
        val authority = "${context.packageName}.files".lowercase()
        val prefixA = "content://$authority/files/"
        val prefixB = "content://app.absentmotion.files/files/"
        val rawRel = when {
            lower.startsWith(prefixA) -> uri.substring(prefixA.length)
            lower.startsWith(prefixB) -> uri.substring(prefixB.length)
            else -> return null
        }.substringBefore('?').substringBefore('#')
        val rel = runCatching { java.net.URLDecoder.decode(rawRel, "UTF-8") }.getOrDefault(rawRel)
        if (rel.isEmpty() || rel.contains("..")) return null
        context.getExternalFilesDir(null)?.let { dir ->
            File(dir, rel).takeIf { it.isFile }?.let { return it }
        }
        return File(context.filesDir, rel).takeIf { it.isFile }
    }
    if (lower.startsWith("file:")) {
        return runCatching { File(URI(uri)) }.getOrNull()?.takeIf { it.isFile }
    }
    if (!uri.contains("://")) {
        context.getExternalFilesDir(null)?.let { dir ->
            File(dir, uri).takeIf { it.isFile }?.let { return it }
        }
        return File(context.filesDir, uri).takeIf { it.isFile }
    }
    return null
}

class MediaAccess private constructor(private val filesDir: File?, private val own: List<File> = emptyList()) {
    fun allows(uri: String): Boolean {
        if (filesDir == null) return true
        return when (uri.substringBefore(':', "").lowercase()) {
            "content" -> uri.startsWith("content://", ignoreCase = true) && uri.substring("content://".length).substringBefore('/').isNotEmpty()
            "file" -> inMediaFolder(filesDir, uri) || own.any { inside(it, uri) } || app.absentmotion.platform.PlatformFeatures.userFiles && !inside(filesDir, uri)
            else -> false
        }
    }

    fun defused(uri: String): String = if (filesDir == null || uri.isEmpty() || uri.startsWith(BLOCKED) || allows(uri)) uri else BLOCKED + uri

    fun imported(uri: String): String = if (filesDir != null && (uri.startsWith("content:", ignoreCase = true) || uri.startsWith("file:", ignoreCase = true))) BLOCKED + uri else defused(uri)

    fun importedFont(font: String): File? {
        if (filesDir == null || !font.startsWith("imported?")) return null
        val name = File(font.substringAfter("name=", "").substringBefore('&')).name.takeIf(::safeSegment) ?: return null
        return File(filesDir, "fonts/imported/$name").takeIf { it.isFile }
    }

    companion object {
        private const val BLOCKED = "blocked-"

        val Unlimited = MediaAccess(null)

        fun forPhone(filesDir: File, vararg own: File?) = MediaAccess(filesDir, own.filterNotNull())

        fun forApp(context: Context): MediaAccess = forPhone(context.filesDir)

        private fun inside(dir: File, uri: String): Boolean = try {
            val base = dir.canonicalFile.toPath()
            val path = File(URI(uri)).canonicalFile.toPath()
            path.startsWith(base) && path != base
        } catch (e: Exception) {
            false
        }

        private fun inMediaFolder(filesDir: File, uri: String): Boolean = try {
            val base = filesDir.canonicalFile.toPath()
            val path = File(URI(uri)).canonicalFile.toPath()
            val inside = if (path.startsWith(base) && path != base) base.relativize(path) else null
            when (inside?.getName(0)?.toString()) {
                "media" -> inside.nameCount > 1
                "templates" -> inside.nameCount > 3 && inside.getName(2).toString() == "media"
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }
}
