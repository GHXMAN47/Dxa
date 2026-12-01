package app.absentmotion.fonts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

data class DaFont(
    val name: String,
    val previewUrl: String?,
    val downloadUrl: String,
    val license: String = "Free For Personal Use",
)

object DaFonts {
    private const val BASE = "https://www.dafont.com"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    private const val ACCEPT_IMAGE = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
    private const val ACCEPT_LANGUAGE = "en-US,en;q=0.9"
    private const val REFERER = "$BASE/"
    private const val DOWNLOAD_BASE = "https://dl.dafont.com/dl/?f="
    private const val MAX_PREVIEW_BYTES = 2 * 1024 * 1024
    private const val MAX_PREVIEW_CACHE = 96

    private val Anchor = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val EntryStart = Regex("""<div\s+class\s*=\s*["'][^"']*\blv1left\b[^"']*["']""", RegexOption.IGNORE_CASE)
    private val RightBlock = Regex("""<div\s+class\s*=\s*["'][^"']*\blv1right\b[^"']*["'][^>]*>(.*?)</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val PreviewImage = Regex("""background-image\s*:\s*url\(\s*['"]?([^)'"]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val Strong = Regex("""<strong\b[^>]*>(.*?)</strong>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val Href = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val Src = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val Tag = Regex("""<[^>]+>""")
    private val FontParam = Regex("""[?&](?:f|font|ttf)=([^&#"'<>\s]+)""", RegexOption.IGNORE_CASE)
    private val Rank = Regex("""^\s*\d+\.\s*""")
    private val Spaces = Regex("""\s+""")

    private val previewCache = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > MAX_PREVIEW_CACHE
    }

    fun categoryUrl(category: String): String = when (category) {
        "Top" -> "$BASE/top.php"
        "New" -> "$BASE/new.php"
        "Handwritten" -> "$BASE/theme.php?cat=603"
        "Calligraphy" -> "$BASE/theme.php?cat=601"
        "Brush" -> "$BASE/theme.php?cat=604"
        "Gothic" -> "$BASE/mtheme.php?id=4"
        "Sci-Fi" -> "$BASE/mtheme.php?id=3"
        "Retro" -> "$BASE/mtheme.php?id=1"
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

    suspend fun fetchPreviewBytes(url: String?): ByteArray? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        synchronized(previewCache) {
            previewCache[url]?.let { return@withContext it }
        }
        val loaded = runCatching {
            val target = URL(url)
            require(target.protocol == "https")
            val connection = (target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 10_000
                useCaches = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", ACCEPT_IMAGE)
                setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
                setRequestProperty("Referer", REFERER)
            }
            try {
                check(connection.responseCode in 200..299)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                connection.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_PREVIEW_BYTES) error("Preview too large")
                        out.write(buf, 0, n)
                    }
                }
                out.toByteArray().takeIf { it.isNotEmpty() }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
        if (loaded != null) {
            synchronized(previewCache) { previewCache[url] = loaded }
        }
        loaded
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
                ?: Src.findAll(block).firstOrNull { match ->
                    val src = match.groupValues[1]
                    FontParam.containsMatchIn(src) || src.contains("preview", ignoreCase = true)
                }?.groupValues?.get(1)?.let(::normalizeUrl)
            val strong = Strong.find(block)?.groupValues?.get(1)?.let(::textName)
            val title = page?.text?.takeIf { it.isNotBlank() } ?: strong?.takeIf { it.isNotBlank() } ?: blockName(block)
            val license = parseLicense(block)
            val slug = download?.href?.let(::downloadSlug)
            val pageKey = page?.href?.let(::pageSlug)
            if (download != null && slug != null) {
                val name = title ?: pageKey?.let(::prettyName) ?: prettyName(slug)
                entries.putIfAbsent(slug, DaFont(name, preview, downloadUrl(download.href, slug), license))
            } else if (pageKey != null) {
                entries.putIfAbsent(pageKey, DaFont(title ?: prettyName(pageKey), preview, DOWNLOAD_BASE + encode(pageKey), license))
            }
        }
        return entries.values.toList()
    }

    private fun parseLicense(block: String): String {
        val raw = RightBlock.find(block)?.groupValues?.get(1)?.let {
            unescape(it.replace(Tag, " ")).replace(Spaces, " ").trim()
        }.orEmpty()
        return when {
            raw.contains("100% free", ignoreCase = true) || raw.contains("public domain", ignoreCase = true) || raw.contains("ofl", ignoreCase = true) -> "100% Free"
            raw.contains("personal use", ignoreCase = true) -> "Free For Personal Use"
            raw.contains("demo", ignoreCase = true) -> "Demo"
            raw.contains("donationware", ignoreCase = true) -> "Donationware"
            raw.contains("shareware", ignoreCase = true) -> "Shareware"
            raw.contains("free", ignoreCase = true) -> "100% Free"
            else -> "Free For Personal Use"
        }
    }

    private fun parseLoose(html: String): List<DaFont> {
        val entries = LinkedHashMap<String, DaFont>()
        Anchor.findAll(html).forEach { anchor ->
            val href = Href.find(anchor.groupValues[1])?.groupValues?.get(1)?.let(::unescape) ?: return@forEach
            val slug = downloadSlug(href) ?: pageSlug(href) ?: return@forEach
            val text = textName(anchor.groupValues[2])
            val name = text.takeIf { it.isNotBlank() } ?: prettyName(slug)
            val url = if (downloadSlug(href) != null) downloadUrl(href, slug) else DOWNLOAD_BASE + encode(slug)
            entries.putIfAbsent(slug, DaFont(name, null, url, "Free For Personal Use"))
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
