package app.absentmotion.effects

import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import app.absentmotion.R
import app.absentmotion.i18n.currentLanguage
import app.absentmotion.platform.Context
import app.absentmotion.ui.editor.matchesSearch
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipInputStream

private val normalizedTitleCache = java.util.concurrent.ConcurrentHashMap<String, String>()

internal fun normalizeEffectTitle(name: String): String = normalizedTitleCache.getOrPut(name) {
    val stripped = name.trim().replace(Regex("\\s*\\(nova\\)\\s*$", RegexOption.IGNORE_CASE), "")
    val normalized = Normalizer.normalize(stripped, Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase(Locale.US)
    val ascii = normalized.replace(Regex("[^a-z0-9]+"), "")
    ascii.ifEmpty { normalized.replace(Regex("[\\s\\p{Punct}]+"), "") }
}

val EffectCategories: List<Pair<String, String>> = EffectCatalog.Categories.toList() + (if (app.absentmotion.platform.PlatformFeatures.ai) listOf("ai" to "AI") else emptyList())

data class EffectCatalog(
    val definitions: List<EffectDefinition> = emptyList(),
    val message: String? = null,
    private val open: ((String) -> InputStream)? = null,
    val newest: Set<String> = emptySet(),
    val categoryNames: Map<String, String> = emptyMap(),
    private val addedPictures: Map<String, java.io.File> = emptyMap(),
    private val shownAddedEffects: Set<String> = emptySet(),
    internal val shownAddedCreators: Set<String> = emptySet(),
) {
    fun find(id: String): EffectDefinition? = definitions.firstOrNull { it.id == id }

    fun isNew(effect: EffectDefinition): Boolean = effect.since in newest

    private val tiles: List<EffectDefinition> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        definitions + definitions.flatMap { it.shortcutTiles() }
    }
    private val listedCache = java.util.concurrent.ConcurrentHashMap<Pair<String?, String?>, List<EffectDefinition>>()

    private fun isBrowserVisible(effect: EffectDefinition): Boolean =
        !effect.id.startsWith("afterz.") && effect.category != "amz"

    fun listed(category: String? = null): List<EffectDefinition> = tiles.filter {
        isBrowserVisible(it) &&
        when {
            category == null -> true
            category == AddedEffectCategory -> it.isAdded
            it.isAdded -> category == it.category && isShownInCategory(it)
            else -> it.category == category || category in it.alsoIn || (category == "new" && isNew(it))
        }
    }

    fun suites(): List<String> = Suites.filter { s -> listed(s, null).isNotEmpty() }

    fun listed(suite: String?, category: String?): List<EffectDefinition> = listedCache.getOrPut(suite to category) {
        val filtered = tiles.filter {
            isBrowserVisible(it) &&
            !it.isAdded &&
                (suite == null || it.resolvedSuite == suite) &&
                (category == null || it.category == category || category in it.alsoIn)
        }
        deduplicateEffects(filtered)
    }

    private fun deduplicateEffects(items: List<EffectDefinition>): List<EffectDefinition> =
        items.sortedWith(
            compareBy<EffectDefinition>(
                { if (it.available) 0 else 1 },
                { if (it.key.startsWith("legacy-")) 1 else 0 },
                { if (it.id.startsWith("afterz.")) 1 else 0 },
                { if (it.shortcut == null) 0 else 1 },
            ),
        ).distinctBy { it.resolvedSuite to normalizeEffectTitle(it.name) }

    internal fun isShownInCategory(effect: EffectDefinition) = effect.category != null && effect.id in shownAddedEffects

    internal fun placeAddedEffect(store: AddedEffectStore, id: String, show: Boolean): EffectCatalog {
        if (show && find(id)?.let { it.isAdded && it.category in Categories } != true) return this
        return savePlacement(store, if (show) shownAddedEffects + id else shownAddedEffects - id, shownAddedCreators)
    }

    internal fun placeAddedCreator(store: AddedEffectStore, slug: String, show: Boolean): EffectCatalog {
        if (show && definitions.none { it.isAdded && it.addedCreator == slug }) return this
        return savePlacement(store, shownAddedEffects, if (show) shownAddedCreators + slug else shownAddedCreators - slug)
    }

    internal fun clearAddedPlacement(store: AddedEffectStore, effect: EffectDefinition): EffectCatalog {
        val creators = if (definitions.any { it.isAdded && it.addedCreator == effect.addedCreator }) {
            shownAddedCreators
        } else shownAddedCreators - effect.addedCreator
        return savePlacement(store, shownAddedEffects - effect.id, creators)
    }

    private fun savePlacement(store: AddedEffectStore, effects: Set<String>, creators: Set<String>): EffectCatalog {
        if (effects == shownAddedEffects && creators == shownAddedCreators) return this
        store.savePlacement(effects, creators)
        return copy(shownAddedEffects = effects, shownAddedCreators = creators)
    }

    fun search(query: String): List<EffectDefinition> {
        val all = tiles.filter { isBrowserVisible(it) }
        val byName = all.filter { e -> matchesSearch(query, e.name) || e.aliases.any { matchesSearch(query, it) } }
            .sortedWith(
                compareBy<EffectDefinition>(
                    { e -> (e.aliases + e.name).minOf { searchRank(query, it) } },
                    { if (it.key.startsWith("legacy-")) 1 else 0 },
                    { it.name.lowercase() },
                ),
            )
        val rest = all.filter { it !in byName && matchesSearch(query, it.name, it.description, *it.aliases.toTypedArray()) }
            .sortedWith(
                compareBy<EffectDefinition>(
                    { if (it.key.startsWith("legacy-")) 1 else 0 },
                    { it.name.lowercase() },
                ),
            )
        return (byName + rest).distinctBy { it.resolvedSuite to normalizeEffectTitle(it.name) }
    }

    val categories: List<Pair<String, String>> get() =
        ((if (definitions.any(::isNew)) listOf("new" to "New") else emptyList()) +
            EffectCategories.filter { (k, _) ->
                k == "ai" || definitions.any { !it.isAdded && isBrowserVisible(it) && (it.category == k || k in it.alsoIn) }
            }).map { (k, v) -> k to (categoryNames[k] ?: v) }

    internal fun withAdded(store: AddedEffectStore): EffectCatalog {
        val pictures = mutableMapOf<String, java.io.File>()
        val added = store.definitions().map { effect ->
            fun path(file: java.io.File, extension: String) = file.takeIf { it.isFile }?.let {
                "added/${effect.key}/${java.util.UUID.randomUUID()}.$extension".also { path -> pictures[path] = it }
            }
            effect.copy(addedPicture = path(store.picture(effect.key), "webp"), addedHero = path(store.hero(effect.key), "hero.webp"))
        }
        return copy(definitions = definitions.filterNot { it.isAdded } + added, addedPictures = pictures,
            shownAddedEffects = store.shownEffects, shownAddedCreators = store.shownCreators)
    }

    fun bytes(path: String?): ByteArray? = path?.let { p -> runCatching { (addedPictures[p]?.inputStream() ?: open?.invoke(p))?.use { it.readBytes() } }.getOrNull() }

    fun hasBytes(path: String?): Boolean = path != null && (addedPictures.containsKey(path) || runCatching {
        open?.invoke(path)?.use { true } ?: false
    }.getOrDefault(false))

    fun drawable(path: String?): Drawable? = bytes(path)?.let { bytes ->
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeDrawable(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)))
            else android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { android.graphics.drawable.BitmapDrawable(null, it) }
        }.getOrNull()
    } ?: run {
        val key = path?.substringAfterLast('/')?.substringBeforeLast('.')
        val def = key?.let { k -> definitions.firstOrNull { it.key == k } }
        proceduralEffectThumbnail(path, def?.displayCategory, def?.resolvedSuite, def?.name)
    }

    fun loadInto(load: (String) -> String): EffectCatalog {
        val status = definitions.associate { it.id to load(it.runtimeXml()).substringBefore('\n') }
        return copy(definitions = definitions.map { it.copy(status = status.getValue(it.id)) })
    }

    fun withRuntimeStatusFrom(previous: EffectCatalog): EffectCatalog {
        if (message != null && previous.definitions.isNotEmpty()) return previous
        val status = previous.definitions.associate { it.id to it.status }
        return copy(definitions = definitions.filterNot { it.isAdded }.map { it.copy(status = status[it.id] ?: it.status) } +
            previous.definitions.filter { it.isAdded }, addedPictures = previous.addedPictures,
            shownAddedEffects = previous.shownAddedEffects, shownAddedCreators = previous.shownAddedCreators)
    }

    companion object {
        val Categories = linkedMapOf(
            "color" to "Color & Light",
            "blur" to "Blur",
            "distort" to "Distortion",
            "stylize" to "Stylize",
            "keying" to "Keying & Cutout",
            "procedural" to "Procedural",
            "repeat" to "Repeat",
            "3d" to "3D",
            "text" to "Text",
            "mbl" to "Magic Bullet Looks",
            "time" to "Time",
            "transform" to "Transform",
            "drawing" to "Drawing",
            "opacity" to "Opacity",
            "transition" to "Transition",
            "capcut" to "CapCut",
            "generate" to "Generate",
            "glow" to "Light",
            "glitch" to "Video",
        )

        val Suites = listOf(
            "Nova",
            "After Effects",
            "Alight Motion",
            "Node Video",
            "Blurr",
            "Ultra Motion",
            "Gold Motion",
            "Boris FX",
            "Red Giant",
        )

        fun read(context: Context): EffectCatalog {
            val tag = currentLanguage(context).tag
            app.absentmotion.i18n.LanguagePacks.prepare(context, tag)
            return parse(tag) { app.absentmotion.i18n.LanguagePacks.open(context, tag, "effects/$it") }
                .let { if (it.message != null) it.copy(message = context.getString(R.string.effects_not_loaded)) else it }
                .withAfterZ { app.absentmotion.i18n.LanguagePacks.open(context, tag, it) }
                .withAdded(AddedEffectStore(context))
        }

        fun parse(language: String = "en", open: (String) -> InputStream): EffectCatalog = runCatching {
            fun text(path: String) = open(path).bufferedReader().use { it.readText() }
            val keys = JSONArray(text("index.json"))
            val definitions = List(keys.length()) { keys.getString(it) }.mapNotNull { key ->
                runCatching { EffectDefinition.parse(JSONObject(text("$key.json"))) }.getOrNull()
            }
            val releases = runCatching { JSONArray(text("releases.json")).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
            val catalog = EffectCatalog(definitions, open = open, newest = newestLine(releases + definitions.mapNotNull { it.since }))
            if (language == "en") catalog else runCatching { catalog.translated(JSONObject(text("i18n/$language.json"))) }.getOrDefault(catalog)
        }.getOrElse { EffectCatalog(message = "The effects could not be loaded") }
    }
}

fun EffectCatalog.translated(json: JSONObject): EffectCatalog {
    val effects = json.optJSONObject("effects") ?: JSONObject()
    val names = json.optJSONObject("categories")
    return copy(
        categoryNames = names?.keys()?.asSequence()?.associateWith { names.getString(it) }.orEmpty(),
        definitions = definitions.map { d -> effects.optJSONObject(d.key)?.let(d::translated) ?: d },
    )
}

private fun EffectDefinition.translated(json: JSONObject): EffectDefinition {
    val params = json.optJSONObject("params") ?: JSONObject()
    val presetNames = json.optJSONObject("presets") ?: JSONObject()
    return copy(
        name = json.optString("name").ifBlank { name },
        description = json.optString("description").ifBlank { description },
        aliases = (json.optJSONArray("aliases")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty() + aliases + name).filter { it.isNotBlank() }.distinct(),
        params = this.params.map { p ->
            val t = params.optJSONObject(p.id) ?: return@map p
            val options = t.optJSONArray("options")?.let { a -> List(a.length()) { a.optString(it) } }
            p.copy(
                label = t.optString("label").ifBlank { p.label },
                options = if (options != null && options.size == p.options.size && options.none { it.isBlank() }) options else p.options,
            )
        },
        presets = presets.map { it.copy(name = presetNames.optString(it.slug).ifBlank { it.name }) },
        shortcuts = shortcuts.map { s ->
            json.optJSONObject("shortcuts")?.optJSONObject(s.key)?.let { t ->
                s.copy(name = t.optString("name").ifBlank { s.name }, description = t.optString("description").ifBlank { s.description })
            } ?: s
        },
    )
}

internal fun searchRank(query: String, name: String): Int {
    val q = query.trim().lowercase()
    val n = name.trim().lowercase()
    return when {
        q.isEmpty() -> 3
        n == q -> 0
        n.startsWith(q) -> 1
        n.split(' ', '-', '/', '(').any { it.startsWith(q) } -> 2
        else -> 3
    }
}

internal fun newestLine(versions: List<String>): Set<String> {
    fun line(version: String) = version.split('.').let { (it.getOrNull(0)?.toIntOrNull() ?: -1) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
    val top = versions.map(::line).maxWithOrNull(compareBy({ it.first }, { it.second })) ?: return emptySet()
    return versions.filterTo(HashSet()) { line(it) == top }
}

private fun EffectCatalog.withAfterZ(open: (String) -> InputStream): EffectCatalog {
    val loaded = readAfterZPack(open)
    if (loaded.isEmpty()) return this
    val seen = definitions.mapTo(HashSet()) { it.id }
    val fresh = loaded.filter { seen.add(it.id) }
    return if (fresh.isEmpty()) this else copy(definitions = definitions + fresh)
}

private fun readAfterZPack(open: (String) -> InputStream): List<EffectDefinition> {
    val out = mutableListOf<EffectDefinition>()
    val stream = runCatching { open("afterz-pack.zip") }.getOrNull()
        ?: runCatching { open("afterz/afterz-pack.zip") }.getOrNull()
        ?: runCatching { open("effects/afterz-pack.zip") }.getOrNull()
        ?: return emptyList()
    runCatching {
        stream.use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith(".json", ignoreCase = true)) {
                        val text = zip.readBytes().toString(Charsets.UTF_8)
                        runCatching { parseAfterZ(JSONObject(text)) }.getOrNull()?.let(out::add)
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }
    }
    return out.sortedBy { it.name.lowercase(Locale.US) }
}

private fun parseAfterZ(json: JSONObject): EffectDefinition? {
    val key = json.optString("id").takeIf { it.isNotBlank() } ?: return null
    val runtimeId = json.optString("runtimeId").takeIf { it.isNotBlank() } ?: "afterz.$key"
    val sourceId = json.optString("sourceId").takeIf { it.isNotBlank() }
    val name = json.optString("name").ifBlank { key }
    val description = json.optString("description")
    val rawCat = json.optString("category").lowercase(Locale.US).removePrefix("amz-")
    val mappedCat = if (rawCat in EffectCatalog.Categories) rawCat else "stylize"

    val stagesArray = json.optJSONArray("stages")
    val stages = if (stagesArray != null && stagesArray.length() > 0) {
        List(stagesArray.length()) { i ->
            val s = stagesArray.getJSONObject(i)
            val ds = s.optDouble("downsample", 1.0).toFloat()
            EffectStage(
                target = s.optString("target", ""),
                downsample = if (ds.isFinite() && ds > 0f) ds else 1f,
                sksl = s.optString("sksl", ""),
            )
        }.filter { it.sksl.isNotBlank() }
    } else emptyList()

    val sksl = if (json.isNull("sksl")) null else json.optString("sksl").takeIf { it.isNotBlank() && it != "null" }
    if (stages.isEmpty() && sksl == null) return null

    val iterations = if (json.isNull("iterations")) null
    else json.opt("iterations")?.toString()?.takeIf { it.isNotBlank() && it != "null" }

    val paramsArray = json.optJSONArray("params") ?: JSONArray()
    val params = (0 until paramsArray.length()).mapNotNull { i ->
        parseAfterZParam(paramsArray.getJSONObject(i))
    }

    val aliases = buildList {
        add("AMZ")
        add("AfterZ")
        if (sourceId != null) add(sourceId)
        val extra = json.optJSONArray("aliases")
        if (extra != null) {
            for (i in 0 until extra.length()) {
                val a = extra.optString(i)
                if (a.isNotBlank()) add(a)
            }
        }
    }.distinct()

    return EffectDefinition(
        id = runtimeId,
        key = key,
        name = name,
        category = "amz",
        description = description,
        params = params,
        sksl = if (stages.isEmpty()) sksl else null,
        native = false,
        page = name.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), ""),
        alsoIn = listOf(mappedCat),
        aliases = aliases,
        stages = stages,
        iterations = iterations,
    )
}

private fun parseAfterZParam(json: JSONObject): EffectParam? {
    val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
    val label = json.optString("label").ifBlank { id }
    val shaderId = json.optString("shaderId").takeIf { it.isNotBlank() }
    val rawType = json.optString("type").lowercase(Locale.US)
    val kind = when (rawType) {
        "point", "vec2" -> "point"
        "color" -> "color"
        "switch", "bool", "boolean" -> "switch"
        "angle" -> "angle"
        "choice", "enum", "select" -> "choice"
        "text", "string" -> "text"
        else -> "float"
    }
    val rawDefault = json.opt("default")
    val section = json.optString("section").takeIf { it.isNotBlank() }

    if (kind == "choice") {
        val optArr = json.optJSONArray("options")
        val options = if (optArr != null) List(optArr.length()) { optArr.optString(it) } else emptyList()
        if (options.isNotEmpty()) {
            val idx = ((rawDefault as? Number)?.toInt() ?: 0).coerceIn(0, options.size - 1)
            return EffectParam(
                id = id,
                label = label,
                kind = "choice",
                default = EffectParam.format(id, "choice", idx),
                min = 0f,
                max = (options.size - 1).toFloat(),
                step = 1f,
                options = options,
                section = section,
                shaderId = shaderId,
            )
        }
    }

    val finalKind = if (kind == "choice") "float" else kind
    var numericDefault: Float? = null
    val formattedDefault = when (finalKind) {
        "point" -> {
            val arr = rawDefault as? JSONArray
            val x = arr?.optDouble(0, 0.0)?.toFloat()?.takeIf { it.isFinite() } ?: 0f
            val y = arr?.optDouble(1, 0.0)?.toFloat()?.takeIf { it.isFinite() } ?: 0f
            EffectParam.format(id, "point", JSONArray().put(x.toDouble()).put(y.toDouble()))
        }
        "color" -> {
            val hex = (rawDefault as? String)?.trim()?.lowercase(Locale.US) ?: "#ffffffff"
            when {
                Regex("#[0-9a-f]{8}").matches(hex) -> hex
                Regex("#[0-9a-f]{6}").matches(hex) -> "#ff" + hex.drop(1)
                else -> "#ffffffff"
            }
        }
        "switch" -> (rawDefault == true || (rawDefault as? Number)?.toInt() == 1 || rawDefault?.toString() == "true").toString()
        "text" -> rawDefault?.toString() ?: ""
        else -> {
            val num = (rawDefault as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: 0f
            numericDefault = num
            EffectParam.format(id, finalKind, num)
        }
    }

    val rawMin = json.optDouble("min", -10000.0).toFloat().takeIf { it.isFinite() } ?: -10000f
    val rawMax = json.optDouble("max", 10000.0).toFloat().takeIf { it.isFinite() } ?: 10000f
    val min = numericDefault?.let { minOf(rawMin, rawMax, it) } ?: minOf(rawMin, rawMax)
    val max = numericDefault?.let { maxOf(rawMin, rawMax, it) } ?: maxOf(rawMin, rawMax)
    val defaultStep = if (rawType == "int" || rawType == "integer") 1.0 else 0.01
    val step = json.optDouble("step", defaultStep).toFloat().takeIf { it.isFinite() && it > 0f } ?: 0.01f

    return EffectParam(
        id = id,
        label = label,
        kind = finalKind,
        default = formattedDefault,
        min = min,
        max = max,
        step = step,
        percent = json.optBoolean("percent"),
        pixels = json.optBoolean("pixels"),
        unit = json.optString("unit"),
        section = section,
        shaderId = shaderId,
    )
}
