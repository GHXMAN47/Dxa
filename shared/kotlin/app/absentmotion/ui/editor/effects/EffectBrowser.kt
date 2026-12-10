package app.absentmotion.ui.editor.effects

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.LinkedHashSet
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.BuildConfig
import app.absentmotion.R
import app.absentmotion.ai.AiAction
import app.absentmotion.ai.QUICK_SHARPEN
import app.absentmotion.audio.AudioFx
import app.absentmotion.audio.FxKind
import app.absentmotion.audio.VoicePreset
import app.absentmotion.audio.VoicePresets
import app.absentmotion.audio.audioEffects
import app.absentmotion.audio.fits
import app.absentmotion.audio.withAudioEffects
import app.absentmotion.audio.withVoicePreset
import app.absentmotion.compat.parseNovaPresetEffects
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.addEffectToChosen
import app.absentmotion.platform.ActivityResultContracts
import app.absentmotion.platform.rememberLauncherForActivityResult
import app.absentmotion.effects.AddedEffectCategory
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.effects.EffectHabits
import app.absentmotion.effects.EffectPreset
import app.absentmotion.effects.EffectRecommendationTarget
import app.absentmotion.effects.EffectTargetKind
import app.absentmotion.effects.PresetFavouriteStore
import app.absentmotion.effects.normalizeEffectTitle
import app.absentmotion.effects.novaCategoryColors
import app.absentmotion.effects.resolveVisualCategory
import app.absentmotion.library.CommunityClient
import app.absentmotion.library.CommunityItem
import app.absentmotion.library.installedIn
import app.absentmotion.library.parseCommunityIndex
import app.absentmotion.model.Layer
import app.absentmotion.model.addEffect
import app.absentmotion.model.effectTargets
import app.absentmotion.model.effects
import app.absentmotion.model.isKeyframed
import app.absentmotion.platform.BackHandler
import app.absentmotion.platform.BitmapFactory
import app.absentmotion.platform.Context
import app.absentmotion.platform.EffectPicture
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.Toast
import app.absentmotion.platform.asImageBitmap
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.adaptive.LocalAdaptiveSpace
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.CaptionsSheet
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.DeskDrop
import app.absentmotion.ui.editor.DeskIcon
import app.absentmotion.ui.editor.DropOrRise
import app.absentmotion.ui.editor.FavouriteStar
import app.absentmotion.ui.editor.MenuPopup
import app.absentmotion.ui.editor.MenuRow
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.editor.SearchField
import app.absentmotion.ui.editor.deskScrollbar
import app.absentmotion.ui.editor.deskShortcut
import app.absentmotion.ui.editor.deskVerticalScroll
import app.absentmotion.ui.editor.matchesSearch
import app.absentmotion.ui.editor.rightClick
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.home.CommunityItemSheet
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.home.HelpScreen
import app.absentmotion.ui.home.HomeIcons
import app.absentmotion.ui.home.handCursor
import app.absentmotion.ui.home.hoverFill
import app.absentmotion.ui.home.sessionAllowed
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Motion
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.Swap
import app.absentmotion.ui.theme.TilePress
import app.absentmotion.ui.theme.pressScale
import app.absentmotion.ui.theme.withUiFont
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs
import kotlin.math.sign

internal val LocalBlockedCategory = staticCompositionLocalOf<String?> { null }

internal fun EffectDefinition.usable(blocked: String?): Boolean = blocked == null || category != blocked

internal fun blockedCategory(layer: Layer?): String? = if (layer?.kind == "model") "3d" else null

private val LocalAddedEffectImport = staticCompositionLocalOf<AddedEffectImport?> { null }
private const val CreatorCategoryPrefix = "creator:"
private const val TabAll = "__all__"
private const val TabFavorites = "__favorites__"
private const val TabRecent = "__recent__"
private const val FolderCategoryMin = 24

private val AnimatedTransforms = setOf("location", "rotation", "scale", "tilt", "skew")

private val shaderAuditScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val shaderAuditRunning = java.util.concurrent.atomic.AtomicBoolean(false)

private enum class AuditBucket { COMPILE_FAILED, BLANK, PASSTHROUGH }

private data class AuditEntry(
    val bucket: AuditBucket,
    val id: String,
    val displayName: String,
    val reason: String,
)

private fun parseAuditLine(line: String, nameById: Map<String, String>): AuditEntry? {
    val (bucket, rest) = when {
        line.startsWith("[COMPILE_FAIL] ") -> AuditBucket.COMPILE_FAILED to line.removePrefix("[COMPILE_FAIL] ")
        line.startsWith("[BLANK_OUTPUT] ") -> AuditBucket.BLANK to line.removePrefix("[BLANK_OUTPUT] ")
        line.startsWith("[NO_VISUAL_CHANGE] ") -> AuditBucket.PASSTHROUGH to line.removePrefix("[NO_VISUAL_CHANGE] ")
        else -> return null
    }
    val colon = rest.indexOf(": ")
    val rawId = (if (colon >= 0) rest.substring(0, colon) else rest).trim()
    val reason = (if (colon >= 0) rest.substring(colon + 2) else "unknown").trim()
    val displayName = nameById[rawId]?.takeIf { it.isNotBlank() } ?: rawId
    return AuditEntry(bucket = bucket, id = rawId, displayName = displayName, reason = reason)
}

private fun saveBrokenEffectsTxt(context: android.content.Context, content: String): String {
    runCatching {
        java.io.File(context.cacheDir, "shader_audit.txt").writeText(content)
    }
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        val savedInDownloads = runCatching {
            val resolver = context.contentResolver
            val collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "dxa_broken_effects.txt")
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: return@runCatching null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                } ?: error("Cannot open MediaStore output stream")
                values.clear()
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "Downloads/dxa_broken_effects.txt"
            } catch (e: Throwable) {
                resolver.delete(uri, null, null)
                throw e
            }
        }.getOrNull()
        if (savedInDownloads != null) return savedInDownloads
    }
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    val outFile = java.io.File(dir, "dxa_broken_effects.txt")
    outFile.writeText(content)
    return outFile.absolutePath
}

private fun buildShaderAuditJsonList(definitions: List<EffectDefinition>): String {
    val arr = org.json.JSONArray()
    for (def in definitions) {
        if (def.native) continue
        val obj = org.json.JSONObject()
        obj.put("id", def.key)
        if (!def.sksl.isNullOrBlank()) {
            obj.put("sksl", def.sksl)
        } else if (def.stages.isNotEmpty()) {
            val stArr = org.json.JSONArray()
            for (st in def.stages) {
                stArr.put(org.json.JSONObject().put("sksl", st.sksl))
            }
            obj.put("stages", stArr)
        } else {
            continue
        }
        val pArr = org.json.JSONArray()
        for (p in def.params) {
            val po = org.json.JSONObject()
            po.put("id", p.id)
            po.put("kind", p.kind)
            po.put("default", p.default)
            if (p.min > -Float.MAX_VALUE / 2) po.put("min", p.min.toDouble())
            if (p.max < Float.MAX_VALUE / 2) po.put("max", p.max.toDouble())
            p.shaderId?.let { po.put("shader", it) }
            pArr.put(po)
        }
        obj.put("params", pArr)
        arr.put(obj)
    }
    return arr.toString()
}

private fun Layer.effectTargetKind(): EffectTargetKind {
    val media = mediaFill
    return when {
        kind == "text" -> EffectTargetKind.Text
        kind == "embedScene" -> EffectTargetKind.Group
        kind == "model" -> EffectTargetKind.Model
        media?.video == true -> EffectTargetKind.Video
        media != null -> EffectTargetKind.Photo
        else -> EffectTargetKind.Shape
    }
}

private fun Layer.recommendationTarget(look: app.absentmotion.effects.MediaLook, beats: Boolean, totalTime: Int): EffectRecommendationTarget {
    val target = effectTargetKind()
    val animated = node.child("transform")?.children.orEmpty().any {
        it.name in AnimatedTransforms && it.isKeyframed
    }
    val (hidden, active) = effects.partition { it["hidden"] == "true" }
    return EffectRecommendationTarget(
        target,
        animated,
        active.mapNotNull { it["id"] }.toSet(),
        hidden.mapNotNull { it["id"] }.toSet(),
        look,
        (endTime - startTime).let { it in 1..1500 && it * 3 <= totalTime },
        beats,
    )
}

@Composable
fun EffectBrowser(state: EditorState) {
    val blocked = if (state.effectTargets == null) blockedCategory(state.selected) else null
    val context = LocalContext.current
    val importer = remember(state.engine, context) { AddedEffectImport(context) { state.engine } }
    CompositionLocalProvider(LocalBlockedCategory provides blocked, LocalAddedEffectImport provides importer) {
        val pickFile = rememberAddedEffectPicker(importer)
        BrowserBody(state, pickFile)
        AddedEffectDialogs(importer, pickFile = pickFile)
    }
}

@Composable
internal fun rememberNovaPresetLauncher(
    state: EditorState,
    catalog: EffectCatalog,
    onApplied: () -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val targetLayer = state.selected
        if (targetLayer == null) {
            Toast.makeText(context, context.getString(R.string.import_nova_preset_no_layer), Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
                    parseNovaPresetEffects(context, bytes, catalog, targetLayer, state.scene.width.toFloat(), state.scene.height.toFloat())
                }.getOrNull()
            }
            when {
                result == null -> Toast.makeText(context, context.getString(R.string.import_nova_preset_failed), Toast.LENGTH_SHORT).show()
                result.matched == 0 -> Toast.makeText(context, context.getString(R.string.import_nova_preset_none), Toast.LENGTH_SHORT).show()
                else -> {
                    state.editSelected { current -> result.effects.fold(current) { acc, eff -> acc.addEffect(eff) } }
                    val msg = if (result.skipped > 0) {
                        context.getString(R.string.import_nova_preset_applied_skipped, result.matched, result.skipped)
                    } else {
                        context.getString(R.string.import_nova_preset_applied, result.matched)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    onApplied()
                }
            }
        }
    }
    return { picker.launch(arrayOf("*/*")) }
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
private fun BrowserBody(state: EditorState, pickFile: () -> Unit) {
    val blocked = LocalBlockedCategory.current
    val catalog by state.engine.effects.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ai = state.aiTools
    val history = remember { context.getSharedPreferences("effects", 0) }
    var recent by remember { mutableStateOf(history.getString("recent", "")!!.split('|').filter { it.isNotEmpty() }) }
    var favourites by remember { mutableStateOf(history.getStringSet("favourites", emptySet())!!.toSet()) }
    var habits by remember { mutableStateOf(EffectHabits.decode(history.getString("habits", null))) }
    val presetFavourites = remember { PresetFavouriteStore.get(context) }
    val layer = state.selected
    val audio = layer?.kind == "audio"
    val hasSound = audio || layer?.mediaFill?.video == true

    val initialTab = when (val initial = state.effectCategory) {
        null -> if (audio) "audio" else TabAll
        else -> initial
    }
    var selectedTab by remember { mutableStateOf(initialTab) }
    var selectedSubCategory by remember { mutableStateOf<String?>(null) }
    var selectedHomeCategory by remember { mutableStateOf<NovaHomeCategory?>(null) }
    var selectedCollection by remember { mutableStateOf<NovaCollection?>(null) }
    var creator by remember { mutableStateOf<String?>(null) }
    var packCategory by remember { mutableStateOf<String?>(null) }
    var askPack by remember { mutableStateOf<CommunityItem?>(null) }
    var openPack by remember { mutableStateOf<CommunityItem?>(null) }
    val officialPacks = remember(context) { officialEffectPacks(context) }
    var searching by remember { mutableStateOf(false) }
    var helpPage by remember { mutableStateOf<String?>(null) }
    var captionClip by remember { mutableStateOf<Long?>(null) }
    var query by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf(state.effectDetail?.let(catalog::find)) }
    LaunchedEffect(catalog) { detail = detail?.id?.let(catalog::find) }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    fun hideKeyboard() { focusManager.clearFocus(force = true); keyboard?.hide() }
    fun close() { hideKeyboard(); state.effectBrowserOpen = false }
    var fromAudio by remember { mutableStateOf(false) }

    val definitions = catalog.definitions
    val creators = remember(definitions) {
        definitions.filter { it.isAdded }.groupBy { it.addedCreator }.mapValues { (_, effects) ->
            effects.sortedBy { it.name.lowercase() }
        }
    }
    val otherCreators = stringResource(R.string.added_effect_other_creators)
    fun creatorName(effects: List<EffectDefinition>) =
        effects.maxByOrNull { it.addedModified }?.addedAuthor?.ifBlank { otherCreators } ?: otherCreators
    val categoryCreator = selectedTab.takeIf { it.startsWith(CreatorCategoryPrefix) }?.removePrefix(CreatorCategoryPrefix)
    val creatorPage = categoryCreator ?: creator
    LaunchedEffect(creatorPage) { packCategory = null }
    LaunchedEffect(selectedTab) {
        val suiteFilter = if (selectedTab == TabAll) null else selectedTab
        if (selectedTab !in EffectCatalog.Suites && selectedTab != TabAll) {
            selectedSubCategory = null
        } else if (selectedSubCategory != null && catalog.listed(suiteFilter, selectedSubCategory).isEmpty()) {
            selectedSubCategory = null
        }
    }
    val folderCategories = creatorPage?.let { creators[it] }?.takeIf { it.size > FolderCategoryMin }?.groupBy { it.category ?: "stylize" }?.takeIf { it.size > 1 }
    LaunchedEffect(creators, creatorPage) {
        if (creatorPage != null && creatorPage !in creators) {
            if (categoryCreator != null) selectedTab = TabAll else creator = null
        }
    }

    val grids = remember { HashMap<String, LazyGridState>() }
    val isAudioMode = selectedTab == "audio" || selectedTab == "voice"
    val isSuiteBrowse = !isAudioMode && selectedTab != "ai" && selectedTab != AddedEffectCategory &&
        selectedTab != TabFavorites && selectedTab != TabRecent && creatorPage == null

    fun back() {
        when {
            detail != null -> if (state.effectDetail != null) close() else detail = null
            searching -> { hideKeyboard(); searching = false; query = ""; grids.keys.removeAll { it.startsWith("search:") } }
            packCategory != null -> packCategory = null
            creator != null -> creator = null
            fromAudio -> { fromAudio = false; selectedTab = "audio" }
            selectedCollection != null -> { selectedCollection = null; selectedTab = TabAll }
            selectedHomeCategory != null -> { selectedHomeCategory = null; selectedTab = TabAll }
            selectedSubCategory != null -> selectedSubCategory = null
            selectedTab != TabAll && !audio && state.effectCategory == null -> { selectedTab = TabAll; grids.clear() }
            else -> close()
        }
    }
    BackHandler(onBack = ::back)

    fun favourite(effect: EffectDefinition) {
        val added = effect.id !in favourites
        favourites = if (added) favourites + effect.id else favourites - effect.id
        history.edit().putStringSet("favourites", favourites).apply()
        Toast.makeText(context, if (added) "Added to favorites" else "Removed from favorites", Toast.LENGTH_SHORT).show()
    }

    fun learn(effect: EffectDefinition) {
        val kinds = (state.effectTargets?.let { state.scene.effectTargets(it) } ?: listOfNotNull(state.selected)).map { it.effectTargetKind() }
        if (kinds.isEmpty()) return
        val look = app.absentmotion.effects.MediaLook()
        val target = state.selected?.recommendationTarget(look, state.scene.bookmarks.size >= 4, state.scene.totalTime)
        if (target != null) {
            habits = habits.used(kinds, effect.id, System.currentTimeMillis())
            history.edit().putString("habits", habits.encode()).apply()
        }
    }

    fun add(effect: EffectDefinition, preset: EffectPreset? = null) {
        if (!effect.usable(blocked)) return
        val targets = state.effectTargets
        if (targets != null) {
            val added = state.addEffectToChosen(targets, skip = { !effect.usable(blockedCategory(it)) }) { targetLayer: Layer ->
                effect.instance(preset, targetLayer.endTime - targetLayer.startTime)
            }
            if (added == 0) {
                Toast.makeText(context, context.getString(R.string.effects_paste_no_target), Toast.LENGTH_LONG).show()
            } else {
                learn(effect)
            }
            recent = (listOf(effect.id) + recent.filterNot { it == effect.id }).take(40)
            history.edit().putString("recent", recent.joinToString("|")).apply()
            close()
            return
        }
        learn(effect)
        state.editSelected { currentLayer -> currentLayer.addEffect(effect.instance(preset, currentLayer.endTime - currentLayer.startTime)) }
        recent = (listOf(effect.id) + recent.filterNot { it == effect.id }).take(40)
        history.edit().putString("recent", recent.joinToString("|")).apply()
        state.effectIndex = (state.selected?.effects?.size ?: 0) - 1
        close()
    }

    fun pick(effect: EffectDefinition) { if (!effect.isAdded && effect.usable(blocked)) add(effect) else detail = effect }

    fun editAudio(index: Int) {
        state.audioFxFocus = index
        state.panel = EditorPanel.Tools
        state.volumeOpen = true
        close()
    }

    fun addAudio(kind: FxKind) {
        val effects = state.selected?.audioEffects ?: return
        if (!effects.fits(kind)) return
        state.editSelected { it.withAudioEffects(it.audioEffects + AudioFx.of(kind)) }
        editAudio(effects.size)
    }

    fun applyVoice(preset: VoicePreset) {
        state.editSelected { it.withVoicePreset(preset) }
        editAudio(state.selected?.audioEffects?.indexOfFirst { it.kind == FxKind.Voice } ?: -1)
    }

    val audioName = stringResource(R.string.effects_category_audio)
    val voiceName = stringResource(R.string.layer_tool_voice_filters)
    val addedName = stringResource(R.string.added_effect_category)
    val favoriteName = stringResource(R.string.effectbrowser_favorite)
    val recentName = stringResource(R.string.effectbrowser_recent)
    val browserTitle = stringResource(R.string.effectbrowser_title)
    val categoryNames = catalog.categories.toMap()

    val totalCatalogCount = remember(catalog) { catalog.listed(null, null).size }
    val suiteCounts = remember(catalog, totalCatalogCount) {
        buildMap {
            put(TabAll, totalCatalogCount)
            EffectCatalog.Suites.forEach { suite -> put(suite, catalog.listed(suite, null).size) }
        }
    }

    val topTabs: List<Pair<String, String>> = remember(audioName, addedName, favoriteName, recentName, hasSound, creator, suiteCounts, totalCatalogCount) {
        buildList {
            add(TabFavorites to favoriteName)
            add(TabRecent to recentName)
            add(TabAll to "All ($totalCatalogCount)")
            EffectCatalog.Suites.forEach { suite ->
                val count = suiteCounts[suite] ?: 0
                if (count > 0) add(suite to "$suite ($count)")
            }
            if (PlatformFeatures.ai) add("ai" to "AI")
            if (hasSound) add("audio" to audioName)
            add(AddedEffectCategory to addedName)
        }
    }

    // Debounced search query for background filtering
    val coroutineScope = rememberCoroutineScope()
    val searchQuery by produceState(initialValue = "", key1 = query, key2 = searching) {
        val queryFlow = MutableStateFlow(query)
        val debounced = queryFlow
            .debounce(150) // 150ms debounce
            .map { it.trim() }
            .distinctUntilChanged()
        val job = coroutineScope.launch(Dispatchers.Default) {
            debounced.collect { value ->
                queryFlow.value = value
                this@produceState.value = value
            }
        }
        queryFlow.value = query
        value = query
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            job.cancel()
        }
    }

    // Offload search to background with 80-result cap
    val searchResults by produceState(initialValue = emptyList<EffectDefinition>(), key1 = searching, key2 = searchQuery, key3 = catalog) {
        if (!searching || audio || searchQuery.isBlank()) {
            value = emptyList()
        } else {
            val job = coroutineScope.launch(Dispatchers.Default) {
                withContext(Dispatchers.Default) {
                    val byName = catalog.search(searchQuery)
                    val seenNames = byName.mapTo(HashSet()) { it.resolvedSuite to normalizeEffectTitle(it.name) }
                    val byPreset = catalog.definitions.filter { d ->
                        d !in byName &&
                        (d.resolvedSuite to normalizeEffectTitle(d.name)) !in seenNames &&
                        d.presets.any { matchesSearch(searchQuery, it.name) }
                    }.distinctBy { it.resolvedSuite to normalizeEffectTitle(it.name) }
                    val combined = (byName + byPreset).distinctBy { it.resolvedSuite to normalizeEffectTitle(it.name) }.take(80)
                    value = combined
                }
            }
            job.join()
        }
    }

    val addedPage = !searching && selectedTab == AddedEffectCategory && creatorPage == null
    val favList = if (!searching && selectedTab == TabFavorites) {
        presetFavourites.resolve(catalog.definitions).map { it.first to it.second } +
            favourites.mapNotNull(catalog::find).map { it to null }
    } else emptyList()
    val recentList = if (!searching && selectedTab == TabRecent) {
        recent.mapNotNull(catalog::find).distinct()
    } else emptyList()

    val isHomeView = !searching && selectedTab == TabAll && selectedSubCategory == null &&
        selectedHomeCategory == null && selectedCollection == null && creatorPage == null && !audio

    val activeCategoryEffects = remember(selectedCollection, selectedHomeCategory, catalog) {
        when {
            selectedCollection != null -> selectedCollection!!.resolveEffects(catalog)
            selectedHomeCategory != null -> selectedHomeCategory!!.resolveEffects(catalog)
            else -> null
        }
    }

    val results = remember(searching, searchResults, creatorPage, folderCategories, packCategory, creators, addedPage, selectedTab, catalog, selectedSubCategory, selectedHomeCategory, selectedCollection, activeCategoryEffects) {
        when {
            searching -> searchResults
            creatorPage != null && folderCategories != null -> packCategory?.let { folderCategories[it] }.orEmpty()
            creatorPage != null -> creators[creatorPage].orEmpty()
            addedPage || selectedTab == "ai" || selectedTab == TabFavorites || selectedTab == TabRecent -> emptyList()
            activeCategoryEffects != null -> {
                if (selectedTab in EffectCatalog.Suites) {
                    activeCategoryEffects.filter { it.resolvedSuite == selectedTab }
                } else {
                    activeCategoryEffects
                }
            }
            isHomeView -> emptyList()
            else -> {
                val suiteFilter = if (selectedTab == TabAll) null else selectedTab
                catalog.listed(suiteFilter, selectedSubCategory).sortedBy { it.name.lowercase() }
            }
        }
    }

    val stepping = detail != null || searching || fromAudio || creator != null || packCategory != null ||
        selectedCollection != null || selectedHomeCategory != null || selectedSubCategory != null ||
        (selectedTab != TabAll && !audio && state.effectCategory == null)

    val heading = detail?.let { categoryNames[it.category] ?: it.name } ?: when {
        creatorPage != null && packCategory != null -> categoryNames[packCategory] ?: creatorName(creators[creatorPage].orEmpty())
        creatorPage != null -> creatorName(creators[creatorPage].orEmpty())
        selectedCollection != null -> selectedCollection!!.title
        selectedHomeCategory != null -> selectedHomeCategory!!.title
        selectedTab == "audio" -> audioName
        selectedTab == "voice" -> voiceName
        selectedTab == AddedEffectCategory -> addedName
        selectedTab == TabFavorites -> favoriteName
        selectedTab == TabRecent -> recentName
        selectedTab == "ai" -> "AI"
        isSuiteBrowse && !isHomeView -> if (selectedTab == TabAll) browserTitle else selectedTab
        else -> browserTitle
    }

    val subtitleText = when {
        detail != null || searching -> null
        selectedCollection != null || selectedHomeCategory != null -> "${results.size} effects"
        selectedTab == TabFavorites -> "${favList.size} effects"
        selectedTab == TabRecent -> "${recentList.size} effects"
        isSuiteBrowse && !isHomeView -> "${results.size} effects"
        isHomeView -> "$totalCatalogCount effects"
        else -> null
    }

    val creatorTiles = creators.entries.sortedBy { creatorName(it.value).lowercase() }
    val page = listOf(searching, selectedTab, selectedSubCategory, creator, packCategory)
    var shownDetail by remember { mutableStateOf<EffectDefinition?>(null) }
    if (detail != null) shownDetail = detail

    fun pageAt() = if (audio || searching || detail != null || creator != null) -1 else topTabs.indexOfFirst { it.first == selectedTab }
    val at = pageAt()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    var shift by remember { mutableFloatStateOf(0f) }
    var slid by remember { mutableStateOf<Any?>(null) }
    val pull = remember { floatArrayOf(0f) }
    val sliding = remember { arrayOfNulls<Job>(1) }
    LaunchedEffect(page) { if (page != slid) slid = null }
    val depth = when { creator != null && !searching -> 2; searching || selectedSubCategory != null || selectedTab != TabAll -> 1; else -> 0 }
    val lastDepth = remember { intArrayOf(depth) }
    val way = remember(page) { (depth - lastDepth[0]).sign.also { lastDepth[0] = depth } }
    val slide = Modifier.graphicsLayer { translationX = shift }

    fun swipeStart(way: Int): Boolean {
        if (way == 0) return false
        sliding[0]?.cancel()
        pull[0] = 0f
        return true
    }

    fun swipeDrag(dx: Float, width: Float) {
        if (width <= 0f) return
        pull[0] += dx
        shift = pull[0] * if (EffectSwipe.page(pageAt(), topTabs.size, pull[0], rtl) != null) 0.25f else 0.08f
    }

    fun swipeEnd(velocity: Float?, width: Float) {
        val to = EffectSwipe.page(pageAt(), topTabs.size, pull[0], rtl)
        val swipeWay = sign(pull[0])
        if (to == null || velocity == null || !EffectSwipe.commits(abs(pull[0]), width, velocity * swipeWay, EffectSwipe.PAGE_SHARE, EffectSwipe.FLING_DP * density.density)) {
            sliding[0] = scope.launch { animate(shift, 0f, animationSpec = spring()) { v, _ -> shift = v } }
            return
        }
        val next = topTabs[to].first
        selectedTab = next
        slid = listOf(false, next, null, null, null)
        sliding[0] = scope.launch { animate(-swipeWay * EffectSwipe.SLIDE_DP * density.density, 0f, animationSpec = Motion.enter()) { v, _ -> shift = v } }
    }

    val rootFocus = remember { FocusRequester() }
    if (deskLayout) LaunchedEffect(Unit) { rootFocus.requestFocus() }

    fun keyPage(delta: Float, isRtl: Boolean): Boolean {
        val to = EffectSwipe.page(pageAt(), topTabs.size, delta, isRtl) ?: return false
        val next = topTabs[to].first
        selectedTab = next
        slid = listOf(false, next, null, null, null)
        return true
    }

    fun browserKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || query.isNotEmpty()) return false
        return when {
            event.key == Key.Tab && event.isCtrlPressed -> keyPage(if (event.isShiftPressed) 1f else -1f, false)
            event.key == Key.DirectionRight && !event.isCtrlPressed -> keyPage(-1f, rtl)
            event.key == Key.DirectionLeft && !event.isCtrlPressed -> keyPage(1f, rtl)
            else -> false
        }
    }

    val latestKey by rememberUpdatedState<(KeyEvent) -> Boolean> { browserKey(it) }
    if (deskLayout) DisposableEffect(Unit) {
        val hook: (KeyEvent) -> Boolean = { latestKey(it) }
        DeskDrop.browserKey = hook
        onDispose { if (DeskDrop.browserKey === hook) DeskDrop.browserKey = null }
    }

    val twoPane = LocalAdaptiveSpace.current?.wide == true
    val importNovaLabel = stringResource(R.string.import_nova_preset)
    val moreLabel = stringResource(R.string.structure_more_actions)
    val launchNovaImport = rememberNovaPresetLauncher(state, catalog) { close() }
    val appContext = context.applicationContext
    var headerMenuOpen by remember { mutableStateOf(false) }
    val runShaderAudit: () -> Unit = {
        headerMenuOpen = false
        if (shaderAuditRunning.compareAndSet(false, true)) {
            Toast.makeText(appContext, "Running Shader Audit...", Toast.LENGTH_SHORT).show()
            val defsSnapshot = catalog.definitions
            shaderAuditScope.launch {
                try {
                    val auditResult = runCatching {
                        withContext(Dispatchers.IO) {
                            val nameById = HashMap<String, String>(defsSnapshot.size * 2).apply {
                                for (def in defsSnapshot) {
                                    put(def.key, def.name)
                                    put(def.id, def.name)
                                }
                            }
                            val shaderDefs = defsSnapshot.filter { !it.native && (!it.sksl.isNullOrBlank() || it.stages.isNotEmpty()) }
                            var total = 0
                            var active = 0
                            var passthrough = 0
                            var blank = 0
                            var compileFailed = 0
                            val rawFindings = LinkedHashSet<String>()
                            val headerRegex = Regex("""Visual Render Audit:\s*(\d+)\s*total\s*\|\s*(\d+)\s*active\s*&\s*rendering\s*\|\s*(\d+)\s*no-visual-change\s*\(passthrough\)\s*\|\s*(\d+)\s*blank/broken\s*\|\s*(\d+)\s*compile-failed""")
                            for (batch in shaderDefs.chunked(10)) {
                                kotlinx.coroutines.yield()
                                val batchJson = buildShaderAuditJsonList(batch)
                                val batchReport = app.absentmotion.engine.NativeEngine.auditAllShaders(batchJson)
                                val lines = batchReport.lineSequence().toList()
                                val hdr = lines.firstOrNull()?.let { headerRegex.find(it) }
                                if (hdr != null) {
                                    total += hdr.groupValues[1].toIntOrNull() ?: 0
                                    active += hdr.groupValues[2].toIntOrNull() ?: 0
                                    passthrough += hdr.groupValues[3].toIntOrNull() ?: 0
                                    blank += hdr.groupValues[4].toIntOrNull() ?: 0
                                    compileFailed += hdr.groupValues[5].toIntOrNull() ?: 0
                                }
                                for (line in lines.drop(1)) {
                                    if (line.isNotBlank()) rawFindings.add(line)
                                }
                            }
                            val parsed = rawFindings.mapNotNull { parseAuditLine(it, nameById) }
                            val byNameOrder = compareBy<AuditEntry>(
                                { it.displayName.lowercase() },
                                { it.id.lowercase() },
                            )
                            val compileList = parsed.filter { it.bucket == AuditBucket.COMPILE_FAILED }.distinctBy { it.id }.sortedWith(byNameOrder)
                            val blankList = parsed.filter { it.bucket == AuditBucket.BLANK }.distinctBy { it.id }.sortedWith(byNameOrder)
                            val passList = parsed.filter { it.bucket == AuditBucket.PASSTHROUGH }.distinctBy { it.id }.sortedWith(byNameOrder)

                            val compileCount = maxOf(compileFailed, compileList.size)
                            val blankCount = maxOf(blank, blankList.size)
                            val passCount = maxOf(passthrough, passList.size)
                            val notWorkingCount = compileCount + blankCount + passCount

                            val fullReport = buildString {
                                appendLine("=== DXA BROKEN EFFECTS AUDIT ===")
                                appendLine("Total Tested: $total | Working: $active | Not Working: $notWorkingCount")
                                appendLine("(Compile Failed: $compileCount | Blank/Black: $blankCount | No Visual Change: $passCount)")
                                appendLine()
                                appendLine("--- 1. COMPILE FAILED ($compileCount) ---")
                                for (entry in compileList) {
                                    appendLine("- ${entry.displayName} (${entry.id}) \u2014 ${entry.reason}")
                                }
                                appendLine()
                                appendLine("--- 2. BLANK / BLACK OUTPUT ($blankCount) ---")
                                for (entry in blankList) {
                                    appendLine("- ${entry.displayName} (${entry.id}) \u2014 ${entry.reason}")
                                }
                                appendLine()
                                appendLine("--- 3. NO VISUAL CHANGE / PASSTHROUGH ($passCount) ---")
                                for (entry in passList) {
                                    appendLine("- ${entry.displayName} (${entry.id}) \u2014 ${entry.reason}")
                                }
                            }.trimEnd()

                            val savedPath = runCatching { saveBrokenEffectsTxt(appContext, fullReport) }.getOrNull()
                            Triple(fullReport, notWorkingCount, savedPath)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        auditResult.fold(
                            onSuccess = { (fullReport, notWorkingCount, savedPath) ->
                                val cm = appContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                val copyResult = runCatching {
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Shader Audit", fullReport))
                                }
                                if (copyResult.isFailure && savedPath != null) {
                                    runCatching {
                                        val fallbackClip = fullReport.take(120_000) + "\n...(full report saved to $savedPath)"
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("Shader Audit", fallbackClip))
                                    }
                                }
                                val pathMsg = savedPath?.let { " | Saved: $it" } ?: ""
                                val clipMsg = if (copyResult.isSuccess) "Copied $notWorkingCount broken" else "Saved $notWorkingCount broken"
                                Toast.makeText(appContext, "$clipMsg$pathMsg", Toast.LENGTH_LONG).show()
                            },
                            onFailure = { e ->
                                val msg = "Shader Audit failed: ${e.message ?: "unknown error"}"
                                Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
                            },
                        )
                    }
                } finally {
                    shaderAuditRunning.set(false)
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(BrowserBg).systemBarsPadding().then(if (deskLayout) Modifier.focusRequester(rootFocus).onKeyEvent(::browserKey).focusable() else Modifier)) {
        helpPage?.let { hPage -> HelpScreen(hPage) { helpPage = null } }
        if (deskLayout) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (stepping) DeskIcon(ChromeIcons.Back, stringResource(R.string.topbar_back), action = ::back)
                Column(Modifier.weight(1f).padding(start = if (stepping) 4.dp else 12.dp, end = 12.dp)) {
                    val deskTitle = if (searching) "$browserTitle  ${results.size} / $totalCatalogCount" else heading
                    Text(deskTitle, color = Am.OnDark, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!searching && subtitleText != null) {
                        Text(subtitleText, color = Am.OnDarkDim, fontSize = 11.sp, maxLines = 1)
                    }
                }
                if (!isAudioMode) {
                    DeskIcon(
                        if (selectedTab == TabFavorites) PanelIcons.StarFilled else PanelIcons.Star,
                        favoriteName,
                    ) {
                        selectedCollection = null
                        selectedHomeCategory = null
                        selectedSubCategory = null
                        selectedTab = if (selectedTab == TabFavorites) TabAll else TabFavorites
                    }
                    Box {
                        DeskIcon(PanelIcons.More, moreLabel) { headerMenuOpen = true }
                        Presence(headerMenuOpen) {
                            MenuPopup(DropOrRise, { headerMenuOpen = false }, TransformOrigin(1f, 0f)) {
                                MenuRow(importNovaLabel) { headerMenuOpen = false; launchNovaImport() }
                                MenuRow("Copy Shader Audit") { runShaderAudit() }
                            }
                        }
                    }
                    SearchField(query, {
                        query = it
                        if (it.isNotEmpty() && !searching) { state.effectDetail = null; detail = null; searching = true } else if (it.isEmpty() && searching) searching = false
                    }, Modifier.width(260.dp).height(36.dp), hint = stringResource(R.string.home_search), background = Am.Panel)
                }
                DeskIcon(ChromeIcons.Close, deskShortcut(R.string.action_close, "Esc")) { close() }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(48.dp).background(BrowserBg), verticalAlignment = Alignment.CenterVertically) {
                BrowserButton(if (stepping) PanelIcons.Back else EffectIcons.Close, stringResource(if (stepping) R.string.topbar_back else R.string.action_close), ::back)
                if (searching) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    BasicTextField(
                        query,
                        { query = it },
                        Modifier.weight(1f).padding(8.dp).focusRequester(focus),
                        singleLine = true,
                        textStyle = TextStyle(color = Am.OnDark, fontSize = 17.sp, textDirection = TextDirection.Content).withUiFont(),
                        cursorBrush = SolidColor(Am.Accent),
                    )
                    Text(
                        "${results.size} / $totalCatalogCount",
                        Modifier.padding(end = 8.dp),
                        color = Am.OnDarkDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                } else {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(heading, color = Am.OnDark, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitleText != null) {
                            Text(subtitleText, color = Am.OnDarkDim, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1)
                        }
                    }
                }
                if (isAudioMode) Spacer(Modifier.size(44.dp))
                else {
                    Box(
                        Modifier.size(40.dp).clickable {
                            selectedCollection = null
                            selectedHomeCategory = null
                            selectedSubCategory = null
                            selectedTab = if (selectedTab == TabFavorites) TabAll else TabFavorites
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (selectedTab == TabFavorites) PanelIcons.StarFilled else PanelIcons.Star,
                            favoriteName,
                            Modifier.size(22.dp),
                            tint = if (selectedTab == TabFavorites) Am.Favorite else Am.OnDark,
                        )
                    }
                    Box(Modifier.size(40.dp).clickable {
                        state.effectDetail = null
                        detail = null
                        searching = true
                    }, contentAlignment = Alignment.Center) {
                        Icon(EffectIcons.Search, stringResource(R.string.home_search), Modifier.size(22.dp), tint = Am.OnDark)
                    }
                    Box {
                        Box(Modifier.size(40.dp).clickable { headerMenuOpen = true }, contentAlignment = Alignment.Center) {
                            Icon(EffectIcons.MoreVert, moreLabel, Modifier.size(20.dp), tint = Am.OnDark)
                        }
                        Presence(headerMenuOpen) {
                            MenuPopup(DropOrRise, { headerMenuOpen = false }, TransformOrigin(1f, 0f)) {
                                MenuRow(importNovaLabel) { headerMenuOpen = false; launchNovaImport() }
                                MenuRow("Copy Shader Audit") { runShaderAudit() }
                            }
                        }
                    }
                }
            }
        }

        if (!searching && !audio && selectedTab != "voice") {
            val suitePills = remember(suiteCounts, totalCatalogCount, activeCategoryEffects) {
                buildList {
                    if (activeCategoryEffects != null) {
                        add(TabAll to ("All" to activeCategoryEffects.size))
                        val perSuite = activeCategoryEffects.groupingBy { it.resolvedSuite }.eachCount()
                        EffectCatalog.Suites.forEach { suite ->
                            val count = perSuite[suite] ?: 0
                            if (count > 0) add(suite to (suite to count))
                        }
                    } else {
                        add(TabAll to ("All" to totalCatalogCount))
                        EffectCatalog.Suites.forEach { suite ->
                            val count = suiteCounts[suite] ?: 0
                            if (count > 0) add(suite to (suite to count))
                        }
                    }
                }
            }
            NovaSuiteFilterPillsRow(
                pills = suitePills,
                selectedSuite = if (selectedTab == TabAll || selectedTab in EffectCatalog.Suites) selectedTab else "",
                onSelect = { suiteKey ->
                    selectedTab = suiteKey
                    if (selectedHomeCategory == null && selectedCollection == null) {
                        selectedSubCategory = null
                        creator = null
                        packCategory = null
                        fromAudio = false
                    }
                },
            )
            if (isSuiteBrowse && selectedTab in EffectCatalog.Suites && selectedHomeCategory == null && selectedCollection == null) {
                val activeSuite = selectedTab
                val allInSuiteCount = suiteCounts[selectedTab] ?: totalCatalogCount
                val subCategoryItems = remember(catalog, activeSuite) {
                    EffectCatalog.Categories.entries.mapNotNull { (catKey, catLabel) ->
                        val count = catalog.listed(activeSuite, catKey).size
                        if (count > 0) Triple(catKey, catLabel, count) else null
                    }
                }
                NovaSubCategoryBar(
                    allCount = allInSuiteCount,
                    categories = subCategoryItems,
                    selectedCategory = selectedSubCategory,
                    onSelect = { selectedSubCategory = it },
                )
            }
        }

        val detailPane: @Composable () -> Unit = {
            AnimatedVisibility(
                detail != null,
                enter = slideInHorizontally(tween(300, easing = Motion.EaseOut)) { if (rtl) -it else it },
                exit = slideOutHorizontally(tween(240, easing = Motion.EaseIn)) { if (rtl) -it else it },
            ) {
                shownDetail?.let { effect ->
                    Column(Modifier.fillMaxSize().background(BrowserBg).pointerInput(Unit) {}.deskVerticalScroll()) {
                        EffectHero(catalog, effect)
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                            if (!effect.isAdded) Row(Modifier.fillMaxWidth().height(48.dp).clickable { helpPage = "effects/${effect.page}.html" }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(ExportIcons.Help, null, Modifier.size(22.dp), tint = Am.OnDark)
                                Text(stringResource(R.string.effect_help), Modifier.padding(start = 12.dp), color = Am.OnDark, fontSize = 15.sp)
                            }
                            if (state.effectDetail == null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.standard_settings),
                                    Modifier.weight(1f).height(48.dp).alpha(if (effect.usable(blocked)) 1f else 0.35f)
                                        .clickable(enabled = effect.usable(blocked)) { add(effect) }.padding(12.dp),
                                    color = Am.OnDark,
                                    fontSize = 15.sp,
                                )
                                FavouriteStar(effect.id in favourites, { favourite(effect) }, stringResource(R.string.effectbrowser_favorite), Modifier.size(48.dp))
                            }
                            if (state.effectDetail == null && !effect.available && effect.status != "ok") {
                                Text(effect.status, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), color = Color(0xFFFF6B6B), fontSize = 12.sp)
                            }
                            if (state.effectDetail == null) effect.presets.forEach { preset ->
                                Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Row(
                                        Modifier.weight(1f).fillMaxHeight().alpha(if (effect.usable(blocked)) 1f else 0.35f)
                                            .clickable(enabled = effect.usable(blocked)) { add(effect, preset) }.padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Thumbnail(catalog, effect.thumbnail(preset), Modifier.size(56.dp).clip(RoundedCornerShape(5.dp)), ContentScale.Crop, effect.displayCategory, effect.resolvedSuite, effect.name)
                                        Text(preset.name, Modifier.weight(1f).padding(start = 12.dp), color = Am.OnDark, fontSize = 15.sp, maxLines = 1)
                                    }
                                    FavouriteStar(presetFavourites.contains(effect, preset), { presetFavourites.toggle(effect, preset) }, stringResource(R.string.effectbrowser_favorite_preset), Modifier.size(48.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(2f).fillMaxHeight()) {
                Swap(page, Modifier.fillMaxSize().effectSwipe(at >= 0, ::swipeStart, ::swipeDrag, ::swipeEnd), rise = if (slid == page || way != 0) 0.dp else 8.dp, shift = if (slid == page) 0.dp else 48.dp * way * (if (rtl) -1 else 1)) {
                    if (catalog.message != null && !isAudioMode && creatorPage == null && selectedTab != AddedEffectCategory && selectedTab != "ai" && !searching && definitions.isEmpty()) {
                        Box(Modifier.fillMaxSize().then(slide).padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(catalog.message!!, color = Am.OnDark, fontSize = 14.sp, textAlign = TextAlign.Center)
                        }
                    } else if (!searching && isAudioMode) {
                        val effects = layer?.audioEffects.orEmpty()
                        val audioGrid = grids.getOrPut(selectedTab) { LazyGridState() }
                        LazyVerticalGrid(
                            if (deskLayout || twoPane) GridCells.Adaptive(120.dp) else GridCells.Fixed(3),
                            Modifier.fillMaxSize().then(slide).deskScrollbar(audioGrid),
                            audioGrid,
                            contentPadding = PaddingValues(if (deskLayout) 16.dp else 10.dp),
                        ) {
                            if (selectedTab == "audio") {
                                item(key = "voice-category", span = { GridItemSpan(maxLineSpan) }) {
                                    AudioFolderTile(voiceName, VoiceOrder.count { it != FxKind.Voice } + VoicePresets.size) { fromAudio = true; selectedTab = "voice" }
                                }
                                itemsIndexed(AudioOrder) { i, kind ->
                                    AudioTile(stringResource(kind.label), i, effects.fits(kind)) { addAudio(kind) }
                                }
                            } else {
                                itemsIndexed(VoiceOrder.filterNot { it == FxKind.Voice }) { i, kind ->
                                    AudioTile(stringResource(kind.label), i, effects.fits(kind)) { addAudio(kind) }
                                }
                                itemsIndexed(VoicePresets) { i, preset ->
                                    AudioTile(stringResource(preset.name), i + 2, effects.any { it.kind == FxKind.Voice } || effects.fits(FxKind.Voice)) { applyVoice(preset) }
                                }
                            }
                        }
                    } else {
                        val autoCaptionsLabel = stringResource(R.string.auto_captions)
                        val aiQueryMatch = !searching || matchesSearch(query, autoCaptionsLabel)
                        val aiBeatMatch = !searching || matchesSearch(query, "AI Auto Beat-Sync", "Beat Sync")
                        val actions = if (PlatformFeatures.ai && (searching || selectedTab == "ai")) {
                            AiAction.entries.filter { it.offered && (!audio || it == AiAction.Noise) && matchesSearch(query, stringResource(it.title)) }
                        } else emptyList()

                        val gridKey = when {
                            searching -> "search:$query"
                            creatorPage != null -> CreatorCategoryPrefix + creatorPage
                            selectedCollection != null -> "col:${selectedCollection!!.id}"
                            selectedHomeCategory != null -> "cat:${selectedHomeCategory!!.id}"
                            else -> "$selectedTab:${selectedSubCategory.orEmpty()}"
                        }
                        val resultGrid = grids.getOrPut(gridKey) { LazyGridState() }
                        val columns = when {
                            isHomeView -> if (deskLayout || twoPane) GridCells.Adaptive(168.dp) else GridCells.Fixed(2)
                            deskLayout || twoPane -> GridCells.Adaptive(120.dp)
                            else -> GridCells.Fixed(3)
                        }

                        val highlights = remember(catalog) { if (isHomeView) resolveHighlights(catalog) else emptyList() }
                        val collections = remember(catalog) { if (isHomeView) buildCreativeCollections(catalog) else emptyList() }
                        val homeRecents = remember(catalog, recent) { if (isHomeView) resolveRecentOrSeeded(catalog, recent) else emptyList() }
                        val favCount = favourites.size + presetFavourites.resolve(catalog.definitions).size
                        val addedCount = creators.values.sumOf { it.size }
                        val homeCategories = remember(catalog, favCount, addedCount, hasSound) {
                            if (isHomeView) buildHomeCategoryTiles(catalog, favCount, addedCount, hasSound) else emptyList()
                        }

                        LazyVerticalGrid(
                            columns,
                            Modifier.fillMaxSize().then(slide).deskScrollbar(resultGrid),
                            resultGrid,
                            contentPadding = PaddingValues(if (deskLayout) 16.dp else 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (isHomeView) 8.dp else 2.dp),
                            verticalArrangement = Arrangement.spacedBy(if (isHomeView) 8.dp else 2.dp),
                        ) {
                            if (isHomeView) {
                                if (highlights.isNotEmpty()) {
                                    item(key = "home-highlights", span = { GridItemSpan(maxLineSpan) }) {
                                        NovaHighlightsCarousel(
                                            catalog = catalog,
                                            effects = highlights,
                                            favourites = favourites,
                                            blocked = blocked,
                                            onPick = ::pick,
                                            onFavourite = ::favourite,
                                        )
                                    }
                                }
                                if (collections.isNotEmpty()) {
                                    item(key = "home-collections", span = { GridItemSpan(maxLineSpan) }) {
                                        NovaCreativeCollectionsCarousel(
                                            collections = collections,
                                            onOpen = { selectedTab = TabAll; selectedCollection = it },
                                        )
                                    }
                                }
                                if (homeRecents.isNotEmpty()) {
                                    item(key = "home-recent", span = { GridItemSpan(maxLineSpan) }) {
                                        NovaRecentlyUsedStrip(
                                            catalog = catalog,
                                            effects = homeRecents,
                                            favourites = favourites,
                                            blocked = blocked,
                                            onPick = ::pick,
                                            onFavourite = ::favourite,
                                        )
                                    }
                                }
                                items(homeCategories, key = { "hcat:${it.id}" }) { tile ->
                                    if (tile.isRichBanner) {
                                        NovaRichCategoryBannerCard(tile) {
                                            when (tile.id) {
                                                "audio" -> selectedTab = "audio"
                                                "my_effects" -> selectedTab = if (favCount > 0 || addedCount == 0) TabFavorites else AddedEffectCategory
                                                "nodevideo" -> selectedTab = "Node Video"
                                                else -> { selectedTab = TabAll; selectedHomeCategory = tile }
                                            }
                                        }
                                    } else {
                                        NovaAccentCategoryTile(tile) {
                                            when (tile.id) {
                                                "audio" -> selectedTab = "audio"
                                                "my_effects" -> selectedTab = if (favCount > 0 || addedCount == 0) TabFavorites else AddedEffectCategory
                                                "nodevideo" -> selectedTab = "Node Video"
                                                else -> { selectedTab = TabAll; selectedHomeCategory = tile }
                                            }
                                        }
                                    }
                                }
                                item(key = "home-footer", span = { GridItemSpan(maxLineSpan) }) {
                                    NovaBrowserFooter(totalCatalogCount)
                                }
                            }
                            if (PlatformFeatures.ai && hasSound && ((selectedTab == "ai" && !searching) || (searching && aiQueryMatch))) {
                                item(key = "ai-captions") { AudioTile(autoCaptionsLabel, 5, true) { state.playing = false; captionClip = layer.id } }
                            }
                            if (PlatformFeatures.ai && ((selectedTab == "ai" && !searching) || (searching && aiBeatMatch))) {
                                item(key = "ai-beat-sync") { AiBeatSyncTile(layer, ai) }
                            }
                            if (!searching && folderCategories != null && packCategory == null) {
                                val names = catalog.categories.toMap()
                                items(
                                    folderCategories.entries.sortedBy { (key, _) ->
                                        catalog.categories.indexOfFirst { it.first == key }.let { if (it < 0) Int.MAX_VALUE else it }
                                    }.toList(),
                                    key = { "folder-${it.key}" },
                                ) { (key, effects) ->
                                    FolderCategoryTile(catalog, names[key] ?: key, effects.size, effects.firstNotNullOfOrNull { it.addedPicture }, 100f) { packCategory = key }
                                }
                            }
                            if (addedPage) {
                                items(officialPacks, key = { "pack-${it.name}" }, span = { GridItemSpan(maxLineSpan) }) { pack ->
                                    OfficialPackCard(pack, catalog) { if (sessionAllowed) openPack = pack else askPack = pack }
                                }
                                item(key = "add-effect") { AddEffectTile(100f, pickFile) }
                                items(creatorTiles, key = { "creator-${it.key}" }) { (slug, effects) ->
                                    AddedCreatorTile(catalog, slug, creatorName(effects), effects.firstNotNullOfOrNull { it.addedPicture }, 100f) { creator = slug }
                                }
                                if (creators.isEmpty()) item(key = "added-empty", span = { GridItemSpan(maxLineSpan) }) { AddedEffectsEmpty() }
                            }
                            items(actions, key = { "ai-${it.name}" }) { action ->
                                AiTile(action, state.selected, ai)
                            }
                            if (!searching && selectedTab == TabFavorites) {
                                if (favList.isEmpty()) {
                                    item(key = "fav-empty", span = { GridItemSpan(maxLineSpan) }) {
                                        EmptyNotice(stringResource(R.string.effectbrowser_favorite_empty))
                                    }
                                } else {
                                    items(favList, key = { (e, p) -> "fav:${e.id}:${p?.slug.orEmpty()}" }) { (effect, preset) ->
                                        EffectTile(
                                            catalog,
                                            effect,
                                            100f,
                                            { if (preset == null) pick(effect) else if (effect.usable(blocked)) add(effect, preset) else detail = effect },
                                            { favourite(effect) },
                                            true,
                                            preset,
                                            showSuiteBadge = !effect.isAdded,
                                        )
                                    }
                                }
                            }
                            if (!searching && selectedTab == TabRecent) {
                                if (recentList.isEmpty()) {
                                    item(key = "recent-empty", span = { GridItemSpan(maxLineSpan) }) {
                                        EmptyNotice(stringResource(R.string.effectbrowser_recent_empty))
                                    }
                                } else {
                                    items(recentList, key = { "recent:${it.id}" }) { effect ->
                                        EffectTile(catalog, effect, 100f, { pick(effect) }, { favourite(effect) }, effect.id in favourites, showSuiteBadge = !effect.isAdded)
                                    }
                                }
                            }
                            items(results, key = { it.shortcut ?: it.id }) { effect ->
                                EffectTile(
                                    catalog,
                                    effect,
                                    100f,
                                    { if (searching && effect in searchResults) detail = effect else pick(effect) },
                                    { favourite(effect) },
                                    effect.id in favourites,
                                    showSuiteBadge = !effect.isAdded && (searching || selectedTab == TabAll || selectedCollection != null || selectedHomeCategory != null),
                                )
                            }
                        }
                    }
                }
            }
            if (!twoPane) detailPane()
            if (twoPane) Box(Modifier.weight(1f).fillMaxHeight().background(RecommendedBg)) {
                val starred = presetFavourites.resolve(catalog.definitions).map { it.first to it.second } + favourites.mapNotNull(catalog::find).map { it to null }
                if (starred.isEmpty()) {
                    Text(stringResource(R.string.effectbrowser_favorite_empty), Modifier.align(Alignment.Center).padding(horizontal = 24.dp), color = Am.OnDarkDim, fontSize = 15.sp, textAlign = TextAlign.Center)
                } else {
                    LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(10.dp)) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(favoriteName, Modifier.padding(start = 6.dp, top = 6.dp, bottom = 10.dp), color = Am.OnDark, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        }
                        items(starred) { (effect, preset) ->
                            EffectTile(
                                catalog,
                                effect,
                                100f,
                                { if (preset == null) pick(effect) else if (effect.usable(blocked)) add(effect, preset) else detail = effect },
                                { favourite(effect) },
                                true,
                                preset,
                                showSuiteBadge = !effect.isAdded,
                            )
                        }
                    }
                }
                detailPane()
            }
        }
    }

    askPack?.let { pack ->
        AlertDialog(
            onDismissRequest = { askPack = null },
            title = { Text(stringResource(R.string.community_ask_title), color = Am.Navy) },
            text = { Text(stringResource(R.string.community_ask_note), color = Am.HomeMid) },
            confirmButton = { DialogPill(stringResource(R.string.community_ask_button)) { sessionAllowed = true; askPack = null; openPack = pack } },
            dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false) { askPack = null } },
            containerColor = Am.Card,
        )
    }
    openPack?.let { pack ->
        val importer = LocalAddedEffectImport.current
        val client = remember(context) { CommunityClient(context.cacheDir) }
        CommunityItemSheet(
            item = pack,
            thumb = null,
            client = client,
            engine = { state.engine },
            count = null,
            onDismiss = { openPack = null },
            onImport = {},
            onEffect = importer?.let { i -> { file -> scope.launch { i.pickCommunity(file, pack) } } },
            onPresetBundle = null,
        )
    }
    AiVideoDialog(ai, state.scene)
    AiNoiseDialog(ai)
    AiCutoutDialog(ai, state.scene)
    AiEnhanceDialog(ai, state.scene) { catalog.find(QUICK_SHARPEN)?.let(::pick) }
    captionClip?.let { id -> CaptionsSheet(state, clipId = id) { captionClip = null; close() } }
}

private fun suiteDotColor(suite: String): Color = when (suite) {
    TabAll -> Color(0xFF60A5FA)
    "Nova" -> Color(0xFF8B5CF6)
    "After Effects" -> Color(0xFF9999FF)
    "Alight Motion" -> Color(0xFF38BDF8)
    "Node Video" -> Color(0xFF34D399)
    "Boris FX" -> Color(0xFFF59E0B)
    "Red Giant" -> Color(0xFFEF4444)
    "Blurr" -> Color(0xFFEC4899)
    "Ultra Motion" -> Color(0xFFA855F7)
    "Gold Motion" -> Color(0xFFFBBF24)
    else -> Color(0xFF94A3B8)
}

@Composable
private fun NovaSuiteFilterPillsRow(
    pills: List<Pair<String, Pair<String, Int>>>,
    selectedSuite: String,
    onSelect: (String) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(BrowserBg)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        pills.forEach { (key, labelAndCount) ->
            val (label, count) = labelAndCount
            val selected = key == selectedSuite
            val dotColor = suiteDotColor(key)
            Row(
                Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(if (selected) Am.Accent else Am.Panel)
                    .border(
                        width = 1.dp,
                        color = if (selected) Am.Accent else Color.White.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(15.dp),
                    )
                    .hoverFill(15.dp, Color.White.copy(alpha = 0.08f))
                    .handCursor()
                    .clickable { onSelect(key) }
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (selected) Am.OnAccent else dotColor))
                Text(
                    label,
                    color = if (selected) Am.OnAccent else Am.OnDark,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    count.toString(),
                    color = if (selected) Am.OnAccent.copy(alpha = 0.85f) else Am.OnDarkDim,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

private data class NovaCollection(
    val id: String,
    val title: String,
    val description: String,
    val accentA: Color,
    val accentB: Color,
    val categories: Set<String>,
    val keywords: List<String>,
    val count: Int = 0,
) {
    fun resolveEffects(catalog: EffectCatalog): List<EffectDefinition> =
        catalog.listed(null, null).filter { def ->
            val catMatch = def.category in categories || def.alsoIn.any { it in categories }
            val text = "${def.name} ${def.description}".lowercase()
            val kwMatch = keywords.any { it in text }
            catMatch && kwMatch || (keywords.size >= 2 && keywords.count { it in text } >= 1 && def.category in categories)
        }.ifEmpty {
            catalog.listed(null, null).filter { def ->
                val text = "${def.name} ${def.description}".lowercase()
                keywords.any { it in text }
            }
        }.sortedBy { it.name.lowercase() }
}

private fun buildCreativeCollections(catalog: EffectCatalog): List<NovaCollection> {
    val specs = listOf(
        NovaCollection(
            id = "action_mmv",
            title = "Action MMV",
            description = "High-energy shakes, impacts, radial blurs & speed lines",
            accentA = Color(0xFFEF4444),
            accentB = Color(0xFFF97316),
            categories = setOf("blur", "distort", "time", "glitch"),
            keywords = listOf("shake", "impact", "radial", "zoom", "motion", "speed", "flash", "twitch"),
        ),
        NovaCollection(
            id = "dark_mmv",
            title = "Dark MMV",
            description = "Moody vignettes, deep shadows, chromatic aberration & grain",
            accentA = Color(0xFF6366F1),
            accentB = Color(0xFF1E293B),
            categories = setOf("color", "stylize", "glitch", "glow"),
            keywords = listOf("vignette", "shadow", "dark", "noir", "grain", "chromatic", "contrast", "bleach"),
        ),
        NovaCollection(
            id = "romantic_mmv",
            title = "Romantic MMV",
            description = "Soft dream glows, light leaks, warm halation & bokeh",
            accentA = Color(0xFFEC4899),
            accentB = Color(0xFFF43F5E),
            categories = setOf("glow", "color", "blur"),
            keywords = listOf("glow", "dream", "bokeh", "soft", "warm", "leak", "bloom", "halation", "sparkle"),
        ),
        NovaCollection(
            id = "cyberpunk_glitch",
            title = "Cyberpunk / Glitch",
            description = "RGB splits, scanlines, VHS distortion & neon edges",
            accentA = Color(0xFF06B6D4),
            accentB = Color(0xFFA855F7),
            categories = setOf("glitch", "stylize", "glow", "distort"),
            keywords = listOf("glitch", "rgb", "vhs", "scanline", "neon", "cyber", "pixel", "crt", "datamosh"),
        ),
        NovaCollection(
            id = "film_retro",
            title = "Film & Retro",
            description = "35mm film grain, halation, vintage LUTs & CRT",
            accentA = Color(0xFFF59E0B),
            accentB = Color(0xFF92400E),
            categories = setOf("color", "stylize", "procedural"),
            keywords = listOf("film", "retro", "vintage", "kodak", "fuji", "grain", "sepia", "lut", "8mm", "crt"),
        ),
        NovaCollection(
            id = "3d_motion",
            title = "3D & Motion",
            description = "3D extrusions, camera shakes, motion tiles & warps",
            accentA = Color(0xFF10B981),
            accentB = Color(0xFF3B82F6),
            categories = setOf("3d", "distort", "repeat"),
            keywords = listOf("3d", "extrude", "tile", "warp", "flip", "cube", "sphere", "tunnel", "perspective"),
        ),
    )
    return specs.mapNotNull { col ->
        val c = col.resolveEffects(catalog).size
        if (c > 0) col.copy(count = c) else null
    }
}

private data class NovaHomeCategory(
    val id: String,
    val title: String,
    val subtitle: String,
    val count: Int,
    val isRichBanner: Boolean,
    val accentColor: Color,
    val categoryKey: String? = null,
    val suiteKey: String? = null,
    val keywords: List<String> = emptyList(),
) {
    fun resolveEffects(catalog: EffectCatalog): List<EffectDefinition> = when {
        suiteKey != null -> catalog.listed(suiteKey, null).sortedBy { it.name.lowercase() }
        categoryKey != null -> catalog.listed(null, categoryKey).sortedBy { it.name.lowercase() }
        keywords.isNotEmpty() -> catalog.listed(null, null).filter { def ->
            val hay = "${def.name} ${def.description} ${def.key}".lowercase()
            keywords.any { it in hay }
        }.sortedBy { it.name.lowercase() }
        else -> catalog.listed(null, null).sortedBy { it.name.lowercase() }
    }
}

private fun buildHomeCategoryTiles(
    catalog: EffectCatalog,
    favCount: Int,
    addedCount: Int,
    hasSound: Boolean,
): List<NovaHomeCategory> {
    val all = catalog.listed(null, null)
    fun catCount(cat: String): Int = catalog.listed(null, cat).size
    fun kwCount(kws: List<String>): Int = all.count { def ->
        val hay = "${def.name} ${def.description} ${def.key}".lowercase()
        kws.any { it in hay }
    }

    val candidates = listOf(
        NovaHomeCategory("my_effects", "My effects", "Favorites & imported", favCount + addedCount, isRichBanner = false, accentColor = Color(0xFF3B4D6B)),
        NovaHomeCategory("color", "Color & Light", "Grading, LUTs & tone", catCount("color"), isRichBanner = true, accentColor = Color(0xFF7C3AED), categoryKey = "color"),
        NovaHomeCategory("blur", "Blur", "Gaussian, radial & motion", catCount("blur"), isRichBanner = true, accentColor = Color(0xFF2563EB), categoryKey = "blur"),
        NovaHomeCategory("distort", "Distortion", "Warps, lenses & ripples", catCount("distort"), isRichBanner = true, accentColor = Color(0xFF059669), categoryKey = "distort"),
        NovaHomeCategory("stylize", "Stylize", "Halftone, edges & looks", catCount("stylize"), isRichBanner = true, accentColor = Color(0xFFD97706), categoryKey = "stylize"),
        NovaHomeCategory("keying", "Keying & Cutout", "Chroma, luma & mattes", catCount("keying"), isRichBanner = true, accentColor = Color(0xFF10B981), categoryKey = "keying"),
        NovaHomeCategory("procedural", "Procedural", "Fractals, cells & noise", catCount("procedural"), isRichBanner = true, accentColor = Color(0xFF6366F1), categoryKey = "procedural"),
        NovaHomeCategory("repeat", "Repeat", "Tiles, mirrors & arrays", catCount("repeat"), isRichBanner = true, accentColor = Color(0xFF0EA5E9), categoryKey = "repeat"),
        NovaHomeCategory("3d", "3D", "Depth, extrude & camera", catCount("3d"), isRichBanner = true, accentColor = Color(0xFFEC4899), categoryKey = "3d"),
        NovaHomeCategory("text", "Text", "Typography & titles", catCount("text"), isRichBanner = true, accentColor = Color(0xFFF43F5E), categoryKey = "text"),
        NovaHomeCategory("mbl", "Magic Bullet Looks", "Cinema looks & film", catCount("mbl"), isRichBanner = false, accentColor = Color(0xFF6B4C1E), categoryKey = "mbl"),
        NovaHomeCategory("time", "Time", "Echo, trails & speed", catCount("time"), isRichBanner = false, accentColor = Color(0xFF6B2737), categoryKey = "time"),
        NovaHomeCategory("transform", "Transform", "Scale, flip & pin", catCount("transform"), isRichBanner = false, accentColor = Color(0xFF334155), categoryKey = "transform"),
        NovaHomeCategory("drawing", "Drawing", "Strokes, outlines & sketch", catCount("drawing"), isRichBanner = false, accentColor = Color(0xFF4C3575), categoryKey = "drawing"),
        NovaHomeCategory("audio", "Audio", "Sound & voice FX", if (hasSound) AudioOrder.size + VoiceOrder.size else 0, isRichBanner = false, accentColor = Color(0xFF184E54)),
        NovaHomeCategory("opacity", "Opacity", "Alpha, fade & blend", catCount("opacity"), isRichBanner = false, accentColor = Color(0xFF3F3F46), categoryKey = "opacity"),
        NovaHomeCategory("transition", "Transition", "Wipes, dissolves & slides", catCount("transition"), isRichBanner = false, accentColor = Color(0xFF5B3A6B), categoryKey = "transition"),
        NovaHomeCategory("capcut", "CapCut", "CapCut style presets", catCount("capcut"), isRichBanner = false, accentColor = Color(0xFF1E3A5F), categoryKey = "capcut"),
        NovaHomeCategory("custom", "Custom", "User & community shaders", addedCount, isRichBanner = false, accentColor = Color(0xFF2D4A3E)),
        NovaHomeCategory("generate", "Generate", "Gradients, beams & grids", catCount("generate"), isRichBanner = false, accentColor = Color(0xFF4A3728), categoryKey = "generate"),
        NovaHomeCategory("light", "Light", "Glow, rays & flares", catCount("glow"), isRichBanner = false, accentColor = Color(0xFF5C471B), categoryKey = "glow"),
        NovaHomeCategory("nodevideo", "Nodevideo", "Node Video suite", catalog.listed("Node Video", null).size, isRichBanner = false, accentColor = Color(0xFF164E3F), suiteKey = "Node Video"),
        NovaHomeCategory("video", "Video", "VHS, CRT & film look", catCount("glitch"), isRichBanner = false, accentColor = Color(0xFF4E2A3D), categoryKey = "glitch"),
    )
    return candidates.filter { it.id == "my_effects" || it.count > 0 }
}

private fun resolveHighlights(catalog: EffectCatalog): List<EffectDefinition> {
    val all = catalog.listed(null, null)
    val wanted = listOf("deep glow", "liquid glass", "energy beam", "lightning", "blob tracker", "anamorphic", "3d element", "element 3d", "ransom note")
    val picked = mutableListOf<EffectDefinition>()
    val usedKeys = HashSet<String>()
    for (w in wanted) {
        val nw = normalizeEffectTitle(w)
        val match = all.firstOrNull { def ->
            val nd = normalizeEffectTitle(def.name)
            (nd == nw || nw in nd) && def.key !in usedKeys
        }
        if (match != null) {
            picked.add(match)
            usedKeys.add(match.key)
        }
    }
    if (picked.size < 6) {
        for (def in all) {
            if (def.key !in usedKeys) {
                picked.add(def)
                usedKeys.add(def.key)
                if (picked.size >= 8) break
            }
        }
    }
    return picked
}

private fun resolveRecentOrSeeded(catalog: EffectCatalog, recentIds: List<String>): List<EffectDefinition> {
    val fromHistory = recentIds.mapNotNull(catalog::find).distinctBy { it.id }
    if (fromHistory.isNotEmpty()) return fromHistory.take(12)
    val seeds = listOf("element3d", "ransomnote", "textexplosion")
    val seeded = seeds.mapNotNull(catalog::find).toMutableList()
    val all = catalog.listed(null, null)
    val deepGlow = all.firstOrNull { "deepglow" in normalizeEffectTitle(it.name) }
    if (deepGlow != null && deepGlow !in seeded) seeded.add(1.coerceAtMost(seeded.size), deepGlow)
    return seeded.ifEmpty { all.take(8) }
}

@Composable
private fun NovaSectionHeader(icon: ImageVector, title: String, tint: Color = Am.Accent) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = tint)
        Text(title, color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun NovaHighlightsCarousel(
    catalog: EffectCatalog,
    effects: List<EffectDefinition>,
    favourites: Set<String>,
    blocked: String?,
    onPick: (EffectDefinition) -> Unit,
    onFavourite: (EffectDefinition) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        NovaSectionHeader(EffectIcons.Sparkle, "Highlights", Color(0xFFFBBF24))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            effects.forEach { effect ->
                val isFav = effect.id in favourites
                Column(
                    Modifier
                        .width(146.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Am.Panel)
                        .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(12.dp))
                        .alpha(if (effect.usable(blocked)) 1f else 0.35f)
                        .handCursor()
                        .combinedClickable(
                            onClick = { onPick(effect) },
                            onLongClick = { onFavourite(effect) },
                        )
                        .padding(bottom = 8.dp),
                ) {
                    Box(Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))) {
                        Thumbnail(
                            catalog = catalog,
                            path = effect.thumbnail,
                            modifier = Modifier.fillMaxSize(),
                            scale = ContentScale.Crop,
                            category = effect.displayCategory,
                            suite = effect.resolvedSuite,
                            name = effect.name,
                        )
                        if (isFav) {
                            Icon(
                                PanelIcons.StarFilled,
                                null,
                                Modifier.align(Alignment.TopEnd).padding(6.dp).size(15.dp),
                                tint = Am.Favorite,
                            )
                        }
                    }
                    Text(
                        effect.name,
                        Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        color = Am.OnDark,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun NovaCreativeCollectionsCarousel(
    collections: List<NovaCollection>,
    onOpen: (NovaCollection) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        NovaSectionHeader(PanelIcons.Palette, "Creative collections", Color(0xFFEC4899))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            collections.forEach { col ->
                Column(
                    Modifier
                        .width(178.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Am.Panel)
                        .border(1.dp, col.accentA.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .handCursor()
                        .clickable { onOpen(col) },
                ) {
                    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
                        drawRect(Brush.horizontalGradient(listOf(col.accentA.copy(alpha = 0.55f), col.accentB.copy(alpha = 0.55f))))
                        val wave = Path().apply {
                            moveTo(0f, size.height * 0.65f)
                            cubicTo(size.width * 0.35f, size.height * 0.15f, size.width * 0.65f, size.height * 1.05f, size.width, size.height * 0.45f)
                            lineTo(size.width, size.height)
                            lineTo(0f, size.height)
                            close()
                        }
                        drawPath(wave, Color.Black.copy(alpha = 0.25f))
                    }
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(col.title, color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(col.description, color = Am.OnDarkDim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${col.count} effects", color = col.accentA, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun NovaRecentlyUsedStrip(
    catalog: EffectCatalog,
    effects: List<EffectDefinition>,
    favourites: Set<String>,
    blocked: String?,
    onPick: (EffectDefinition) -> Unit,
    onFavourite: (EffectDefinition) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        NovaSectionHeader(EffectIcons.Recent, "Recently used", Color(0xFF38BDF8))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            effects.forEach { effect ->
                val isFav = effect.id in favourites
                Column(
                    Modifier
                        .width(74.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .alpha(if (effect.usable(blocked)) 1f else 0.35f)
                        .handCursor()
                        .combinedClickable(
                            onClick = { onPick(effect) },
                            onLongClick = { onFavourite(effect) },
                        )
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))) {
                        Thumbnail(
                            catalog = catalog,
                            path = effect.thumbnail,
                            modifier = Modifier.fillMaxSize(),
                            scale = ContentScale.Crop,
                            category = effect.displayCategory,
                            suite = effect.resolvedSuite,
                            name = effect.name,
                        )
                        if (isFav) {
                            Icon(PanelIcons.StarFilled, null, Modifier.align(Alignment.TopEnd).padding(4.dp).size(12.dp), tint = Am.Favorite)
                        }
                    }
                    Text(
                        effect.name,
                        Modifier.padding(top = 5.dp),
                        color = Am.OnDark,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun NovaRichCategoryBannerCard(tile: NovaHomeCategory, onClick: () -> Unit) {
    val accent = tile.accentColor
    val tileId = tile.id
    Box(
        Modifier
            .fillMaxWidth()
            .height(88.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF131722), accent.copy(alpha = 0.28f))))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .handCursor()
            .clickable(onClick = onClick),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                Brush.radialGradient(listOf(accent.copy(alpha = 0.32f), Color.Transparent), Offset(w * 0.82f, h * 0.28f), h * 0.85f),
                h * 0.85f,
                Offset(w * 0.82f, h * 0.28f),
            )
            when (tileId) {
                "distort", "procedural" -> {
                    val p = Path().apply {
                        moveTo(w * 0.45f, h * 0.8f)
                        cubicTo(w * 0.65f, h * 0.2f, w * 0.8f, h * 0.9f, w, h * 0.3f)
                    }
                    drawPath(p, accent.copy(alpha = 0.45f), style = Stroke(width = 1.8.dp.toPx()))
                }
                else -> {
                    drawCircle(accent.copy(alpha = 0.22f), h * 0.26f, Offset(w * 0.85f, h * 0.3f), style = Stroke(width = 1.5.dp.toPx()))
                }
            }
        }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    when (tile.id) {
                        "color" -> PanelIcons.ColorWheel
                        "text" -> ChromeIcons.TextTool
                        else -> EffectIcons.Sparkle
                    },
                    null,
                    Modifier.size(16.dp),
                    tint = accent,
                )
                Text(
                    tile.title,
                    color = Am.OnDark,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    tile.subtitle,
                    Modifier.weight(1f).padding(end = 6.dp),
                    color = Am.OnDarkDim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    tile.count.toString(),
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.42f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Am.OnDark,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun NovaAccentCategoryTile(tile: NovaHomeCategory, onClick: () -> Unit) {
    val accent = tile.accentColor
    Box(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(accent.copy(alpha = 0.42f))
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .handCursor()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            tile.title,
            Modifier.align(Alignment.TopStart).padding(end = 28.dp),
            color = Am.OnDark,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            tile.count.toString(),
            Modifier
                .align(Alignment.BottomEnd)
                .clip(RoundedCornerShape(5.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .padding(horizontal = 6.dp, vertical = 1.dp),
            color = Am.OnDark.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun NovaBrowserFooter(totalCount: Int) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "$totalCount effects in the catalog",
            color = Am.OnDarkDim,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        Text(
            "Hold an effect and tap the ★ to save it to favorites",
            color = Am.OnDarkDim.copy(alpha = 0.72f),
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NovaSubCategoryBar(
    allCount: Int,
    categories: List<Triple<String, String, Int>>,
    selectedCategory: String?,
    onSelect: (String?) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(RecommendedBg)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SubCategoryPill("All ($allCount)", selectedCategory == null) { onSelect(null) }
        categories.forEach { (key, label, count) ->
            SubCategoryPill("$label ($count)", selectedCategory == key) { onSelect(if (selectedCategory == key) null else key) }
        }
    }
}

@Composable
private fun SubCategoryPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val borderColor = if (selected) Am.Accent else Am.Line
    Box(
        Modifier
            .height(26.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(if (selected) Am.Accent.copy(alpha = 0.22f) else BrowserBg)
            .border(1.dp, borderColor, RoundedCornerShape(13.dp))
            .hoverFill(13.dp, Color.White.copy(alpha = 0.08f))
            .handCursor()
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Am.Accent else Am.OnDarkDim,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun EmptyNotice(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = Am.OnDarkDim, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

internal val VoiceOrder = listOf(FxKind.HighPitch, FxKind.LowPitch, FxKind.Voice)

internal val AudioOrder = listOf(FxKind.Reverb, FxKind.Echo, FxKind.Eq, FxKind.LowPass, FxKind.HighPass, FxKind.Compressor, FxKind.Gate, FxKind.Vibrato, FxKind.RingModulator)

private val BrowserBg get() = Am.Field
private val RecommendedBg get() = Am.PanelInset

@Composable
private fun BrowserButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, Modifier.size(24.dp), tint = Am.OnDark)
        HoldName(description)
    }
}

private fun suiteShortLabel(suite: String): String = when (suite) {
    "After Effects" -> "AE"
    "Alight Motion" -> "AM"
    "Node Video" -> "Node"
    "Boris FX" -> "Boris"
    "Red Giant" -> "Red Giant"
    "Blurr" -> "Blurr"
    "Ultra Motion" -> "Ultra"
    "Gold Motion" -> "Gold"
    else -> "Nova"
}

@Composable
private fun SuiteBadgePill(suite: String, modifier: Modifier = Modifier) {
    Text(
        text = suiteShortLabel(suite),
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.68f))
            .border(0.5.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
        color = Am.OnDark.copy(alpha = 0.92f),
        fontSize = if (deskLayout) 10.sp else 7.sp,
        lineHeight = if (deskLayout) 12.sp else 9.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
    )
}

@Composable
private fun EffectTile(
    catalog: EffectCatalog,
    effect: EffectDefinition,
    width: Float,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    favourite: Boolean,
    preset: EffectPreset? = null,
    showSuiteBadge: Boolean = false,
) {
    val press = remember { MutableInteractionSource() }
    val importer = LocalAddedEffectImport.current
    val scope = rememberCoroutineScope()
    var menu by remember(effect.id) { mutableStateOf(false) }
    val hold: () -> Unit = if (effect.isAdded && importer != null) ({ menu = true }) else onLongClick
    Column(
        Modifier
            .width(width.dp)
            .pressScale(press, TilePress)
            .alpha(if (effect.usable(LocalBlockedCategory.current)) 1f else 0.35f)
            .clip(RoundedCornerShape(8.dp))
            .hoverFill(8.dp, Am.Field)
            .handCursor()
            .rightClick(hold)
            .combinedClickable(press, LocalIndication.current, onClick = onClick, onLongClick = hold)
            .padding(5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Thumbnail(
                catalog = catalog,
                path = preset?.let(effect::thumbnail) ?: effect.thumbnail,
                modifier = Modifier.size((width - 7).dp).clip(RoundedCornerShape(6.dp)),
                scale = ContentScale.Crop,
                category = effect.displayCategory,
                suite = effect.resolvedSuite,
                name = effect.name,
            )
            if (effect.isAdded) {
                AddedThumbnailBadge()
                if (importer != null) Presence(menu) {
                    MenuPopup(DropOrRise, { menu = false }, TransformOrigin(0.5f, 0f)) {
                        val categoryName = catalog.categories.firstOrNull { it.first == effect.category }?.second
                        if (categoryName != null) {
                            val shown = catalog.isShownInCategory(effect)
                            val label = if (shown) R.string.added_effect_remove_from_category else R.string.added_effect_show_in_category
                            MenuRow(stringResource(label, categoryName), icon = if (shown) ChromeIcons.Minus else ChromeIcons.Plus) {
                                menu = false
                                scope.launch { importer.showInCategory(effect.id, !shown) }
                            }
                        }
                        MenuRow(stringResource(R.string.added_effect_remove), icon = ChromeIcons.Trash) {
                            menu = false
                            importer.removing = effect
                        }
                    }
                }
            }
            if (favourite) Icon(PanelIcons.StarFilled, null, Modifier.align(Alignment.TopEnd).padding(3.dp).size(14.dp), tint = Am.Favorite)
            if (showSuiteBadge && !effect.isAdded) {
                SuiteBadgePill(
                    suite = effect.resolvedSuite,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp),
                )
            }
            if (preset == null && catalog.isNew(effect)) {
                Text(
                    stringResource(R.string.t_new),
                    Modifier.align(Alignment.TopStart).padding(3.dp).clip(RoundedCornerShape(3.dp)).background(Am.Accent).padding(horizontal = 3.dp),
                    color = Am.OnAccent,
                    fontSize = if (deskLayout) 12.sp else 7.sp,
                    lineHeight = if (deskLayout) 14.sp else 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
        Text(
            preset?.name ?: effect.name,
            Modifier.fillMaxWidth().padding(top = 4.dp),
            color = Am.OnDark,
            fontSize = if (deskLayout) 12.sp else if (width > 100) 10.sp else 9.sp,
            lineHeight = if (deskLayout) 14.sp else 11.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun officialEffectPacks(context: Context): List<CommunityItem> = runCatching {
    val text = context.assets.open("effect-packs.json").use { it.readBytes().toString(Charsets.UTF_8) }
    parseCommunityIndex(text, BuildConfig.VERSION_CODE).items.filter { it.official }
}.getOrDefault(emptyList())

@Composable
private fun OfficialPackCard(pack: CommunityItem, catalog: EffectCatalog, onOpen: () -> Unit) {
    val installed = pack.installedIn(catalog)
    Row(
        Modifier.fillMaxWidth().padding(5.dp).clip(RoundedCornerShape(8.dp)).background(RecommendedBg).hoverFill(8.dp, Am.Field).handCursor()
            .clickable(onClick = onOpen).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(Am.Accent), Alignment.Center) {
            Icon(HomeIcons.Folder, null, Modifier.size(24.dp), tint = Am.OnAccent)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(pack.title, color = Am.OnDark, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                pluralStringResource(R.plurals.effects_count, pack.contents.size, pack.contents.size.toString()) + " · " + pack.creator,
                color = Am.OnDarkDim,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            stringResource(if (installed) R.string.community_downloaded else R.string.update_download),
            color = if (installed) Am.OnDarkDim else Am.Accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun FolderCategoryTile(catalog: EffectCatalog, name: String, count: Int, picture: String?, width: Float, onClick: () -> Unit) {
    Column(
        Modifier.width(width.dp).clip(RoundedCornerShape(6.dp)).hoverFill(6.dp, Am.Field).handCursor().clickable(onClick = onClick).padding(5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size((width - 7).dp).clip(RoundedCornerShape(5.dp)).background(RecommendedBg), Alignment.Center) {
            if (picture != null) Thumbnail(catalog, picture, Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).size(24.dp).clip(RoundedCornerShape(4.dp)).background(RecommendedBg), Alignment.Center) {
                Icon(HomeIcons.Folder, null, Modifier.size(18.dp), tint = Am.OnDark)
            }
        }
        Text(
            "$name ($count)",
            Modifier.fillMaxWidth().padding(top = 4.dp),
            color = Am.OnDark,
            fontSize = if (deskLayout) 12.sp else 8.sp,
            lineHeight = if (deskLayout) 14.sp else 9.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AddedCreatorTile(catalog: EffectCatalog, slug: String, name: String, picture: String?, width: Float, onClick: () -> Unit) {
    var menu by remember(slug) { mutableStateOf(false) }
    val hold = { menu = true }
    Column(
        Modifier.width(width.dp).clip(RoundedCornerShape(6.dp)).hoverFill(6.dp, Am.Field).handCursor()
            .rightClick(hold).combinedClickable(onClick = onClick, onLongClick = hold).padding(5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size((width - 7).dp).clip(RoundedCornerShape(5.dp)).background(RecommendedBg), Alignment.Center) {
            if (picture != null) Thumbnail(catalog, picture, Modifier.fillMaxSize())
            Box(
                Modifier.align(Alignment.BottomEnd).padding(4.dp).size(24.dp).clip(RoundedCornerShape(4.dp)).background(RecommendedBg),
                Alignment.Center,
            ) {
                Icon(HomeIcons.Folder, null, Modifier.size(18.dp), tint = Am.OnDark)
            }
            AddedThumbnailBadge()
            AddedCreatorMenu(slug, slug in catalog.shownAddedCreators, menu) { menu = false }
        }
        Text(
            name,
            Modifier.fillMaxWidth().padding(top = 4.dp),
            color = Am.OnDark,
            fontSize = if (deskLayout) 12.sp else 8.sp,
            lineHeight = if (deskLayout) 14.sp else 9.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AddedCreatorMenu(slug: String, shown: Boolean, expanded: Boolean, dismiss: () -> Unit) {
    val importer = LocalAddedEffectImport.current ?: return
    val scope = rememberCoroutineScope()
    Presence(expanded) {
        MenuPopup(DropOrRise, dismiss, TransformOrigin(0.5f, 0f)) {
            val label = if (shown) R.string.added_effect_remove_creator_category else R.string.added_effect_show_creator_category
            MenuRow(stringResource(label), icon = if (shown) ChromeIcons.Minus else ChromeIcons.Plus) {
                dismiss()
                scope.launch { importer.showCreatorCategory(slug, !shown) }
            }
        }
    }
}

@Composable
private fun BoxScope.AddedThumbnailBadge() {
    AddedEffectBadge(
        Modifier.align(Alignment.BottomStart).padding(4.dp)
            .clip(RoundedCornerShape(4.dp)).background(RecommendedBg).padding(2.dp),
    )
}

@Composable
internal fun AddedEffectBadge(modifier: Modifier = Modifier) {
    Icon(EffectIcons.Added, stringResource(R.string.added_effect_badge), modifier.size(16.dp), tint = Am.OnDark)
}

@Composable
private fun AddEffectTile(width: Float, onClick: () -> Unit) {
    Column(Modifier.width(width.dp).clip(RoundedCornerShape(6.dp)).hoverFill(6.dp, Am.Field).handCursor().clickable(onClick = onClick).padding(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size((width - 7).dp).clip(RoundedCornerShape(5.dp)).background(RecommendedBg), Alignment.Center) {
            Text(stringResource(R.string.added_effect_card), Modifier.padding(5.dp), color = Am.OnDark, fontSize = if (deskLayout) 13.sp else 12.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AddedEffectsEmpty() {
    val links = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.added_effect_empty_title), color = Am.OnDark, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.added_effect_empty_body), color = Am.OnDarkDim, fontSize = 14.sp)
        Text(stringResource(R.string.added_effect_safety), color = Am.OnDarkDim, fontSize = 14.sp)
        Text(
            stringResource(R.string.added_effect_guide),
            Modifier.handCursor().clickable {
                runCatching { links.openUri("https://github.com/Comett1225/AbsentMotion-Community/blob/main/effects/README.md") }
            }.padding(vertical = 8.dp),
            color = Am.Accent,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun EffectHero(catalog: EffectCatalog, effect: EffectDefinition) {
    val big by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, catalog, effect.key) {
        value = withContext(Dispatchers.IO) {
            catalog.bytes(effect.hero)?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(minOf(maxWidth / 1.25f, 340.dp))) {
            Box(Modifier.matchParentSize().background(RecommendedBg)) {
                val heroBmp = big
                if (heroBmp != null) {
                    androidx.compose.foundation.Image(heroBmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    NovaFallbackCard(effect.displayCategory, effect.resolvedSuite, effect.name)
                    EffectPicture(catalog, effect.thumbnail, ContentScale.Crop)
                }
            }
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.5f to Color.Transparent, 0.8f to BrowserBg.copy(alpha = 0.72f), 1f to BrowserBg)))
            Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                Text(effect.name, color = Am.OnDark, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(effect.description, Modifier.padding(top = 4.dp), color = Am.OnDark, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun NovaFallbackCard(category: String?, suite: String?, name: String? = null) {
    val resolvedCat = remember(category, name) { resolveVisualCategory(category, name) }
    val (c1Int, c2Int) = remember(resolvedCat) { novaCategoryColors(resolvedCat) }
    val c1 = remember(c1Int) { Color(c1Int) }
    val c2 = remember(c2Int) { Color(c2Int) }
    val badge = remember(suite) {
        when (suite) {
            "After Effects" -> "AE"
            "Alight Motion" -> "AM"
            "Node Video" -> "NV"
            "Blurr" -> "BL"
            "Ultra Motion" -> "UM"
            "Gold Motion" -> "GM"
            "Boris FX" -> "BFX"
            "Red Giant" -> "RG"
            else -> "NOVA"
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(Color(0xFF0E121E), Color(0xFF171D2E))))
            .border(1.dp, c1.copy(alpha = 0.35f), RoundedCornerShape(6.dp)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val m = size.minDimension
            val stroke = Stroke(width = 2.dp.toPx())
            when (resolvedCat) {
                "color" -> {
                    drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.55f), Color.Transparent), Offset(w * 0.38f, h * 0.46f), m * 0.42f), m * 0.42f, Offset(w * 0.38f, h * 0.46f))
                    drawCircle(Brush.radialGradient(listOf(c2.copy(alpha = 0.55f), Color.Transparent), Offset(w * 0.62f, h * 0.52f), m * 0.42f), m * 0.42f, Offset(w * 0.62f, h * 0.52f))
                    drawCircle(Color.White.copy(alpha = 0.35f), m * 0.28f, Offset(w * 0.5f, h * 0.5f), style = stroke)
                }
                "blur" -> {
                    drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.48f), Color.Transparent), Offset(w * 0.35f, h * 0.38f), m * 0.38f), m * 0.38f, Offset(w * 0.35f, h * 0.38f))
                    drawCircle(Brush.radialGradient(listOf(c2.copy(alpha = 0.48f), Color.Transparent), Offset(w * 0.65f, h * 0.62f), m * 0.38f), m * 0.38f, Offset(w * 0.65f, h * 0.62f))
                }
                "distort" -> {
                    for (step in 1..4) {
                        val y = h * (step / 5f)
                        val p = Path().apply {
                            moveTo(w * 0.12f, y)
                            cubicTo(w * 0.35f, y - m * 0.1f, w * 0.65f, y + m * 0.1f, w * 0.88f, y)
                        }
                        drawPath(p, if (step % 2 == 0) c1.copy(alpha = 0.65f) else c2.copy(alpha = 0.65f), style = stroke)
                    }
                }
                "stylize" -> {
                    val r = m * 0.08f
                    for (gy in 0..2) for (gx in 0..2) {
                        drawCircle(if ((gx + gy) % 2 == 0) c1.copy(alpha = 0.7f) else c2.copy(alpha = 0.6f), r, Offset(w * (0.25f + gx * 0.25f), h * (0.25f + gy * 0.25f)))
                    }
                }
                "glitch" -> {
                    drawRect(c1.copy(alpha = 0.7f), Offset(w * 0.14f, h * 0.28f), Size(w * 0.55f, h * 0.11f))
                    drawRect(c2.copy(alpha = 0.7f), Offset(w * 0.32f, h * 0.46f), Size(w * 0.54f, h * 0.11f))
                    drawRect(c1.copy(alpha = 0.5f), Offset(w * 0.2f, h * 0.64f), Size(w * 0.45f, h * 0.08f))
                }
                "3d" -> {
                    drawRect(c1.copy(alpha = 0.75f), Offset(w * 0.22f, h * 0.26f), Size(m * 0.42f, m * 0.42f), style = stroke)
                    drawRect(c2.copy(alpha = 0.75f), Offset(w * 0.36f, h * 0.36f), Size(m * 0.42f, m * 0.42f), style = stroke)
                }
                "procedural" -> {
                    val p = Path().apply {
                        moveTo(w * 0.1f, h * 0.62f)
                        cubicTo(w * 0.3f, h * 0.2f, w * 0.7f, h * 0.85f, w * 0.9f, h * 0.35f)
                    }
                    drawPath(p, c1.copy(alpha = 0.8f), style = stroke)
                    drawCircle(c2.copy(alpha = 0.45f), m * 0.22f, Offset(w * 0.5f, h * 0.5f), style = stroke)
                }
                "glow" -> {
                    drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.65f), Color.Transparent), Offset(w * 0.5f, h * 0.5f), m * 0.46f), m * 0.46f, Offset(w * 0.5f, h * 0.5f))
                    drawCircle(Color.White.copy(alpha = 0.8f), m * 0.2f, Offset(w * 0.5f, h * 0.5f), style = stroke)
                }
                "repeat" -> {
                    val cell = m * 0.18f
                    for (gy in 0..1) for (gx in 0..1) {
                        drawRect(if (gx == gy) c1.copy(alpha = 0.7f) else c2.copy(alpha = 0.7f), Offset(w * (0.27f + gx * 0.26f), h * (0.27f + gy * 0.26f)), Size(cell, cell), style = stroke)
                    }
                }
                else -> {
                    drawArc(c1.copy(alpha = 0.8f), -45f, 220f, false, Offset(w * 0.22f, h * 0.22f), Size(m * 0.56f, m * 0.56f), style = stroke)
                    drawCircle(c2.copy(alpha = 0.8f), m * 0.1f, Offset(w * 0.5f, h * 0.5f))
                }
            }
        }
        Text(
            badge,
            Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(3.dp)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 4.dp, vertical = 1.dp),
            color = c2,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
internal fun Thumbnail(
    catalog: EffectCatalog,
    path: String?,
    modifier: Modifier,
    scale: ContentScale = ContentScale.Fit,
    category: String? = null,
    suite: String? = null,
    name: String? = null,
) {
    val hasAsset by produceState(false, catalog, path) {
        value = withContext(Dispatchers.IO) { catalog.hasBytes(path) }
    }
    Box(modifier.background(RecommendedBg)) {
        if (!hasAsset && path != null) {
            NovaFallbackCard(category, suite, name)
        }
        EffectPicture(catalog, path, scale)
    }
}

internal object EffectSwipe {
    const val EDGE_DP = 24f
    const val FLING_DP = 800f
    const val SLIDE_DP = 40f
    const val DELETE_SHARE = 0.4f
    const val PAGE_SHARE = 0.25f

    fun direction(dx: Float, dy: Float, slop: Float): Int? = when {
        dx * dx + dy * dy <= slop * slop -> null
        abs(dx) > abs(dy) -> if (dx < 0f) -1 else 1
        else -> 0
    }

    fun fromEdge(x: Float, width: Float, edge: Float): Boolean = x < edge || x > width - edge

    fun commits(travel: Float, width: Float, velocity: Float, share: Float, fling: Float): Boolean =
        velocity >= fling || (travel >= width * share && velocity > -fling)

    fun page(at: Int, count: Int, pull: Float, rtl: Boolean): Int? {
        if (at < 0 || pull == 0f) return null
        return (at + if ((pull < 0f) != rtl) 1 else -1).takeIf { it in 0 until count }
    }
}

@Composable
internal fun Modifier.effectSwipe(enabled: Boolean, accept: (Int) -> Boolean, drag: (Float, Float) -> Unit, end: (Float?, Float) -> Unit): Modifier {
    if (deskLayout) return this
    val on by rememberUpdatedState(enabled)
    val begin by rememberUpdatedState(accept)
    val move by rememberUpdatedState(drag)
    val finish by rememberUpdatedState(end)
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onPlaced { place[0] = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val at = place[0]?.takeIf { it.isAttached } ?: return@awaitEachGesture
            if (!on || EffectSwipe.fromEdge(at.localToRoot(down.position).x, at.findRootCoordinates().size.width.toFloat(), EffectSwipe.EDGE_DP.dp.toPx())) return@awaitEachGesture
            var change = down
            var way: Int? = null
            while (way == null) {
                change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                way = EffectSwipe.direction(change.position.x - down.position.x, change.position.y - down.position.y, viewConfiguration.touchSlop)
            }
            if (way == 0 || !begin(way)) return@awaitEachGesture
            change.consume()
            val width = size.width.toFloat()
            val tracker = VelocityTracker().apply { addPointerInputChange(change) }
            while (true) {
                val next = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                if (next == null || (!next.pressed && next.isConsumed)) { finish(null, width); return@awaitEachGesture }
                tracker.addPointerInputChange(next)
                val dx = next.position.x - next.previousPosition.x
                next.consume()
                if (!next.pressed) break
                move(dx, width)
            }
            finish(tracker.calculateVelocity().x, width)
        }
    }
}
