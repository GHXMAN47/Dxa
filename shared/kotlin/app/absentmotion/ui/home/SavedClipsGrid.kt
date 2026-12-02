package app.absentmotion.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.library.SavedClip
import app.absentmotion.library.SavedClipsStore
import android.graphics.BitmapFactory
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SavedClipsGrid(onInsert: (SavedClip) -> Unit, revision: Int = 0) {
    val context = LocalContext.current
    val store = remember(context) { SavedClipsStore(context) }
    var clips by remember { mutableStateOf<List<SavedClip>>(emptyList()) }
    LaunchedEffect(store, revision) {
        clips = withContext(Dispatchers.IO) { store.list() }
    }
    if (clips.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Am.Panel).padding(16.dp), contentAlignment = Alignment.Center) {
            Text(
                "No saved clips yet.\nSelect a video layer, open its menu, and tap \"Save to My Clips\".",
                color = Am.OnDarkDim,
                fontSize = 12.sp,
            )
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize().background(Am.Panel),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(clips, key = { it.id }) { clip ->
            Column(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Am.Well)
                    .clickable { onInsert(clip) },
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black), contentAlignment = Alignment.Center) {
                    val bmp = remember(clip.thumbnailPath) {
                        clip.thumbnailPath?.let { path -> runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
                    }
                    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Text("Clip", color = Am.OnDarkDim, fontSize = 10.sp)
                }
                Text(
                    clip.name,
                    color = Am.OnDark,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
    }
}