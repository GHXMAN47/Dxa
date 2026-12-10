package app.absentmotion.ui.editor

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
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
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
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
        val namedDecl = app.absentmotion.model.MediaDeclaration(
            decl.node.with("title", sticker.name).with("filename", "${sticker.id}.png")
        )
        val kept = state.keepCopy(context, namedDecl, always = true)
        withContext(Dispatchers.Main) {
            state.addImage(kept)
        }
    }
}

@Composable
internal fun StickerBrowserDialog(state: EditorState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<StickerCategory?>(null) }
    var insertingId by remember { mutableStateOf<String?>(null) }

    val filtered = remember(query, selectedCategory) {
        val q = query.trim().lowercase()
        StickerLibrary.all.filter { item ->
            val catMatch = selectedCategory == null || item.category == selectedCategory
            val queryMatch = q.isEmpty() ||
                item.name.lowercase().contains(q) ||
                item.category.title.lowercase().contains(q) ||
                item.tags.any { it.contains(q) }
            catMatch && queryMatch
        }
    }

    fun pickSticker(sticker: StickerItem) {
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

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search stickers (tape, flower, heart, arrow...)", color = Am.Caption, fontSize = 13.sp) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Am.OnDark,
                    unfocusedTextColor = Am.OnDark,
                    focusedBorderColor = Am.Accent,
                    unfocusedBorderColor = Am.Caption,
                    cursorColor = Am.Accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CategoryChip(label = "All", active = selectedCategory == null) { selectedCategory = null }
                StickerCategory.entries.forEach { category ->
                    CategoryChip(
                        label = category.title,
                        active = selectedCategory == category,
                    ) { selectedCategory = category }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("No stickers match \"$query\"", color = Am.Caption, fontSize = 14.sp)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(96.dp),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.id }) { sticker ->
                        StickerGridCell(
                            sticker = sticker,
                            busy = insertingId == sticker.id,
                            onClick = { pickSticker(sticker) },
                        )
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
