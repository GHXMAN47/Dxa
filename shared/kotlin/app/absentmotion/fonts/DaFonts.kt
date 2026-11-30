package app.absentmotion.fonts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL

data class DaFont(val name: String, val previewUrl: String?, val downloadUrl: String)

object DaFonts {
    private const val BASE = "https://www.dafont.com"

    fun categoryUrl(category: String): String = when (category) {
        "Top" -> "$BASE/top.php"
        "Sans Serif" -> "$BASE/theme.php?cat=101"
        "Script" -> "$BASE/theme.php?cat=401"
        "Techno" -> "$BASE/theme.php?cat=301"
        "Gothic" -> "$BASE/theme.php?cat=201"
        "Display" -> "$BASE/theme.php?cat=501"
        else -> "$BASE/top.php"
    }

    fun searchUrl(query: String): String =
        if (query.isBlank()) "$BASE/top.php" else "$BASE/search.php?q=" + java.net.URLEncoder.encode(query, "UTF-8")

    suspend fun fetch(query: String, category: String): List<DaFont> = withContext(Dispatchers.IO) {
        runCatching {
            val html = URL(if (query.isBlank()) categoryUrl(category) else searchUrl(query)).readText()
            parse(html)
        }.getOrDefault(emptyList())
    }

    private fun parse(html: String): List<DaFont> {
        val result = mutableListOf<DaFont>()
        val linkRegex = Regex("""href="(https?://www\.dafont\.com/[^"]+\.font)"""")
        val imgRegex = Regex("""<img[^>]+src="([^"]+)"[^>]*>""")
        linkRegex.findAll(html).forEach { match ->
            val pageUrl = match.value.substringAfter("href=\"").substringBefore("\"")
            val slug = pageUrl.substringAfterLast('/').substringBefore(".font")
            val name = slug.replace('-', ' ').replace('_', ' ').trim().ifBlank { slug }
            val preview = imgRegex.find(match.value)?.groupValues?.get(1)
            result += DaFont(name, preview, "https://dl.dafont.com/dl/?f=$slug")
        }
        return result.distinctBy { it.downloadUrl }
    }
}
