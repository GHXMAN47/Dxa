package app.absentmotion.fonts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

data class DaFont(val name: String, val previewUrl: String?, val downloadUrl: String)

object DaFonts {
    private const val BASE = "https://www.dafont.com"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    private const val ACCEPT_LANGUAGE = "en-US,en;q=0.9"
    private const val REFERER = "$BASE/"
    private const val DOWNLOAD_BASE = "https://dl.dafont.com/dl/?f="

    private val Anchor = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val EntryStart = Regex("""<div\s+class\s*=\s*["'][^"']*\blv1left\b[^"']*["']""", RegexOption.IGNORE_CASE)
    private val PreviewImage = Regex("""background-image\s*:\s*url\(\s*['"]?([^)'"]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val Strong = Regex("""<strong\b[^>]*>(.*?)</strong>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val Href = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val Src = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val Tag = Regex("""<[^>]+>""")
    private val FontParam = Regex("""[?&](?:f|font|ttf)=([^&#"'<>\s]+)""", RegexOption.IGNORE_CASE)
    private val Rank = Regex("""^\s*\d+\.\s*""")
    private val Spaces = Regex("""\s+""")

    fun categoryUrl(category: String): String = when (category) {
        "Top" -> "$BASE/top.php"
        "New" -> "$BASE/new.php"
        "Handwritten" -> "$BASE/mtheme.php?id=6"
        "Calligraphy" -> "$BASE/mtheme.php?id=6"
        "Brush" -> "$BASE/mtheme.php?id=6"
        "Sci-Fi" -> "$BASE/mtheme.php?id=3"
        "Retro" -> "$BASE/mtheme.php?id=1"
        "Gothic" -> "$BASE/mtheme.php?id=4"
        "Techno" -> "$BASE/mtheme.php?id=3"
        else -> "$BASE/top.php"
    }

    fun searchUrl(query: String): String =
        if (query.isBlank()) "$BASE/top.php" else "$BASE/search.php?q=" + URLEncoder.encode(query.trim(), "UTF-8")

    suspend fun fetch(query: String, category: String): List<DaFont> = withContext(Dispatchers.IO) {
        runCatching {
            parse(get(if (query.isBlank()) categoryUrl(category) else searchUrl(query)))
        }.getOrDefault(emptyList())
    }

    private fun get(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", ACCEPT)
            setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
            setRequestProperty("Referer", REFERER)
            setRequestProperty("Accept-Encoding", "identity")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) error("DaFont answered $code")
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private data class Link(val href: String, val text: String)

    private fun parse(html: String): List<DaFont> {
        val entries = LinkedHashMap<String, DaFont>()
        val starts = EntryStart.findAll(html).toList()
        if (starts.isEmpty()) return parseLoose(html)
        starts.forEachIndexed { index, start ->
            val block = html.substring(start.range.first, starts.getOrNull(index + 1)?.range?.first ?: html.length)
            val links = Anchor.findAll(block).mapNotNull { anchor ->
                val href = Href.find(anchor.groupValues[1])?.groupValues?.get(1)?.let(::unescape) ?: return@mapNotNull null
                Link(href, textName(anchor.groupValues[2]))
            }
            val page = links.firstOrNull { pageSlug(it.href) != null }
            val download = links.firstOrNull { downloadSlug(it.href) != null }
            val preview = PreviewImage.find(block)?.groupValues?.get(1)?.let(::normalizeUrl)
                ?: Src.findAll(block).firstOrNull { FontParam.containsMatchIn(it.groupValues[1]) }?.groupValues?.get(1)?.let(::normalizeUrl)
            val strong = Strong.find(block)?.groupValues?.get(1)?.let(::textName)
            val title = page?.text?.takeIf { it.isNotBlank() } ?: strong?.takeIf { it.isNotBlank() } ?: blockName(block)
            val slug = download?.href?.let(::downloadSlug)
            val pageKey = page?.href?.let(::pageSlug)
            if (download != null && slug != null) {
                val name = title ?: pageKey?.let(::prettyName) ?: prettyName(slug)
                entries.putIfAbsent(slug, DaFont(name, preview, downloadUrl(download.href, slug)))
            } else if (pageKey != null) {
                entries.putIfAbsent(pageKey, DaFont(title ?: prettyName(pageKey), preview, DOWNLOAD_BASE + encode(pageKey)))
            }
        }
        return entries.values.toList()
    }

    private fun parseLoose(html: String): List<DaFont> {
        val entries = LinkedHashMap<String, DaFont>()
        Anchor.findAll(html).forEach { anchor ->
            val href = Href.find(anchor.groupValues[1])?.groupValues?.get(1)?.let(::unescape) ?: return@forEach
            val slug = downloadSlug(href) ?: pageSlug(href) ?: return@forEach
            val text = textName(anchor.groupValues[2])
            val name = text.takeIf { it.isNotBlank() } ?: prettyName(slug)
            val url = if (downloadSlug(href) != null) downloadUrl(href, slug) else DOWNLOAD_BASE + encode(slug)
            entries.putIfAbsent(slug, DaFont(name, null, url))
        }
        return entries.values.toList()
    }

    private fun pageSlug(href: String): String? {
        val path = href.substringBefore('?').substringBefore('#').trimEnd('/')
        val point = path.indexOf(".font", ignoreCase = true)
        if (point < 0) return null
        return decode(path.substring(0, point).substringAfterLast('/')).takeIf { it.isNotBlank() }
    }

    private fun downloadSlug(href: String): String? {
        val lower = href.lowercase()
        if (!lower.contains("dl.dafont.com") && !lower.contains("/dl/") && !lower.contains("download.php")) return null
        val raw = FontParam.find(href)?.groupValues?.get(1) ?: return null
        return decode(raw).takeIf { it.isNotBlank() }
    }

    private fun normalizeUrl(raw: String): String {
        val clean = unescape(raw).trim()
        return when {
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("http://") -> "https://" + clean.removePrefix("http://")
            clean.startsWith("https://") -> clean
            clean.startsWith("/") -> BASE + clean
            else -> "$BASE/$clean"
        }
    }

    private fun downloadUrl(raw: String, slug: String): String {
        val clean = unescape(raw).trim()
        val absolute = when {
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("http://") -> "https://" + clean.removePrefix("http://")
            clean.startsWith("https://") -> clean
            clean.startsWith("/") -> BASE + clean
            else -> DOWNLOAD_BASE + encode(slug)
        }
        return if (absolute.contains("dl.dafont.com/dl/?f=", ignoreCase = true)) absolute else DOWNLOAD_BASE + encode(slug)
    }

    private fun encode(slug: String): String = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")

    private fun blockName(block: String): String? {
        val head = block.substringAfter('>', block)
        val cut = listOf("<span title", "<div class=\"lv1right", " by ", "&nbsp;<a").map { head.indexOf(it, ignoreCase = true) }
            .filter { it >= 0 }.minOrNull() ?: head.length
        return textName(head.substring(0, cut)).replace(Rank, "").trim().takeIf { it.isNotBlank() }
    }

    private fun textName(raw: String): String = unescape(raw.replace(Tag, " ")).replace(Spaces, " ").trim()
        .takeUnless { it.equals("download", ignoreCase = true) }.orEmpty()

    private fun prettyName(slug: String): String = decode(slug).replace('-', ' ').replace('_', ' ').replace(Spaces, " ").trim().ifBlank { slug }

    private fun decode(raw: String): String = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    private fun unescape(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
}
