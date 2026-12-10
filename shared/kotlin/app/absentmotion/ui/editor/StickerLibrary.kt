package app.absentmotion.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.addImage
import app.absentmotion.editor.keepCopy
import app.absentmotion.media.imageDeclaration
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

enum class StickerCategory(val title: String) {
    Scrapbook("Aesthetic & Scrapbook"),
    Floral("Floral & Botanical"),
    Kawaii("Cute & Kawaii"),
    Doodle("Doodle & Editorial"),
}

data class StickerItem(
    val id: String,
    val name: String,
    val category: StickerCategory,
    val assetPath: String,
    val tags: List<String>,
)

data class OnlineSticker(
    val id: String,
    val title: String,
    val thumbUrl: String,
    val fullUrl: String,
)

private data class QuickStickerCategory(
    val label: String,
    val query: String,
)

object OnlineStickerService {
    private const val USER_AGENT = "DxaVideoEditor/1.0 (Android)"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 10000
    private const val MAX_PREVIEW_PX = 256

    private val thumbMemCache = object : LruCache<String, ImageBitmap>(120) {}
    private val searchCache = ConcurrentHashMap<String, List<OnlineSticker>>()

    suspend fun search(rawQuery: String): Result<List<OnlineSticker>> {
        val q = rawQuery.trim().ifEmpty { "sparkle heart star" }
        val key = q.lowercase()
        searchCache[key]?.let { cached ->
            return Result.success(cached)
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                coroutineScope {
                    val iconifyDeferred = async { runCatching { searchIconify(q) }.getOrNull() }
                    val wikimediaDeferred = async { runCatching { searchWikimedia(q) }.getOrNull() }
                    val iconifyList = iconifyDeferred.await()
                    val wikimediaList = wikimediaDeferred.await()
                    if (iconifyList == null && wikimediaList == null) {
                        error("No internet connection or sticker service unavailable")
                    }
                    val merged = LinkedHashMap<String, OnlineSticker>()
                    iconifyList.orEmpty().forEach { item ->
                        merged.putIfAbsent(item.fullUrl, item)
                    }
                    wikimediaList.orEmpty().forEach { item ->
                        merged.putIfAbsent(item.fullUrl, item)
                    }
                    val result = merged.values.toList()
                    if (result.isNotEmpty()) {
                        searchCache[key] = result
                    }
                    result
                }
            }
        }
    }

    private fun searchIconify(query: String): List<OnlineSticker> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.iconify.design/search?query=$encoded&limit=48"
        val body = httpGetString(url) ?: error("Iconify request failed")
        val icons = JSONObject(body).optJSONArray("icons") ?: return emptyList()
        val out = ArrayList<OnlineSticker>(icons.length())
        for (i in 0 until icons.length()) {
            val iconId = icons.optString(i)
            val colon = iconId.indexOf(':')
            if (colon <= 0 || colon >= iconId.lastIndex) continue
            val prefix = iconId.substring(0, colon)
            val name = iconId.substring(colon + 1)
            val thumbUrl = "https://wsrv.nl/?url=https://api.iconify.design/$prefix/$name.svg?height=160&output=png&w=160"
            val fullUrl = "https://wsrv.nl/?url=https://api.iconify.design/$prefix/$name.svg?height=512&output=png&w=512"
            val title = name.replace('-', ' ').replace('_', ' ').trim().ifEmpty { iconId }
            val safeId = "ico_${prefix}_$name".replace(Regex("[^a-zA-Z0-9._-]"), "_")
            out += OnlineSticker(
                id = safeId,
                title = title,
                thumbUrl = thumbUrl,
                fullUrl = fullUrl,
            )
        }
        return out
    }

    private fun searchWikimedia(query: String): List<OnlineSticker> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://commons.wikimedia.org/w/api.php" +
            "?action=query&generator=search" +
            "&gsrsearch=$encoded%20transparent%20png" +
            "&gsrnamespace=6&gsrlimit=24" +
            "&prop=imageinfo&iiprop=url|mime&iiurlwidth=512&format=json"
        val body = httpGetString(url) ?: error("Wikimedia request failed")
        val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val out = mutableListOf<OnlineSticker>()
        val keys = pages.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val page = pages.optJSONObject(key) ?: continue
            val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            if (info.optString("mime") != "image/png") continue
            val thumbUrl = info.optString("thumburl").takeIf { it.startsWith("https://") } ?: continue
            val rawTitle = page.optString("title")
                .removePrefix("File:")
                .substringBeforeLast('.')
                .replace('_', ' ')
                .trim()
                .ifEmpty { "Sticker $key" }
            out += OnlineSticker(
                id = "wm_$key",
                title = rawTitle,
                thumbUrl = thumbUrl,
                fullUrl = thumbUrl,
            )
        }
        return out
    }

    suspend fun loadThumbnail(context: Context, sticker: OnlineSticker): ImageBitmap? {
        thumbMemCache.get(sticker.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val diskDir = File(context.cacheDir, "stickers_cache").apply { mkdirs() }
                val diskFile = File(diskDir, "${sticker.id}.png")
                val bytes = if (diskFile.exists() && diskFile.length() > 0L) {
                    diskFile.readBytes()
                } else {
                    val downloaded = httpDownloadBytes(sticker.thumbUrl) ?: return@runCatching null
                    if (isValidImageBytes(downloaded)) {
                        writeAtomic(diskFile, downloaded)
                    }
                    downloaded
                }
                decodeSampledBitmap(bytes, MAX_PREVIEW_PX)?.also { bmp ->
                    thumbMemCache.put(sticker.id, bmp)
                }
            }.getOrNull()
        }
    }

    suspend fun downloadAndInsert(context: Context, state: EditorState, sticker: OnlineSticker) {
        val dir = File(context.filesDir, "stickers").apply { mkdirs() }
        val safeId = sticker.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(dir, "$safeId.png")
        withContext(Dispatchers.IO) {
            if (!file.exists() || file.length() == 0L) {
                val bytes = httpDownloadBytes(sticker.fullUrl)
                    ?: sticker.thumbUrl.takeIf { it != sticker.fullUrl }?.let { httpDownloadBytes(it) }
                    ?: error("Could not download sticker ${sticker.title}")
                if (!isValidImageBytes(bytes)) {
                    error("Downloaded sticker is not a valid PNG")
                }
                writeAtomic(file, bytes)
            }
        }
        val decl = imageDeclaration(context, Uri.fromFile(file))
            ?: error("Could not decode sticker ${sticker.title}")
        val namedDecl = MediaDeclaration(
            decl.node.with("title", sticker.title).with("filename", "$safeId.png")
        )
        val kept = state.keepCopy(context, namedDecl, always = true)
        withContext(Dispatchers.Main) {
            state.addImage(kept)
        }
    }

    private fun httpGetString(urlString: String): String? {
        val conn = (URL(urlString).openConnection() as? HttpURLConnection) ?: return null
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpDownloadBytes(urlString: String): ByteArray? {
        val conn = (URL(urlString).openConnection() as? HttpURLConnection) ?: return null
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun isValidImageBytes(bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { it.write(bytes) }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }
}

object StickerLibrary {
    private val bitmapCache = ConcurrentHashMap<String, ImageBitmap>()

    val all: List<StickerItem> = listOf(
        // 1. Aesthetic & Scrapbook
        StickerItem("torn_tape", "Torn Paper Tape", StickerCategory.Scrapbook, "stickers/scrapbook/torn_tape.png", listOf("tape", "paper", "washi", "scrapbook")),
        StickerItem("film_frame", "Film Frame", StickerCategory.Scrapbook, "stickers/scrapbook/film_frame.png", listOf("film", "35mm", "frame", "retro", "cinema")),
        StickerItem("polaroid_border", "Polaroid Border", StickerCategory.Scrapbook, "stickers/scrapbook/polaroid_border.png", listOf("polaroid", "frame", "photo", "border")),
        StickerItem("wax_seal", "Wax Seal", StickerCategory.Scrapbook, "stickers/scrapbook/wax_seal.png", listOf("wax", "seal", "stamp", "vintage")),
        StickerItem("aesthetic_star", "Aesthetic Star", StickerCategory.Scrapbook, "stickers/scrapbook/aesthetic_star.png", listOf("star", "sparkle", "glow", "aesthetic")),

        // 2. Floral & Botanical
        StickerItem("line_flower", "Line-Art Flower", StickerCategory.Floral, "stickers/floral/line_flower.png", listOf("flower", "line", "floral", "minimal")),
        StickerItem("botanical_leaf", "Botanical Leaf", StickerCategory.Floral, "stickers/floral/botanical_leaf.png", listOf("leaf", "plant", "botanical", "nature")),
        StickerItem("sparkle_cluster", "Sparkle Cluster", StickerCategory.Floral, "stickers/floral/sparkle_cluster.png", listOf("sparkle", "twinkle", "magic", "stars")),
        StickerItem("butterfly", "Minimalist Butterfly", StickerCategory.Floral, "stickers/floral/butterfly.png", listOf("butterfly", "wing", "aesthetic", "nature")),
        StickerItem("floral_sprig", "Floral Sprig", StickerCategory.Floral, "stickers/floral/floral_sprig.png", listOf("sprig", "branch", "leaf", "flower")),

        // 3. Cute & Kawaii
        StickerItem("puffy_heart", "Puffy Heart", StickerCategory.Kawaii, "stickers/kawaii/puffy_heart.png", listOf("heart", "love", "pink", "cute")),
        StickerItem("fluffy_cloud", "Fluffy Cloud", StickerCategory.Kawaii, "stickers/kawaii/fluffy_cloud.png", listOf("cloud", "sky", "soft", "kawaii")),
        StickerItem("cute_bow", "Cute Bow", StickerCategory.Kawaii, "stickers/kawaii/cute_bow.png", listOf("bow", "coquette", "ribbon", "cute")),
        StickerItem("pastel_ribbon", "Pastel Ribbon", StickerCategory.Kawaii, "stickers/kawaii/pastel_ribbon.png", listOf("ribbon", "banner", "pastel", "label")),
        StickerItem("smiley_badge", "Smiley Badge", StickerCategory.Kawaii, "stickers/kawaii/smiley_badge.png", listOf("smiley", "happy", "face", "badge")),

        // 4. Doodle & Editorial
        StickerItem("hand_arrow", "Hand-Drawn Arrow", StickerCategory.Doodle, "stickers/doodle/hand_arrow.png", listOf("arrow", "pointer", "doodle", "sketch")),
        StickerItem("underline_swoosh", "Underline Swoosh", StickerCategory.Doodle, "stickers/doodle/underline_swoosh.png", listOf("underline", "swoosh", "brush", "accent")),
        StickerItem("highlight_circle", "Highlight Circle", StickerCategory.Doodle, "stickers/doodle/highlight_circle.png", listOf("circle", "highlight", "ring", "doodle")),
        StickerItem("burst_lines", "Burst Lines", StickerCategory.Doodle, "stickers/doodle/burst_lines.png", listOf("burst", "pop", "comic", "lines")),
        StickerItem("editorial_bracket", "Editorial Bracket", StickerCategory.Doodle, "stickers/doodle/editorial_bracket.png", listOf("bracket", "frame", "editorial", "quote")),
    )

    suspend fun loadPreviewBitmap(context: Context, sticker: StickerItem): ImageBitmap? {
        bitmapCache[sticker.assetPath]?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(sticker.assetPath).use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()?.also { bitmapCache[sticker.assetPath] = it }
        }
    }

    suspend fun insertSticker(context: Context, state: EditorState, sticker: StickerItem) {
        val dir = File(context.cacheDir, "stickers").apply { mkdirs() }
        val file = File(dir, "${sticker.id}.png")
        withContext(Dispatchers.IO) {
            context.assets.open(sticker.assetPath).use { input ->
                FileOutputStream(file).use { output ->
                    input.copyTo(output)
                }
            }
        }
        val decl = imageDeclaration(context, Uri.fromFile(file))
            ?: error("Could not decode sticker ${sticker.name}")
        val namedDecl = MediaDeclaration(
            decl.node.with("title", sticker.name).with("filename", "${sticker.id}.png")
        )
        val kept = state.keepCopy(context, namedDecl, always = true)
        withContext(Dispatchers.Main) {
            state.addImage(kept)
        }
    }
}

private val QuickCategories = listOf(
    QuickStickerCategory("Trending", "sparkle heart star"),
    QuickStickerCategory("3D Emoji", "fluent-emoji"),
    QuickStickerCategory("Aesthetic", "aesthetic star moon"),
    QuickStickerCategory("Hearts", "heart love"),
    QuickStickerCategory("Flowers", "flower rose leaf"),
    QuickStickerCategory("Sparkles", "sparkle glow"),
    QuickStickerCategory("Arrows", "arrow doodle"),
    QuickStickerCategory("Butterflies", "butterfly"),
    QuickStickerCategory("Fire", "fire flame"),
    QuickStickerCategory("Badges", "crown ribbon"),
)

@Composable
internal fun StickerBrowserDialog(state: EditorState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    var query by remember { mutableStateOf("") }
    var activeChipQuery by remember { mutableStateOf<String?>(QuickCategories.first().query) }
    var searchTrigger by remember { mutableIntStateOf(0) }
    var onlineResults by remember { mutableStateOf<List<OnlineSticker>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var offlineError by remember { mutableStateOf<String?>(null) }
    var insertingId by remember { mutableStateOf<String?>(null) }

    val effectiveQuery = query.trim().ifEmpty { activeChipQuery ?: QuickCategories.first().query }

    LaunchedEffect(effectiveQuery, searchTrigger) {
        loading = true
        offlineError = null
        if (query.isNotBlank()) {
            delay(400)
        }
        val res = OnlineStickerService.search(effectiveQuery)
        res.onSuccess { list ->
            onlineResults = list
            offlineError = null
        }.onFailure { err ->
            onlineResults = emptyList()
            offlineError = err.message ?: "Offline — showing bundled stickers"
        }
        loading = false
    }

    val offlineFallback = remember(query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            StickerLibrary.all
        } else {
            StickerLibrary.all.filter { item ->
                item.name.lowercase().contains(q) ||
                    item.category.title.lowercase().contains(q) ||
                    item.tags.any { it.contains(q) }
            }
        }
    }

    fun pickOnlineSticker(sticker: OnlineSticker) {
        if (insertingId != null) return
        insertingId = sticker.id
        scope.launch {
            try {
                OnlineStickerService.downloadAndInsert(context, state, sticker)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Could not insert sticker", Toast.LENGTH_SHORT).show()
            } finally {
                insertingId = null
            }
        }
    }

    fun pickOfflineSticker(sticker: StickerItem) {
        if (insertingId != null) return
        insertingId = sticker.id
        scope.launch {
            try {
                StickerLibrary.insertSticker(context, state, sticker)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Could not insert sticker", Toast.LENGTH_SHORT).show()
            } finally {
                insertingId = null
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Am.Panel)
                .systemBarsPadding()
                .padding(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Stickers", color = Am.OnDark, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Close",
                    color = Am.Accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onDismiss() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        if (it.isNotBlank()) activeChipQuery = null
                    },
                    placeholder = {
                        Text(
                            "Search online PNG stickers (sparkle, heart, arrow...)",
                            color = Am.Caption,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            Text(
                                "X",
                                color = Am.Caption,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        query = ""
                                        if (activeChipQuery == null) {
                                            activeChipQuery = QuickCategories.first().query
                                        }
                                        searchTrigger++
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboard?.hide()
                            searchTrigger++
                        },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Am.OnDark,
                        unfocusedTextColor = Am.OnDark,
                        focusedBorderColor = Am.Accent,
                        unfocusedBorderColor = Am.Caption,
                        cursorColor = Am.Accent,
                    ),
                    modifier = Modifier.weight(1f),
                )

                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Am.Accent)
                        .clickable {
                            keyboard?.hide()
                            searchTrigger++
                        }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                ) {
                    Text("Search", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickCategories.forEach { cat ->
                    val isActive = query.isBlank() && activeChipQuery == cat.query
                    CategoryChip(label = cat.label, active = isActive) {
                        query = ""
                        activeChipQuery = cat.query
                        searchTrigger++
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            when {
                loading -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = Am.Accent,
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "Searching transparent PNG stickers...",
                                color = Am.Caption,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
                offlineError != null -> {
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Am.PanelInset)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Offline mode — showing bundled stickers",
                                color = Am.Caption,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            CategoryChip(label = "Retry", active = true) { searchTrigger++ }
                        }
                        Spacer(Modifier.height(8.dp))
                        if (offlineFallback.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text("No bundled stickers match \"$query\"", color = Am.Caption, fontSize = 14.sp)
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(88.dp),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentPadding = PaddingValues(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(offlineFallback, key = { it.id }) { sticker ->
                                    StickerGridCell(
                                        sticker = sticker,
                                        busy = insertingId == sticker.id,
                                        onClick = { pickOfflineSticker(sticker) },
                                    )
                                }
                            }
                        }
                    }
                }
                onlineResults.isEmpty() -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("No online stickers found for \"$effectiveQuery\"", color = Am.Caption, fontSize = 14.sp)
                            Spacer(Modifier.height(10.dp))
                            CategoryChip(label = "Retry", active = true) { searchTrigger++ }
                        }
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(88.dp),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(onlineResults, key = { it.id }) { sticker ->
                            OnlineStickerGridCell(
                                sticker = sticker,
                                busy = insertingId == sticker.id,
                                onClick = { pickOnlineSticker(sticker) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) Am.Accent else Am.PanelInset)
            .border(1.dp, if (active) Am.Accent else Am.Caption.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            color = if (active) Color.Black else Am.OnDark,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun OnlineStickerGridCell(sticker: OnlineSticker, busy: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, sticker.id) {
        value = OnlineStickerService.loadThumbnail(context, sticker)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Am.PanelInset)
            .clickable(enabled = !busy, onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1F2229)),
            contentAlignment = Alignment.Center,
        ) {
            val img = bitmap
            if (img != null) {
                Image(
                    bitmap = img,
                    contentDescription = sticker.title,
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                    contentScale = ContentScale.Fit,
                )
            } else {
                CircularProgressIndicator(
                    color = Am.Caption,
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
            if (busy) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = Am.Accent,
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            if (busy) "Adding..." else sticker.title,
            color = Am.OnDark,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun StickerGridCell(sticker: StickerItem, busy: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, sticker.assetPath) {
        value = StickerLibrary.loadPreviewBitmap(context, sticker)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Am.PanelInset)
            .clickable(enabled = !busy, onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1F2229)),
            contentAlignment = Alignment.Center,
        ) {
            bitmap?.let { img ->
                Image(
                    bitmap = img,
                    contentDescription = sticker.name,
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (busy) "Adding..." else sticker.name,
            color = Am.OnDark,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
