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
    val slug: String = "",
)

data class DaFontPage(
    val fonts: List<DaFont>,
    val hasMorePages: Boolean,
    val page: Int,
    val failed: Boolean = false,
)

object DaFonts {
    private const val BASE = "https://www.dafont.com"
    private const val PAGE_SIZE = 50
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    private const val ACCEPT_IMAGE = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
    private const val ACCEPT_LANGUAGE = "en-US,en;q=0.9"
    private const val REFERER = "$BASE/"
    private const val DOWNLOAD_BASE = "https://dl.dafont.com/dl/?f="
    private const val MAX_PREVIEW_BYTES = 2 * 1024 * 1024
    private const val MAX_PREVIEW_CACHE = 96

    private val Anchor = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val EntryStart = Regex("""<div\b[^>]*\bclass\s*=\s*["'][^"']*\blv1left\b[^"']*["']""", RegexOption.IGNORE_CASE)
    private val FooterStart = Regex("""<div\b[^>]*\b(?:class\s*=\s*["'][^"']*\b(?:noindex|footer|pagination)\b|id\s*=\s*["']footer["'])""", RegexOption.IGNORE_CASE)
    private val RightBlock = Regex("""<div\b[^>]*\bclass\s*=\s*["'][^"']*\blv1right\b[^"']*["'][^>]*>(.*?)</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val PreviewImage = Regex("""background-image\s*:\s*url\(\s*['"]?([^)'"]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val Strong = Regex("""<strong\b[^>]*>(.*?)</strong>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val Href = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val Src = Regex("""\b(?:src|data-src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val Tag = Regex("""<[^>]+>""")
    private val FontParam = Regex("""[?&](?:f|font|ttf)=([^&#"'<>\s]+)""", RegexOption.IGNORE_CASE)
    private val Rank = Regex("""^\s*\d+\.\s*""")
    private val Spaces = Regex("""\s+""")

    private val CategoryIds = mapOf(
        "Sans Serif" to 501,
        "Serif" to 502,
        "Handwritten" to 603,
        "Calligraphy" to 601,
        "Brush" to 604,
        "Script" to 602,
        "Graffiti" to 606,
        "Gothic" to 401,
        "Techno / Sci-Fi" to 303,
        "Retro" to 115,
        "Horror" to 110,
        "Cartoon" to 101,
        "Comic" to 102,
        "Modern" to 402,
        "Distorted / Eroded" to 107,
        "Pixel / Bitmap" to 503,
        "Decorative" to 118,
    )

    private val previewCache = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > MAX_PREVIEW_CACHE
    }

    fun categoryUrl(category: String, page: Int = 1): String {
        val safePage = page.coerceAtLeast(1)
        val catId = CategoryIds[category]
        return when {
            catId != null -> "$BASE/theme.php?cat=$catId&fpp=$PAGE_SIZE&page=$safePage"
            category == "New" -> "$BASE/new.php?fpp=$PAGE_SIZE&page=$safePage"
            else -> "$BASE/top.php?fpp=$PAGE_SIZE&page=$safePage"
        }
    }

    fun alphaUrl(letter: String, page: Int = 1): String {
        val safePage = page.coerceAtLeast(1)
        val clean = letter.trim().lowercase().ifEmpty { "a" }
        return "$BASE/alpha.php?lettre=${URLEncoder.encode(clean, "UTF-8")}&fpp=$PAGE_SIZE&page=$safePage"
    }

    fun searchUrl(query: String, page: Int = 1): String {
        val safePage = page.coerceAtLeast(1)
        return if (query.isBlank()) "$BASE/top.php?fpp=$PAGE_SIZE&page=$safePage"
        else "$BASE/search.php?q=" + URLEncoder.encode(query.trim(), "UTF-8") + "&fpp=$PAGE_SIZE&page=$safePage"
    }

    suspend fun fetchPage(
        query: String,
        category: String,
        page: Int = 1,
        letter: String? = null,
    ): DaFontPage = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val url = when {
            query.isNotBlank() -> searchUrl(query, safePage)
            !letter.isNullOrBlank() -> alphaUrl(letter, safePage)
            else -> categoryUrl(category, safePage)
        }
        runCatching {
            val html = get(url)
            val fonts = parse(html)
            DaFontPage(
                fonts = fonts,
                hasMorePages = detectNextPage(html, safePage, fonts.size),
                page = safePage,
                failed = false,
            )
        }.getOrElse {
            DaFontPage(emptyList(), hasMorePages = false, page = safePage, failed = true)
        }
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

    private fun detectNextPage(html: String, page: Int, count: Int): Boolean {
        if (count <= 0) return false
        val nextPage = page + 1
        val nextRegex = Regex("""(?:&amp;|&|\?)page=$nextPage(?:[^\d]|$)""", RegexOption.IGNORE_CASE)
        return nextRegex.containsMatchIn(html) || count >= PAGE_SIZE
    }

    private fun parse(html: String): List<DaFont> {
        val entries = LinkedHashMap<String, DaFont>()
        val starts = EntryStart.findAll(html).toList()
        starts.forEachIndexed { index, start ->
            val nextStart = starts.getOrNull(index + 1)?.range?.first
                ?: FooterStart.find(html, start.range.last)?.range?.first
                ?: html.length
            val block = html.substring(start.range.first, nextStart)
            val links = Anchor.findAll(block).mapNotNull { anchor ->
                val href = Href.find(anchor.groupValues[1])?.groupValues?.get(1)?.let(::unescape) ?: return@mapNotNull null
                Link(href, textName(anchor.groupValues[2]))
            }.toList()
            val page = links.firstOrNull { pageSlug(it.href) != null }
            val download = links.firstOrNull { downloadSlug(it.href) != null }
            val preview = extractPreview(block)
            val strong = Strong.find(block)?.groupValues?.get(1)?.let(::textName)
            val title = page?.text?.takeIf { it.isNotBlank() } ?: strong?.takeIf { it.isNotBlank() } ?: blockName(block)
            val license = parseLicense(block)
            val slug = download?.href?.let(::downloadSlug)
            val pageKey = page?.href?.let(::pageSlug)
            if (download != null && slug != null) {
                val name = title ?: pageKey?.let(::prettyName) ?: prettyName(slug)
                entries.putIfAbsent(slug, DaFont(name, preview, downloadUrl(download.href, slug), license, slug))
            } else if (pageKey != null) {
                entries.putIfAbsent(pageKey, DaFont(title ?: prettyName(pageKey), preview, DOWNLOAD_BASE + encode(pageKey), license, pageKey))
            }
        }
        // Fallback sweep: ensure zero dl.dafont.com/dl/?f=... entries are dropped even if container markup varies
        Anchor.findAll(html).forEach { anchor ->
            val href = Href.find(anchor.groupValues[1])?.groupValues?.get(1)?.let(::unescape) ?: return@forEach
            val slug = downloadSlug(href) ?: (if (starts.isEmpty()) pageSlug(href) else null) ?: return@forEach
            if (entries.containsKey(slug)) return@forEach
            val windowStart = (anchor.range.first - 1200).coerceAtLeast(0)
            val windowEnd = (anchor.range.last + 1 + 600).coerceAtMost(html.length)
            val window = html.substring(windowStart, windowEnd)
            val preview = extractPreview(window)
            val pageTitle = Anchor.findAll(window).firstNotNullOfOrNull { a ->
                val aHref = Href.find(a.groupValues[1])?.groupValues?.get(1)?.let(::unescape) ?: return@firstNotNullOfOrNull null
                if (pageSlug(aHref) != null) textName(a.groupValues[2]).takeIf { it.isNotBlank() } else null
            }
            val text = textName(anchor.groupValues[2])
            val name = pageTitle ?: text.takeIf { it.isNotBlank() } ?: prettyName(slug)
            val url = if (downloadSlug(href) != null) downloadUrl(href, slug) else DOWNLOAD_BASE + encode(slug)
            entries.putIfAbsent(slug, DaFont(name, preview, url, parseLicense(window), slug))
        }
        return entries.values.toList()
    }

    private fun extractPreview(block: String): String? =
        PreviewImage.find(block)?.groupValues?.get(1)?.let(::normalizeUrl)
            ?: Src.findAll(block).firstOrNull { match ->
                val src = match.groupValues[1]
                FontParam.containsMatchIn(src) ||
                    src.contains("preview", ignoreCase = true) ||
                    src.contains("img.dafont.com", ignoreCase = true) ||
                    src.contains("/img/", ignoreCase = true)
            }?.groupValues?.get(1)?.let(::normalizeUrl)

    private fun parseLicense(block: String): String {
        val rightText = RightBlock.find(block)?.groupValues?.get(1)?.let {
            unescape(it.replace(Tag, " ")).replace(Spaces, " ").trim()
        }.orEmpty()
        val raw = rightText.ifBlank {
            unescape(block.replace(Tag, " ")).replace(Spaces, " ").trim()
        }
        return when {
            raw.contains("public domain", ignoreCase = true) -> "Public Domain"
            raw.contains("100% free", ignoreCase = true) || raw.contains("ofl", ignoreCase = true) -> "100% Free"
            raw.contains("personal use", ignoreCase = true) -> "Free For Personal Use"
            raw.contains("demo", ignoreCase = true) -> "Demo"
            raw.contains("donationware", ignoreCase = true) -> "Donationware"
            raw.contains("shareware", ignoreCase = true) -> "Shareware"
            raw.contains("free", ignoreCase = true) -> "100% Free"
            else -> "Free For Personal Use"
        }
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
