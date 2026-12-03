package app.absentmotion.ui.editor

import app.absentmotion.ui.tutorial.tutorialGuard

import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.theme.presenceScrim
import app.absentmotion.ui.theme.withUiFont
import app.absentmotion.platform.BackHandler
import app.absentmotion.platform.rememberLauncherForActivityResult
import app.absentmotion.platform.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.absentmotion.fonts.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.home.swipeOpens
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.platform.BitmapFactory
import app.absentmotion.platform.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val BrowserBg get() = Am.PanelInset
private val DrawerBg get() = Am.Panel
private val BrowserLine get() = Am.Line

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun FontBrowser(library: FontLibrary, onSelect: (String) -> Unit, onClose: () -> Unit, googleList: (suspend () -> List<GoogleFamily>)? = null, deviceList: List<FontName>? = null) {
    val context = LocalContext.current
    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    var drawer by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf<String?>(null) }
    var categories by remember { mutableStateOf(library.browserCategories) }
    var sorting by remember { mutableStateOf(library.browserSorting) }
    var language by remember { mutableIntStateOf(library.browserLanguage) }
    var languageMenu by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<FontEntry?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val downloads by library.revision.collectAsState()
    var error by remember { mutableStateOf<FontError?>(null) }
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(FontSource.All) }
    var google by remember { mutableStateOf(emptyList<GoogleFamily>()) }
    var downloading by remember { mutableStateOf<String?>(null) }
    var dafontOpen by remember { mutableStateOf(false) }
    val searching = !search.isNullOrBlank()
    LaunchedEffect(searching) { if (searching && google.isEmpty()) google = (googleList ?: library::googleFonts)() }
    val device by produceState(emptyList<FontName>(), deviceList) { value = deviceList ?: withContext(Dispatchers.IO) { library.deviceFonts() } }
    LaunchedEffect(search != null) { if (search != null) { searchFocus.requestFocus(); keyboard?.show() } else keyboard?.hide() }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            val failures = mutableListOf<String>()
            var imported = 0
            uris.forEach { uri ->
                val result = try { library.importAll(uri) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { FontLibrary.Imported(emptyList(), listOf((uri.lastPathSegment ?: "") to FontProblem.Corrupted)) } catch (_: OutOfMemoryError) { FontLibrary.Imported(emptyList(), listOf((uri.lastPathSegment ?: "") to FontProblem.TooLarge)) }
                imported += result.fonts.size
                result.failures.forEach { (name, problem) -> failures += app.absentmotion.i18n.AppText.get(R.string.font_import_reason_line, name, app.absentmotion.i18n.AppText.get(FontReasons.getValue(problem))) }
            }
            if (failures.isNotEmpty()) error = FontError(if (imported == 0) R.string.font_import_failed_title else R.string.font_import_some_failed_title, R.string.font_import_reasons_body, failures.joinToString("\n"))
            revision++
        }
    }
    val choose = { name: String ->
        if (!loading) scope.launch {
            loading = true
            val file = library.resolve(name, download = true)
            loading = false
            if (file != null || FontName.parse(name).source != "googlefonts") onSelect(name)
            else error = FontError(R.string.font_load_failed_title, R.string.font_load_failed_body)
        }
        Unit
    }
    LaunchedEffect(categories, sorting, language) { library.browserCategories = categories; library.browserSorting = sorting; library.browserLanguage = language }
    val title = when {
        categories.isEmpty() || categories.containsAll(AllCategories) ->
            LanguageLabels[language]?.takeIf { language in TitledLanguages }?.let { stringResource(R.string.font_title_language, stringResource(it)) } ?: stringResource(R.string.font_title_all)
        language == 0 && categories.size == 1 -> stringResource(R.string.font_title_category, stringResource(CategoryLabels.getValue(categories.single())))
        else -> stringResource(R.string.font_title_filtered)
    }
    val closeSearch = { search = null; source = FontSource.All }
    BackHandler { when { drawer -> drawer = false; search != null -> closeSearch(); else -> onClose() } }
    val favourites = remember(revision) { library.favourites.toSet() }
    val results = remember(revision, categories, sorting, language, search, source, google, device, downloads) {
        fun kept(all: List<FontEntry>) = all.filter { entry ->
            val matchesCategory = categories.isEmpty() || entry.category in categories || (110 in categories && entry.name.xml in favourites)
            matchesCategory && (language == 0 || language in entry.languages || entry.category == 100)
        }.let { filtered -> if (sorting == "Alphabetical") filtered.sortedBy { it.name.label.lowercase() } else filtered }
        val realCategories = categories.filter { it in 1..5 }
        GoogleFonts.arrange(kept(library.importedFonts().map { FontEntry(it, 100, emptySet()) }), kept(FontCatalog.entries),
            device.map { FontEntry(it, 100, emptySet()) },
            google.filter { realCategories.isEmpty() || it.category in realCategories }, search.orEmpty(), source)
    }
    val entries = results.local
    val familyChosen = { family: GoogleFamily ->
        if (downloading == null) scope.launch {
            val name = family.regular.xml
            downloading = family.family
            val file = library.resolve(name, download = true)
            downloading = null
            if (file != null) onSelect(name) else error = FontError(R.string.font_load_failed_title, R.string.font_load_failed_body)
        }
        Unit
    }
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    Box(Modifier.fillMaxSize().background(BrowserBg).swipeOpens(!drawer && !loading, rtl, anywhere = true) { drawer = true }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(42.dp).border(0.5.dp, BrowserLine), verticalAlignment = Alignment.CenterVertically) {
                FontIconButton(TextIcons.Menu, stringResource(R.string.font_menu)) { drawer = true }
                if (search == null) Text(title, Modifier.weight(1f), color = Am.OnDark, fontSize = 16.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                else BasicTextField(search.orEmpty(), { search = it }, Modifier.weight(1f).focusRequester(searchFocus), textStyle = TextStyle(color = Am.Gold, fontSize = 16.sp, textDirection = androidx.compose.ui.text.style.TextDirection.Content).withUiFont(),
                    singleLine = true, decorationBox = { inner -> if (search.isNullOrEmpty()) Text(stringResource(R.string.type_here_to_search), color = Am.OnDark.copy(alpha = .3f), fontSize = 16.sp); inner() })
                FontIconButton(if (search == null) TextIcons.Search else TextIcons.Tick, if (search == null) stringResource(R.string.font_search) else stringResource(R.string.done)) {
                    if (search == null) search = "" else closeSearch()
                }
            }
            if (search != null) Row(Modifier.fillMaxWidth().height(44.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FontSource.entries.forEach { option ->
                    Box(Modifier.defaultMinSize(minHeight = 32.dp).clip(RoundedCornerShape(16.dp)).background(if (option == source) Am.Accent else Am.Field).clickable { source = option }.padding(horizontal = 14.dp, vertical = 6.dp), Alignment.Center) {
                        Text(stringResource(SourceLabels.getValue(option)), color = if (option == source) Am.OnAccent else Am.OnDark, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
            LazyVerticalGrid(if (app.absentmotion.ui.adaptive.LocalAdaptiveSpace.current?.wide == true) GridCells.Adaptive(180.dp) else GridCells.Fixed(2), Modifier.weight(1f)) {
                items(entries, key = { it.name.xml }) { entry ->
                    val needsDownload by produceState(false, entry.name.xml, downloads) {
                        value = !entry.bundled && entry.category != 100 && withContext(Dispatchers.IO) { library.localFile(entry.name.xml) == null }
                    }
                    Box(Modifier.fillMaxWidth().height(100.dp).border(.5.dp, BrowserLine).rightClick { if (entry.category == 100) deleting = entry }.combinedClickable(onLongClick = { if (entry.category == 100) deleting = entry }) { choose(entry.name.xml) }) {
                        FontPreview(library, entry.name.xml, "Abcdefg", Modifier.align(Alignment.TopCenter).padding(top = 13.dp, start = 10.dp, end = 10.dp).fillMaxWidth().height(46.dp))
                        Text(entry.name.label, Modifier.align(Alignment.BottomCenter).padding(start = 10.dp, end = 25.dp, bottom = 13.dp),
                            color = Am.OnDark, fontSize = 12.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        if (entry.category == 100) Icon(TextIcons.Import, stringResource(R.string.font_imported), Modifier.padding(8.dp).size(13.dp), tint = Am.OnDark.copy(alpha = .38f))
                        if (needsDownload) Icon(TextIcons.Cloud, stringResource(R.string.font_downloads_when_chosen), Modifier.align(Alignment.TopEnd).padding(8.dp).size(15.dp), tint = Am.OnDark.copy(alpha = .38f))
                        FavouriteStar(entry.name.xml in favourites, { library.favourite(entry.name.xml); revision++ }, stringResource(R.string.font_favorite), Modifier.align(Alignment.BottomEnd).size(34.dp),
                            starSize = 20.dp, offTint = Am.OnDark.copy(alpha = .38f), holdName = entry.category != 100)
                    }
                }
                if (results.google.isNotEmpty() && source == FontSource.All) item(key = "google-divider", span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        HorizontalDivider(Modifier.weight(1f), thickness = 1.dp, color = Am.Caption.copy(alpha = .4f))
                        Text(stringResource(R.string.font_source_google), Modifier.padding(horizontal = 10.dp), color = Am.Caption, fontSize = 12.sp, maxLines = 1)
                        HorizontalDivider(Modifier.weight(1f), thickness = 1.dp, color = Am.Caption.copy(alpha = .4f))
                    }
                }
                items(results.google, key = { "google:" + it.family }, span = { GridItemSpan(maxLineSpan) }) { family ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).border(.5.dp, BrowserLine).clickable { familyChosen(family) }.padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(family.family, color = Am.OnDark, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = TextStyle().withUiFont())
                            CategoryLabels[family.category]?.let { Text(stringResource(it), color = Am.Caption, fontSize = 11.sp, maxLines = 1) }
                        }
                        Box(Modifier.size(34.dp), Alignment.Center) {
                            if (downloading == family.family) CircularProgressIndicator(Modifier.size(18.dp), color = Am.Gold, strokeWidth = 2.dp)
                            else Icon(app.absentmotion.ui.home.HomeIcons.Download, stringResource(R.string.font_downloads_when_chosen), Modifier.size(18.dp), tint = Am.OnDark.copy(alpha = .38f))
                        }
                    }
                }
                if (source == FontSource.Google && !searching) item(key = "google-hint", span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(R.string.font_google_hint), Modifier.fillMaxWidth().padding(16.dp), color = Am.Caption, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }

            }
        }
        Presence(drawer) { Box(Modifier.fillMaxSize().swipeOpens(drawer, !rtl, anywhere = true) { drawer = false }) {
            Box(Modifier.fillMaxSize().presenceScrim(Color.Black.copy(alpha = .6f)).clickable { drawer = false })
            Column(Modifier.presence(fade = false, slideX = -1f).width(280.dp).fillMaxHeight().background(DrawerBg).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
                listOf(2, 1, 3, 4, 5, 110, 100).forEach { category ->
                    Row(Modifier.fillMaxWidth().height(46.dp).clip(DrawerShape).clickable { categories = if (category in categories) categories - category else categories + category }.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(category in categories, null, colors = CheckboxDefaults.colors(checkedColor = Am.Accent, uncheckedColor = Am.Caption, checkmarkColor = Am.OnAccent))
                        Text(stringResource(CategoryLabels.getValue(category)), Modifier.padding(start = 14.dp), color = Am.OnDark, fontSize = 15.sp, maxLines = 1)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BrowserLine)
                DrawerLabel(stringResource(R.string.sorting))
                Row(Modifier.fillMaxWidth().height(44.dp).background(Am.Field, DrawerShape).padding(3.dp)) {
                    SortingLabels.forEach { (option, label) ->
                        val chosen = option == (sorting.takeIf { it in SortingLabels } ?: "Popular")
                        Box(Modifier.weight(1f).fillMaxHeight().clip(DrawerShape).background(if (chosen) Am.Accent else Color.Transparent).clickable { sorting = option }.padding(horizontal = 6.dp), Alignment.Center) {
                            Text(stringResource(label), color = if (chosen) Am.OnAccent else Am.OnDark, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                DrawerLabel(stringResource(R.string.languages))
                Box {
                    Row(Modifier.fillMaxWidth().height(44.dp).clip(DrawerShape).background(Am.Field).clickable { languageMenu = true }.padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(LanguageLabels[language] ?: R.string.all_languages), Modifier.weight(1f), color = Am.OnDark, fontSize = 14.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Icon(ChromeIcons.ChevronDown, null, Modifier.size(20.dp), tint = Am.OnDark)
                    }
                    Presence(languageMenu) {
                        MenuPopup(DropOrRise, { languageMenu = false }) {
                            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                                MenuRow(stringResource(R.string.all_languages), trailing = if (language == 0) PanelIcons.Check else null) { language = 0; languageMenu = false }
                                FontCatalog.languages.keys.map { it to stringResource(LanguageLabels.getValue(it)) }.sortedBy { it.second }.forEach { (id, label) ->
                                    MenuRow(label, trailing = if (language == id) PanelIcons.Check else null) { language = id; languageMenu = false }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 16.dp), color = BrowserLine)
                Row(Modifier.fillMaxWidth().height(44.dp).clip(DrawerShape).background(Am.Button).clickable { dafontOpen = true }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(TextIcons.Cloud, null, Modifier.size(20.dp), tint = Am.OnDark)
                    Text("Download From Dafont", Modifier.padding(start = 10.dp), color = Am.OnDark, fontSize = 14.sp, maxLines = 1)                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().height(44.dp).clip(DrawerShape).background(Am.Button).clickable { importer.launch(arrayOf("*/*")) }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(TextIcons.Import, null, Modifier.size(20.dp), tint = Am.OnDark)
                    Text(stringResource(R.string.import_fonts), Modifier.padding(start = 10.dp), color = Am.OnDark, fontSize = 14.sp, maxLines = 1)
                }
            }
        } }
        if (loading) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)).clickable(interactionSource = null, indication = null) {}, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(color = Am.Gold); Text(stringResource(R.string.loading_font), color = Color.White, fontSize = 16.sp) }
        }
    }
    deleting?.let { entry -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.remove_this_imported_font)) }, text = { Text(entry.name.label) },
        confirmButton = { DialogPill(stringResource(R.string.delete_font)) { library.deleteImported(entry.name.xml); deleting = null; revision++ } },
        dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { deleting = null } }, containerColor = Am.Field, titleContentColor = Am.OnDark, textContentColor = Am.OnDark) }
    error?.let { failure -> AlertDialog(onDismissRequest = { error = null }, title = { Text(stringResource(failure.title)) }, text = { Text(stringResource(failure.body, failure.detail)) }, confirmButton = { DialogPill(stringResource(R.string.ok)) { error = null } }, containerColor = Am.Field, titleContentColor = Am.OnDark, textContentColor = Am.OnDark) }
    if (dafontOpen) DaFontSheet(library, { dafontOpen = false }, { name -> onSelect(name); dafontOpen = false }, { revision++ })
}

private val DrawerShape = RoundedCornerShape(8.dp)

@Composable
private fun DrawerLabel(text: String) {
    Text(text, Modifier.padding(start = 2.dp, bottom = 8.dp), color = Am.Caption, fontSize = 12.sp, maxLines = 1)
}

private class FontError(@StringRes val title: Int, @StringRes val body: Int, val detail: String = "")

private val FontReasons = mapOf(
    FontProblem.NotFont to R.string.font_reason_not_font, FontProblem.Unsupported to R.string.font_reason_unsupported,
    FontProblem.TooLarge to R.string.font_reason_too_large, FontProblem.AlreadyImported to R.string.font_reason_duplicate,
    FontProblem.Corrupted to R.string.font_reason_corrupted, FontProblem.Unreadable to R.string.font_reason_unreadable,
    FontProblem.NoFonts to R.string.font_reason_zip_empty, FontProblem.ZipTooBig to R.string.font_reason_zip_too_big,
)

private val AllCategories = setOf(1, 2, 3, 4, 5, 100, 110)
private val TitledLanguages = setOf(22, 12, 16, 7, 1, 31, 20, 17)

private val CategoryLabels = mapOf(
    1 to R.string.font_category_sans_serif, 2 to R.string.font_category_serif, 3 to R.string.font_category_display,
    4 to R.string.font_category_handwriting, 5 to R.string.font_category_monospace, 110 to R.string.font_favorite, 100 to R.string.font_imported,
)

private val SourceLabels = mapOf(FontSource.All to R.string.font_source_all, FontSource.Imported to R.string.font_imported, FontSource.App to R.string.font_source_app,
    FontSource.Device to R.string.font_source_device, FontSource.Google to R.string.font_source_google)

private val SortingLabels = linkedMapOf("Popular" to R.string.font_sort_popular, "Alphabetical" to R.string.font_sort_alphabetical)

private val LanguageLabels = mapOf(
    1 to R.string.font_language_arabic, 3 to R.string.font_language_bengali, 5 to R.string.font_language_chinese_simplified,
    6 to R.string.font_language_chinese_traditional, 7 to R.string.font_language_cyrillic, 8 to R.string.font_language_cyrillic_extended,
    9 to R.string.font_language_devanagari, 12 to R.string.font_language_greek, 13 to R.string.font_language_greek_extended,
    16 to R.string.font_language_hebrew, 17 to R.string.font_language_japanese, 20 to R.string.font_language_korean,
    22 to R.string.font_language_latin, 23 to R.string.font_language_latin_extended, 31 to R.string.font_language_thai,
    33 to R.string.font_language_vietnamese,
)

@Composable
internal fun FontIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = Am.OnDark, onClick: () -> Unit) {
    Box(modifier.size(42.dp).tutorialGuard().clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(24.dp), tint = tint)
        HoldName(label)
    }
}

private enum class DaFontStage { Downloading, Extracting, Done }

private val DaFontScreenBg = Color(0xFF101116)
private val DaFontCardBg = Color(0xFF1B1D24)
private val DaFontFieldBg = Color(0xFF1D1F27)
private val DaFontBorder = Color(0xFF2B2E38)
private val DaFontEmerald = Color(0xFF10B981)

@Composable
internal fun DaFontSheet(library: FontLibrary, onClose: () -> Unit, onSelect: (String) -> Unit, onImported: () -> Unit = {}) {
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Top") }
    var alphaOpen by remember { mutableStateOf(false) }
    var selectedLetter by remember { mutableStateOf<String?>(null) }
    var fonts by remember { mutableStateOf(emptyList<DaFont>()) }
    var currentPage by remember { mutableIntStateOf(1) }
    var hasMorePages by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var loadMoreError by remember { mutableStateOf(false) }
    var requestGeneration by remember { mutableIntStateOf(0) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    val stages = remember { mutableStateMapOf<String, DaFontStage>() }
    val importedMap = remember { mutableStateMapOf<String, String>() }
    val downloads by library.revision.collectAsState()
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val categories = remember {
        listOf(
            "Top",
            "New",
            "Sans Serif",
            "Serif",
            "Handwritten",
            "Calligraphy",
            "Brush",
            "Script",
            "Graffiti",
            "Gothic",
            "Techno / Sci-Fi",
            "Retro",
            "Horror",
            "Cartoon",
            "Comic",
            "Modern",
            "Distorted / Eroded",
            "Pixel / Bitmap",
            "Decorative",
        )
    }
    val letters = remember { ('A'..'Z').map { it.toString() } + "#" }

    fun loadFirstPage() {
        val gen = ++requestGeneration
        scope.launch {
            loading = true
            loadingMore = false
            error = false
            loadMoreError = false
            hasMorePages = false
            currentPage = 1
            val result = DaFonts.fetchPage(query, category, page = 1, letter = selectedLetter)
            if (gen != requestGeneration) return@launch
            if (result.failed) {
                error = true
                fonts = emptyList()
            } else {
                fonts = result.fonts
                hasMorePages = result.hasMorePages
                currentPage = 1
            }
            loading = false
            if (fonts.isNotEmpty()) gridState.scrollToItem(0)
        }
    }

    fun loadNextPage() {
        if (loading || loadingMore || !hasMorePages) return
        val gen = requestGeneration
        val nextPage = currentPage + 1
        scope.launch {
            loadingMore = true
            loadMoreError = false
            val result = DaFonts.fetchPage(query, category, page = nextPage, letter = selectedLetter)
            if (gen != requestGeneration) return@launch
            if (result.failed) {
                loadMoreError = true
            } else {
                val seen = fonts.mapTo(HashSet()) { it.slug.ifBlank { it.downloadUrl } }
                val fresh = result.fonts.filter { seen.add(it.slug.ifBlank { it.downloadUrl }) }
                fonts = fonts + fresh
                currentPage = nextPage
                hasMorePages = result.hasMorePages && fresh.isNotEmpty()
            }
            loadingMore = false
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = gridState.layoutInfo
            val total = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 6
        }
    }

    LaunchedEffect(Unit) { loadFirstPage() }
    LaunchedEffect(shouldLoadMore, hasMorePages, loading, loadingMore, loadMoreError) {
        if (shouldLoadMore && hasMorePages && !loading && !loadingMore && !loadMoreError) {
            loadNextPage()
        }
    }

    val importedList = remember(downloads, stages.size) { library.importedFonts() }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler(onBack = onClose)
        Column(Modifier.fillMaxSize().background(DaFontScreenBg).systemBarsPadding()) {
            // Header: top-left close button + centered bold title & muted subtitle
            Row(
                Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(app.absentmotion.ui.home.HomeIcons.Close, stringResource(R.string.action_close), Modifier.size(22.dp), tint = Color.White)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Dafont Fonts",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Text(
                        "Powered By Dafont.com",
                        color = Am.Caption,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.size(48.dp))
            }

            // Rounded dark Search Dafont input + emerald-green submit button
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .height(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(DaFontFieldBg)
                    .border(1.dp, DaFontBorder, RoundedCornerShape(12.dp))
                    .padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    cursorBrush = SolidColor(DaFontEmerald),
                    textStyle = TextStyle(color = Color.White, fontSize = 14.sp).withUiFont(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        selectedLetter = null
                        loadFirstPage()
                    }),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text("Search Dafont", color = Am.Caption, fontSize = 14.sp)
                        inner()
                    },
                )
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(32.dp).clickable { query = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(app.absentmotion.ui.home.HomeIcons.ClearCircle, null, Modifier.size(16.dp), tint = Am.Caption)
                    }
                }
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(DaFontEmerald)
                        .clickable {
                            keyboard?.hide()
                            selectedLetter = null
                            loadFirstPage()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("→", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Horizontal scrollable category pills + A-Z filter toggle
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val alphaSelected = alphaOpen || (selectedLetter != null && query.isBlank())
                Box(
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (alphaSelected) DaFontEmerald else DaFontFieldBg)
                        .border(1.dp, if (alphaSelected) DaFontEmerald else DaFontBorder, RoundedCornerShape(18.dp))
                        .clickable {
                            if (!alphaOpen) {
                                alphaOpen = true
                                if (selectedLetter == null) {
                                    selectedLetter = "A"
                                    query = ""
                                    loadFirstPage()
                                }
                            } else {
                                alphaOpen = false
                                if (selectedLetter != null) {
                                    selectedLetter = null
                                    loadFirstPage()
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "A–Z",
                        color = if (alphaSelected) Color.White else Am.OnDarkDim,
                        fontSize = 13.sp,
                        fontWeight = if (alphaSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
                categories.forEach { chip ->
                    val selected = chip == category && selectedLetter == null && query.isBlank()
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (selected) DaFontEmerald else DaFontFieldBg)
                            .border(1.dp, if (selected) DaFontEmerald else DaFontBorder, RoundedCornerShape(18.dp))
                            .clickable {
                                category = chip
                                selectedLetter = null
                                alphaOpen = false
                                query = ""
                                loadFirstPage()
                            }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            chip,
                            color = if (selected) Color.White else Am.OnDarkDim,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (alphaOpen) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    letters.forEach { letter ->
                        val active = selectedLetter == letter && query.isBlank()
                        Box(
                            Modifier
                                .defaultMinSize(minWidth = 30.dp, minHeight = 28.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) DaFontEmerald else DaFontFieldBg)
                                .border(1.dp, if (active) DaFontEmerald else DaFontBorder, RoundedCornerShape(8.dp))
                                .clickable {
                                    selectedLetter = letter
                                    query = ""
                                    loadFirstPage()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                letter,
                                color = if (active) Color.White else Am.OnDarkDim,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            downloadError?.let { err ->
                Text(
                    err,
                    color = Am.Warning,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            when {
                loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = DaFontEmerald)
                }
                error -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Could not reach Dafont.com", color = Am.Caption, fontSize = 14.sp)
                        Spacer(Modifier.height(10.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(DaFontEmerald)
                                .clickable { loadFirstPage() }
                                .padding(horizontal = 18.dp, vertical = 9.dp),
                        ) {
                            Text("Retry", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                fonts.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No fonts found", color = Am.Caption, fontSize = 14.sp)
                        Spacer(Modifier.height(10.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(DaFontEmerald)
                                .clickable { loadFirstPage() }
                                .padding(horizontal = 18.dp, vertical = 9.dp),
                        ) {
                            Text("Retry", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(300.dp),
                    state = gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(fonts, key = { it.slug.ifBlank { it.downloadUrl } }) { font ->
                        val matchedImported = importedMap[font.downloadUrl]?.let { xml -> FontName.parse(xml) }
                            ?: importedList.firstOrNull {
                                it.label.equals(font.name, ignoreCase = true) ||
                                    it.label.startsWith(font.name + "-", ignoreCase = true) ||
                                    it.label.startsWith(font.name + " ", ignoreCase = true)
                            }
                        val stage = stages[font.downloadUrl] ?: if (matchedImported != null) DaFontStage.Done else null
                        DaFontCard(
                            font = font,
                            library = library,
                            importedXml = matchedImported?.xml,
                            stage = stage,
                            onCardClick = {
                                if (matchedImported != null) onSelect(matchedImported.xml)
                            },
                            onDownload = {
                                if (stage == DaFontStage.Downloading || stage == DaFontStage.Extracting) return@DaFontCard
                                if (matchedImported != null) {
                                    onSelect(matchedImported.xml)
                                    return@DaFontCard
                                }
                                scope.launch {
                                    stages[font.downloadUrl] = DaFontStage.Downloading
                                    downloadError = null
                                    try {
                                        val temp = library.downloadDaFontZip(font.downloadUrl)
                                        if (temp == null) {
                                            downloadError = "Download failed for ${font.name}"
                                            stages.remove(font.downloadUrl)
                                            return@launch
                                        }
                                        stages[font.downloadUrl] = DaFontStage.Extracting
                                        val result = try {
                                            val bytes = withContext(Dispatchers.IO) { temp.readBytes() }
                                            library.importZipBytes(bytes, "${font.name}.zip")
                                        } finally {
                                            temp.delete()
                                        }
                                        val importedFont = result.fonts.firstOrNull()
                                            ?: result.failures.firstOrNull { it.second == FontProblem.AlreadyImported }
                                                ?.let { (filename, _) -> FontName("imported", filename) }
                                        if (importedFont != null) {
                                            importedMap[font.downloadUrl] = importedFont.xml
                                            stages[font.downloadUrl] = DaFontStage.Done
                                            onImported()
                                        } else {
                                            downloadError = "Could not extract font from ${font.name}"
                                            stages.remove(font.downloadUrl)
                                        }
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        stages.remove(font.downloadUrl)
                                        throw e
                                    } catch (_: Exception) {
                                        downloadError = "Could not install ${font.name}"
                                        stages.remove(font.downloadUrl)
                                    }
                                }
                            },
                        )
                    }
                    if (loadingMore || loadMoreError) {
                        item(key = "dafont-footer", span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (loadingMore) {
                                    CircularProgressIndicator(
                                        Modifier.size(24.dp),
                                        color = DaFontEmerald,
                                        strokeWidth = 2.5.dp,
                                    )
                                } else {
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(DaFontEmerald)
                                            .clickable { loadNextPage() }
                                            .padding(horizontal = 18.dp, vertical = 9.dp),
                                    ) {
                                        Text(
                                            "Load More Fonts",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DaFontCard(
    font: DaFont,
    library: FontLibrary,
    importedXml: String?,
    stage: DaFontStage?,
    onCardClick: () -> Unit,
    onDownload: () -> Unit,
) {
    val previewBitmap by produceState<ImageBitmap?>(null, font.previewUrl) {
        value = if (font.previewUrl.isNullOrBlank()) null else {
            val bytes = DaFonts.fetchPreviewBytes(font.previewUrl)
            if (bytes != null) {
                withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                }
            } else null
        }
    }
    val fallbackFamily = importedXml?.let { rememberFontFamily(library, it, download = false) }
    val busy = stage == DaFontStage.Downloading || stage == DaFontStage.Extracting
    val done = stage == DaFontStage.Done
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(DaFontCardBg)
            .border(1.dp, DaFontBorder, RoundedCornerShape(12.dp))
            .clickable(enabled = importedXml != null, onClick = onCardClick),
    ) {
        // White rounded preview banner (#FFFFFF, ~72dp height)
        Box(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                .padding(start = 8.dp, end = 8.dp, top = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = previewBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = font.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    font.name,
                    color = Color(0xFF15161B),
                    fontSize = 24.sp,
                    fontFamily = fallbackFamily,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    font.name,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = when (stage) {
                    DaFontStage.Downloading -> "Downloading…"
                    DaFontStage.Extracting -> "Extracting…"
                    DaFontStage.Done -> "${font.license} • Tap to apply"
                    null -> font.license
                }
                Text(
                    sub,
                    color = if (done) DaFontEmerald else Am.Caption,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (done) DaFontEmerald.copy(alpha = 0.22f) else DaFontEmerald)
                    .then(if (done) Modifier.border(1.dp, DaFontEmerald, RoundedCornerShape(10.dp)) else Modifier)
                    .clickable(enabled = !busy, onClick = onDownload),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    done -> Icon(PanelIcons.Check, "Downloaded", Modifier.size(20.dp), tint = DaFontEmerald)
                    else -> Icon(app.absentmotion.ui.home.HomeIcons.ArrowDown, "Download", Modifier.size(20.dp), tint = Color.White)
                }
            }
        }
    }
}

@Composable
internal fun rememberFontFamily(library: FontLibrary, name: String, download: Boolean = true): FontFamily? {
    val downloads by library.revision.collectAsState()
    return produceState(library.cachedTypeface(name)?.let { FontFamily(it) }, name, downloads) {
        if (download) library.resolve(name)
        value = withContext(Dispatchers.IO) { if (library.renderFile(name) != null) app.absentmotion.platform.fontFamily(library, name) else null }
    }.value
}

@Composable
internal fun FontPreview(library: FontLibrary, name: String, content: String, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Text(content, fontFamily = rememberFontFamily(library, name, download = false), color = Am.OnDark, fontSize = 20.sp, maxLines = 1, softWrap = false,
            style = TextStyle(platformStyle = app.absentmotion.platform.fontPreviewStyle(), textDirection = androidx.compose.ui.text.style.TextDirection.Content))
    }
}
