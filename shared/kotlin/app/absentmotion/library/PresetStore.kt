package app.absentmotion.library

import app.absentmotion.editor.applyPreset
import app.absentmotion.editor.imageLayer
import app.absentmotion.editor.videoLayer
import app.absentmotion.engine.EngineThread
import app.absentmotion.media.imageDeclaration
import app.absentmotion.platform.Context
import app.absentmotion.platform.Uri
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.storedMediaUris
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

data class SavedPreset(val id: String, val scene: Scene) {
    val title: String get() = scene.title
    val category: String get() = scene.node["category"]?.takeIf { it.isNotBlank() } ?: when {
        id == "builtin.pro-sharp-glow-cc" -> "Color & CC"
        id.startsWith("builtin.shake-") -> "Shake & Zoom"
        else -> "Custom"
    }
    val layer: Layer? get() = scene.layers.firstOrNull()
    val ownLook: Boolean get() = layer?.let { it.kind != "audio" && it.node.storedMediaUris().isEmpty() } == true
    val pictureIndex: Int get() = Math.floorMod(id.hashCode(), PresetPictures.size)

    val placeholder: PresetPlaceholder get() {
        val tag = scene.node.child("placeholder")
        tag?.get("asset")?.let(PresetPictures::indexOf)?.takeIf { it >= 0 }?.let { return PresetPlaceholder.Picture(it) }
        (tag?.get("fillVideo") ?: tag?.get("fillImage"))?.let { uri -> scene.media(uri)?.let { return PresetPlaceholder.Media(it) } }
        return if (ownLook) PresetPlaceholder.Own else PresetPlaceholder.Picture(pictureIndex)
    }
}

sealed interface PresetPlaceholder {
    data object Own : PresetPlaceholder
    data class Picture(val index: Int) : PresetPlaceholder
    data class Media(val media: MediaDeclaration) : PresetPlaceholder
}

val PresetPictures = listOf(
    "tutorial/picture.jpg", "tutorial/picture2.jpg", "presets/placeholders/hills.webp",
    "presets/placeholders/city.webp", "presets/placeholders/shapes.webp", "presets/placeholders/ocean.webp",
)

fun placeholderScene(preset: SavedPreset, media: MediaDeclaration?): Scene? {
    val layer = preset.layer ?: return null
    val node = preset.scene.node
    val base = Scene(node.copy(children = node.children.filter { it.name !in Scene.LAYER_TAGS && it.name != "media" && it.name != "placeholder" }))
    if (media == null) return if (preset.ownLook) base.add(layer) else null
    val frame = base.frameAt(layer.startTime)
    val made = (if (media.duration > 0) base.videoLayer(media, frame) else base.imageLayer(media, frame, 1)) ?: return null
    val timed = made.copy(node = made.node.with("id", "${layer.id}").with("startTime", "${layer.startTime}").with("endTime", "${layer.endTime}"))
    return base.add(applyPreset(timed, layer), listOf(media))
}

internal fun Scene.withPlaceholder(choice: PresetPlaceholder): Scene {
    val tag = when (choice) {
        PresetPlaceholder.Own -> null
        is PresetPlaceholder.Picture -> XmlNode("placeholder", mapOf("asset" to PresetPictures[choice.index]))
        is PresetPlaceholder.Media -> XmlNode("placeholder", mapOf((if (choice.media.duration > 0) "fillVideo" else "fillImage") to choice.media.uri))
    }
    val placed = Scene(node.copy(children = node.children.filter { it.name != "placeholder" } + listOfNotNull(tag)))
    return if (choice is PresetPlaceholder.Media) placed.withMedia(choice.media) else placed
}

suspend fun placeholderScene(context: Context, preset: SavedPreset, choice: PresetPlaceholder): Scene? = withContext(Dispatchers.IO) {
    val media = when (choice) {
        PresetPlaceholder.Own -> null
        is PresetPlaceholder.Media -> choice.media
        is PresetPlaceholder.Picture -> presetPicture(context, choice.index) ?: return@withContext null
    }
    placeholderScene(preset, media)
}

private suspend fun presetPicture(context: Context, index: Int): MediaDeclaration? {
    val asset = PresetPictures[index]
    val file = File(context.filesDir, "media/preset-pictures/${asset.substringAfterLast('/')}")
    if (!file.isFile) runCatching {
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, "${file.name}.part")
        context.assets.open(asset).use { input -> part.outputStream().use { input.copyTo(it) } }
        if (!part.renameTo(file)) part.delete()
    }
    return if (file.isFile) imageDeclaration(context, Uri.fromFile(file)) else null
}

suspend fun presetCardPicture(context: Context, preset: SavedPreset, engine: EngineThread): ByteArray? = withContext(Dispatchers.IO) {
    val choice = preset.placeholder
    val key = sha256String(preset.scene.node.toXml() + choice)
    val cached = File(context.cacheDir, "presets/$key.png")
    if (cached.isFile && cached.length() > 0) runCatching { cached.readBytes() }.getOrNull()?.let { return@withContext it }
    val picture = listOf(choice, PresetPlaceholder.Picture(preset.pictureIndex)).distinct().firstNotNullOfOrNull { c ->
        placeholderScene(context, preset, c)?.let { renderPresetPicture(engine, it) }
    } ?: return@withContext null
    keepCached(cached, picture)
    picture
}

fun addPresetBundle(context: Context, file: File): String {
    val projects = ProjectStore(context)
    return PresetStore(context).addBundle(projects, Importer.forApp(context, projects), TemplateStore(context)::localize) { file.inputStream() }
}

internal suspend fun addPresetBundle(context: Context, file: File, review: suspend (List<ImportReport>, ProjectStore) -> Unit): String {
    val projects = ProjectStore(context)
    val reports = withContext(Dispatchers.IO) { Importer.forApp(context, projects).import { file.inputStream() } }
    try {
        val report = reports.singleOrNull() ?: throw IOException("Cannot add the preset")
        review(reports, projects)
        return withContext(Dispatchers.IO) { PresetStore(context).adopt(projects, report.id, TemplateStore(context)::localize) }
            ?: throw IOException("Cannot add the preset")
    } catch (failure: Exception) {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { reports.forEach { projects.delete(it.id) } }
        throw failure
    }
}

class PresetStore(private val dir: File) {
    constructor(context: Context) : this(File(context.filesDir, "presets"))

    private val lock = Any()

    private fun overridesFile(): File = File(dir, "builtin_overrides.json")

    private fun readOverrides(): org.json.JSONObject {
        val f = overridesFile()
        if (!f.isFile) return org.json.JSONObject()
        return runCatching { org.json.JSONObject(f.readText()) }.getOrElse { org.json.JSONObject() }
    }

    private fun writeOverrides(root: org.json.JSONObject) {
        dir.mkdirs()
        writeAtomically(overridesFile(), root.toString(2))
    }

    fun isBuiltIn(id: String): Boolean = BuiltInPresets.any { it.id == id }

    fun hasOverride(id: String): Boolean = synchronized(lock) {
        readOverrides().has(id)
    }

    fun list(): List<SavedPreset> = synchronized(lock) {
        val overrides = readOverrides()
        val builtIns = BuiltInPresets.map { factory ->
            val xml = overrides.optString(factory.id).takeIf { it.isNotBlank() }
            if (xml != null) {
                runCatching { SavedPreset(factory.id, Scene.parse(xml)) }.getOrNull()?.takeIf { it.layer != null } ?: factory
            } else {
                factory
            }
        }
        val customs = dir.listFiles { f -> f.extension == "xml" }.orEmpty().sortedByDescending { it.savedTime() }
            .mapNotNull { load(it.nameWithoutExtension) }
        (builtIns + customs).distinctBy { it.id }
    }

    fun load(id: String): SavedPreset? = synchronized(lock) {
        val factory = BuiltInPresets.firstOrNull { it.id == id }
        if (factory != null) {
            val xml = readOverrides().optString(id).takeIf { it.isNotBlank() }
            if (xml != null) {
                runCatching { SavedPreset(id, Scene.parse(xml)) }.getOrNull()?.takeIf { it.layer != null }?.let { return@synchronized it }
            }
            return@synchronized factory
        }
        runCatching { SavedPreset(id, Scene.parse(file(id).readText())) }.getOrNull()?.takeIf { it.layer != null }
    }

    fun save(scene: Scene): String {
        val id = UUID.randomUUID().toString()
        write(id, scene)
        return id
    }

    fun saveEdits(id: String, scene: Scene) = synchronized(lock) {
        if (isBuiltIn(id)) {
            val overrides = readOverrides()
            overrides.put(id, scene.toXml())
            writeOverrides(overrides)
        } else {
            write(id, scene)
        }
    }

    fun saveAsNew(scene: Scene, title: String): String =
        save(scene.withTitle(title.ifBlank { "${scene.title} Copy" }))

    fun duplicate(id: String): String? {
        val preset = load(id) ?: return null
        return saveAsNew(preset.scene, "${preset.title} Copy")
    }

    fun resetBuiltIn(id: String) = synchronized(lock) {
        val overrides = readOverrides()
        if (overrides.has(id)) {
            overrides.remove(id)
            writeOverrides(overrides)
        }
    }

    fun rename(id: String, title: String) {
        val preset = load(id) ?: throw java.io.IOException("Cannot read preset $id")
        saveEdits(id, preset.scene.withTitle(title))
    }

    fun setPlaceholder(id: String, choice: PresetPlaceholder) {
        val preset = load(id) ?: throw IOException("Cannot read preset $id")
        saveEdits(id, preset.scene.withPlaceholder(choice))
    }

    fun delete(id: String) {
        if (isBuiltIn(id)) {
            resetBuiltIn(id)
            return
        }
        file(id).delete()
        mediaDir(id).deleteRecursively()
    }

    fun deleteAll() {
        dir.listFiles { f -> f.extension == "xml" }.orEmpty().forEach { delete(it.nameWithoutExtension) }
    }

    fun adopt(projects: ProjectStore, projectId: String, localize: (Scene, File) -> Scene): String? {
        val scene = projects.load(projectId)?.takeIf { it.layers.isNotEmpty() } ?: return null
        val id = UUID.randomUUID().toString()
        val stored = try { localize(scene, mediaDir(id)) } catch (_: IOException) { null }
        val left = projects.mediaDir(projectId).toURI().toString().trimEnd('/') + "/"
        if (stored == null || stored.node.storedMediaUris().any { it.startsWith(left) }) {
            mediaDir(id).deleteRecursively()
            return null
        }
        val placed = stored.layers.first().mediaFill?.let { stored.media(it.uri) }?.let { stored.withPlaceholder(PresetPlaceholder.Media(it)) } ?: stored
        write(id, Scene(placed.node.with("type", "preset")))
        projects.delete(projectId)
        return id
    }

    fun addBundle(projects: ProjectStore, importer: Importer, localize: (Scene, File) -> Scene, open: () -> InputStream?): String {
        val reports = importer.import(open)
        val id = reports.singleOrNull()?.let { adopt(projects, it.id, localize) }
        if (id == null) {
            reports.forEach { projects.delete(it.id) }
            throw IOException("Cannot add the preset")
        }
        return id
    }

    private fun mediaDir(id: String) = File(dir.parentFile, "media").child("preset-$id")

    private fun write(id: String, scene: Scene) = writeAtomically(file(id), scene.toXml())

    private fun file(id: String) = File(dir, "$id.xml")
}

val BuiltInPresets: List<SavedPreset> = listOf(
    SavedPreset("builtin.pro-sharp-glow-cc", Scene.parse("""
<scene title="Pro Sharp Glow CC" width="1080" height="1920" exportWidth="1080" exportHeight="1920" bgcolor="#ff000000" totalTime="2000" fps="30" type="preset" ffver="107">
  <placeholder asset="presets/placeholders/hills.webp" />
  <shape id="1" label="" startTime="0" endTime="2000" fillType="color" s=".rect">
    <effect id="absent.unichromab" hidden="false">
      <property name="masterDistortion" type="float" value="1" />
      <property name="redDistortion" type="float" value="-2" />
      <property name="greenDistortion" type="float" value="-11" />
      <property name="blueDistortion" type="float" value="-7" />
      <property name="edgeBlur" type="float" value="0" />
      <property name="radialBlur" type="float" value="0" />
      <property name="lensTexture" type="float" value="0" />
      <property name="textureAmount" type="float" value="0" />
    </effect>
    <effect id="absent.mblookshazeflare" hidden="false">
      <property name="spillage" type="float" value="42.9" />
      <property name="softness" type="float" value="72.2" />
      <property name="reach" type="float" value="47.4" />
      <property name="exposure" type="float" value="-0.6" />
      <property name="reflectionExposure" type="float" value="-1.0" />
      <property name="reflection" type="bool" value="true" />
      <property name="matteBoxSize" type="float" value="50" />
      <property name="matteBoxShade" type="float" value="75" />
      <property name="tintRed" type="float" value="1" />
      <property name="tintGreen" type="float" value="0.73" />
      <property name="tintBlue" type="float" value="0.63" />
    </effect>
    <effect id="absent.mblooksedgesoftness" hidden="false">
      <property name="blurSize" type="float" value="3" />
      <property name="quality" type="float" value="3" />
      <property name="centerX" type="float" value="0" />
      <property name="centerY" type="float" value="0" />
      <property name="radius" type="float" value="1.03" />
      <property name="spread" type="float" value="0.25" />
      <property name="aspect" type="float" value="1" />
    </effect>
    <effect id="absent.huesaturationae" hidden="false">
      <property name="masterHue" type="float" value="0" />
      <property name="masterSaturation" type="float" value="0" />
      <property name="masterLightness" type="float" value="0" />
      <property name="colorize" type="bool" value="false" />
    </effect>
    <effect id="absent.ssharpen" hidden="false">
      <property name="sharpenAmp" type="float" value="0.45" />
      <property name="edgeThreshold" type="float" value="0.09" />
      <property name="smallDetailSize" type="float" value="6" />
      <property name="scaleTiny" type="float" value="1.78" />
      <property name="scaleSmall" type="float" value="2.06" />
      <property name="scaleMedium" type="float" value="1.63" />
      <property name="scaleLarge" type="float" value="1.67" />
      <property name="sharpenLuma" type="float" value="1.19" />
      <property name="sharpenChroma" type="float" value="1.24" />
      <property name="sharpenRed" type="float" value="1.18" />
      <property name="sharpenGreen" type="float" value="1.15" />
      <property name="sharpenBlue" type="float" value="1.21" />
    </effect>
    <effect id="absent.mblookscolorista" hidden="false">
      <property name="strength" type="float" value="100" />
      <property name="exposure" type="float" value="0" />
      <property name="liftRed" type="float" value="1" />
      <property name="liftGreen" type="float" value="0.99" />
      <property name="liftBlue" type="float" value="0.98" />
      <property name="saturation" type="float" value="100" />
    </effect>
    <effect id="absent.mblookshuesaturation" hidden="false">
      <property name="hue" type="float" value="-7.23" />
      <property name="saturation" type="float" value="100" />
      <property name="lumaRed" type="float" value="0.72" />
      <property name="lumaGreen" type="float" value="0.27" />
      <property name="lumaBlue" type="float" value="0.02" />
    </effect>
    <effect id="absent.unsharpmaskae" hidden="false">
      <property name="amount" type="float" value="0.10" />
      <property name="radius" type="float" value="12.4" />
      <property name="threshold" type="float" value="0" />
      <property name="kernel" type="float" value="1" />
    </effect>
    <effect id="absent.ssharpen" hidden="false">
      <property name="sharpenAmp" type="float" value="0.25" />
      <property name="edgeThreshold" type="float" value="0.1" />
      <property name="smallDetailSize" type="float" value="1.5" />
      <property name="scaleSmall" type="float" value="2" />
      <property name="scaleMedium" type="float" value="1" />
      <property name="scaleLarge" type="float" value="2" />
      <property name="sharpenLuma" type="float" value="1" />
      <property name="sharpenChroma" type="float" value="1" />
      <property name="sharpenRed" type="float" value="1" />
      <property name="sharpenGreen" type="float" value="1" />
      <property name="sharpenBlue" type="float" value="1" />
    </effect>
    <effect id="absent.unsharpmaskae" hidden="false">
      <property name="amount" type="float" value="0.08" />
      <property name="radius" type="float" value="34" />
      <property name="threshold" type="float" value="0" />
      <property name="kernel" type="float" value="1" />
    </effect>
    <effect id="absent.sglow" hidden="false">
      <property name="brightness" type="float" value="0.55" />
      <property name="color" type="color" value="#ffffceb2" />
      <property name="threshold" type="float" value="0.58" />
      <property name="glowWidth" type="float" value="55" />
      <property name="widthX" type="float" value="1" />
      <property name="widthY" type="float" value="1" />
      <property name="widthRed" type="float" value="1" />
      <property name="widthGreen" type="float" value="1.2" />
      <property name="widthBlue" type="float" value="1.4" />
      <property name="subpixel" type="bool" value="true" />
      <property name="combine" type="float" value="2" />
      <property name="edgeMode" type="float" value="1" />
    </effect>
    <effect id="absent.ssharpen" hidden="false">
      <property name="sharpenAmp" type="float" value="0.45" />
      <property name="edgeThreshold" type="float" value="0.09" />
      <property name="smallDetailSize" type="float" value="6" />
      <property name="scaleTiny" type="float" value="1.78" />
      <property name="scaleSmall" type="float" value="2.06" />
      <property name="scaleMedium" type="float" value="1.63" />
      <property name="scaleLarge" type="float" value="1.67" />
      <property name="sharpenLuma" type="float" value="1.19" />
      <property name="sharpenChroma" type="float" value="1.24" />
      <property name="sharpenRed" type="float" value="1.18" />
      <property name="sharpenGreen" type="float" value="1.15" />
      <property name="sharpenBlue" type="float" value="1.21" />
    </effect>
  </shape>
</scene>
""".trimIndent())),
    SavedPreset("builtin.shake-heavy-bass", Scene.parse("""
<scene title="Heavy Bass Shake" category="Shake &amp; Zoom" width="1080" height="1920" exportWidth="1080" exportHeight="1920" bgcolor="#ff000000" totalTime="2000" fps="30" type="preset" ffver="107">
  <placeholder asset="presets/placeholders/city.webp" />
  <shape id="1" label="" startTime="0" endTime="2000" fillType="color" s=".rect">
    <effect id="absent.tiles" hidden="false">
      <property name="zoom" type="float" value="1" />
      <property name="offset" type="float" value="0" />
      <property name="mirror" type="bool" value="true" />
      <property name="vertical" type="bool" value="false" />
      <property name="angle" type="float" value="0" />
      <property name="sizing" type="float" value="0" />
    </effect>
    <effect id="absent.rastertransform" hidden="false">
      <property name="scale" type="float" value="1" />
      <property name="angle" type="float">
        <kf t="0.000000" v="0" />
        <kf t="0.025000" v="-4.5" e="cubicBezier 0.06 0.94 0.16 1" />
        <kf t="0.065000" v="3.8" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.110000" v="-2.2" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.165000" v="1.0" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.225000" v="0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="offset" type="vec2">
        <kf t="0.000000" v="0,0" />
        <kf t="0.025000" v="42,-36" e="cubicBezier 0.06 0.94 0.16 1" />
        <kf t="0.065000" v="-38,34" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.110000" v="26,-22" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.165000" v="-14,12" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.200000" v="6,-5" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.225000" v="0,0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="mask" type="bool" value="false" />
      <property name="alpha" type="float" value="1" />
      <property name="fill" type="float" value="0" />
      <property name="sampling" type="float" value="1" />
      <property name="style" type="float" value="0" />
    </effect>
    <effect id="absent.motionblur" hidden="false">
      <property name="tune" type="float" value="1.15" />
      <property name="position" type="bool" value="true" />
      <property name="scale" type="bool" value="true" />
      <property name="rotation" type="bool" value="true" />
    </effect>
  </shape>
</scene>
""".trimIndent())),
    SavedPreset("builtin.shake-smooth-camera", Scene.parse("""
<scene title="Smooth Camera Shake" category="Shake &amp; Zoom" width="1080" height="1920" exportWidth="1080" exportHeight="1920" bgcolor="#ff000000" totalTime="2000" fps="30" type="preset" ffver="107">
  <placeholder asset="presets/placeholders/ocean.webp" />
  <shape id="1" label="" startTime="0" endTime="2000" fillType="color" s=".rect">
    <effect id="absent.tiles" hidden="false">
      <property name="zoom" type="float" value="1" />
      <property name="offset" type="float" value="0" />
      <property name="mirror" type="bool" value="true" />
      <property name="vertical" type="bool" value="false" />
      <property name="angle" type="float" value="0" />
      <property name="sizing" type="float" value="0" />
    </effect>
    <effect id="absent.rastertransform" hidden="false">
      <property name="scale" type="float">
        <kf t="0.000000" v="1.03" />
        <kf t="0.500000" v="1.05" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="1.000000" v="1.03" e="cubicBezier 0.42 0 0.58 1" />
      </property>
      <property name="angle" type="float">
        <kf t="0.000000" v="0" />
        <kf t="0.180000" v="-1.6" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.420000" v="1.8" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.680000" v="-1.4" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.860000" v="1.1" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="1.000000" v="0" e="cubicBezier 0.42 0 0.58 1" />
      </property>
      <property name="offset" type="vec2">
        <kf t="0.000000" v="0,0" />
        <kf t="0.140000" v="16,-12" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.300000" v="-18,14" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.480000" v="14,16" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.660000" v="-15,-13" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="0.840000" v="12,-10" e="cubicBezier 0.42 0 0.58 1" />
        <kf t="1.000000" v="0,0" e="cubicBezier 0.42 0 0.58 1" />
      </property>
      <property name="mask" type="bool" value="false" />
      <property name="alpha" type="float" value="1" />
      <property name="fill" type="float" value="0" />
      <property name="sampling" type="float" value="1" />
      <property name="style" type="float" value="0" />
    </effect>
    <effect id="absent.motionblur" hidden="false">
      <property name="tune" type="float" value="0.75" />
      <property name="position" type="bool" value="true" />
      <property name="scale" type="bool" value="true" />
      <property name="rotation" type="bool" value="true" />
    </effect>
  </shape>
</scene>
""".trimIndent())),
    SavedPreset("builtin.shake-hard-twitch", Scene.parse("""
<scene title="Hard Twitch Impact" category="Shake &amp; Zoom" width="1080" height="1920" exportWidth="1080" exportHeight="1920" bgcolor="#ff000000" totalTime="2000" fps="30" type="preset" ffver="107">
  <placeholder asset="presets/placeholders/shapes.webp" />
  <shape id="1" label="" startTime="0" endTime="2000" fillType="color" s=".rect">
    <effect id="absent.tiles" hidden="false">
      <property name="zoom" type="float" value="1" />
      <property name="offset" type="float" value="0" />
      <property name="mirror" type="bool" value="true" />
      <property name="vertical" type="bool" value="false" />
      <property name="angle" type="float" value="0" />
      <property name="sizing" type="float" value="0" />
    </effect>
    <effect id="absent.rastertransform" hidden="false">
      <property name="scale" type="float">
        <kf t="0.000000" v="1.18" />
        <kf t="0.160000" v="1" e="cubicBezier 0.06 0.94 0.16 1" />
      </property>
      <property name="angle" type="float">
        <kf t="0.000000" v="0" />
        <kf t="0.020000" v="-2.8" e="cubicBezier 0.25 0.1 0.25 1" />
        <kf t="0.055000" v="2.2" e="cubicBezier 0.25 0.1 0.25 1" />
        <kf t="0.105000" v="-1.0" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.160000" v="0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="offset" type="vec2">
        <kf t="0.000000" v="0,0" />
        <kf t="0.015000" v="28,-22" e="cubicBezier 0.25 0.1 0.25 1" />
        <kf t="0.035000" v="-26,24" e="cubicBezier 0.25 0.1 0.25 1" />
        <kf t="0.060000" v="20,-16" e="cubicBezier 0.25 0.1 0.25 1" />
        <kf t="0.095000" v="-12,10" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.130000" v="5,-4" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.160000" v="0,0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="mask" type="bool" value="false" />
      <property name="alpha" type="float" value="1" />
      <property name="fill" type="float" value="0" />
      <property name="sampling" type="float" value="1" />
      <property name="style" type="float" value="0" />
    </effect>
    <effect id="absent.motionblur" hidden="false">
      <property name="tune" type="float" value="1.05" />
      <property name="position" type="bool" value="true" />
      <property name="scale" type="bool" value="true" />
      <property name="rotation" type="bool" value="true" />
    </effect>
    <effect id="absent.exposure" hidden="false">
      <property name="stops" type="float">
        <kf t="0.000000" v="1.15" />
        <kf t="0.130000" v="0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="offset" type="float" value="0" />
      <property name="gamma" type="float" value="1" />
      <property name="soft" type="bool" value="false" />
    </effect>
  </shape>
</scene>
""".trimIndent())),
    SavedPreset("builtin.shake-y-bounce", Scene.parse("""
<scene title="Y-Bounce Beat Shake" category="Shake &amp; Zoom" width="1080" height="1920" exportWidth="1080" exportHeight="1920" bgcolor="#ff000000" totalTime="2000" fps="30" type="preset" ffver="107">
  <placeholder asset="presets/placeholders/hills.webp" />
  <shape id="1" label="" startTime="0" endTime="2000" fillType="color" s=".rect">
    <effect id="absent.tiles" hidden="false">
      <property name="zoom" type="float" value="1" />
      <property name="offset" type="float" value="0" />
      <property name="mirror" type="bool" value="true" />
      <property name="vertical" type="bool" value="false" />
      <property name="angle" type="float" value="0" />
      <property name="sizing" type="float" value="0" />
    </effect>
    <effect id="absent.rastertransform" hidden="false">
      <property name="scale" type="float" value="1" />
      <property name="angle" type="float" value="0" />
      <property name="offset" type="vec2">
        <kf t="0.000000" v="0,0" />
        <kf t="0.030000" v="0,48" e="cubicBezier 0.06 0.94 0.16 1" />
        <kf t="0.095000" v="0,-22" e="cubicBezier 0.38 -0.36 0.2 1" />
        <kf t="0.165000" v="0,10" e="cubicBezier 0.33 0 0.67 1" />
        <kf t="0.230000" v="0,0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="mask" type="bool" value="false" />
      <property name="alpha" type="float" value="1" />
      <property name="fill" type="float" value="0" />
      <property name="sampling" type="float" value="1" />
      <property name="style" type="float" value="0" />
    </effect>
    <effect id="absent.motionblur" hidden="false">
      <property name="tune" type="float" value="1.2" />
      <property name="position" type="bool" value="true" />
      <property name="scale" type="bool" value="true" />
      <property name="rotation" type="bool" value="true" />
    </effect>
  </shape>
</scene>
""".trimIndent())),
    SavedPreset("builtin.shake-xy-whip", Scene.parse("""
<scene title="XY Whip Jolt" category="Shake &amp; Zoom" width="1080" height="1920" exportWidth="1080" exportHeight="1920" bgcolor="#ff000000" totalTime="2000" fps="30" type="preset" ffver="107">
  <placeholder asset="presets/placeholders/city.webp" />
  <shape id="1" label="" startTime="0" endTime="2000" fillType="color" s=".rect">
    <effect id="absent.tiles" hidden="false">
      <property name="zoom" type="float" value="1" />
      <property name="offset" type="float" value="0" />
      <property name="mirror" type="bool" value="true" />
      <property name="vertical" type="bool" value="false" />
      <property name="angle" type="float" value="0" />
      <property name="sizing" type="float" value="0" />
    </effect>
    <effect id="absent.rastertransform" hidden="false">
      <property name="scale" type="float" value="1" />
      <property name="angle" type="float">
        <kf t="0.000000" v="3.2" />
        <kf t="0.110000" v="-0.8" e="cubicBezier 0.04 0.98 0.12 1" />
        <kf t="0.210000" v="0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="offset" type="vec2">
        <kf t="0.000000" v="65,-45" />
        <kf t="0.110000" v="-14,10" e="cubicBezier 0.04 0.98 0.12 1" />
        <kf t="0.210000" v="0,0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="mask" type="bool" value="false" />
      <property name="alpha" type="float" value="1" />
      <property name="fill" type="float" value="0" />
      <property name="sampling" type="float" value="1" />
      <property name="style" type="float" value="0" />
    </effect>
    <effect id="absent.motionblur" hidden="false">
      <property name="tune" type="float" value="1.4" />
      <property name="position" type="bool" value="true" />
      <property name="scale" type="bool" value="true" />
      <property name="rotation" type="bool" value="true" />
    </effect>
    <effect id="absent.exposure" hidden="false">
      <property name="stops" type="float">
        <kf t="0.000000" v="0.85" />
        <kf t="0.110000" v="0" e="cubicBezier 0.16 1 0.3 1" />
      </property>
      <property name="offset" type="float" value="0" />
      <property name="gamma" type="float" value="1" />
      <property name="soft" type="bool" value="false" />
    </effect>
  </shape>
</scene>
""".trimIndent()))
)
