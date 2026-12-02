package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectParam
import app.absentmotion.library.SavedPreset
import app.absentmotion.library.exportPresetJson
import app.absentmotion.library.exportTextPresetJson
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Scene
import app.absentmotion.model.TextAnimatorShape
import app.absentmotion.model.TextPreset
import app.absentmotion.model.XmlNode
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import app.absentmotion.model.floats
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.removeEffect
import app.absentmotion.model.valueAt
import app.absentmotion.model.withEffect
import app.absentmotion.model.withEffectProperty
import app.absentmotion.model.withKeyframes
import app.absentmotion.ui.editor.panels.ThinSlider
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.withUiFont
import java.util.Locale
import kotlin.math.roundToInt

private val SheetBg = Color(0xFF1D2128)
private val InsetBg = Color(0xFF272C35)
private val LineColor = Color(0xFF3A414C)
private val TextMain = Color(0xFFF5F7FB)
private val TextDim = Color(0xFFB4BDCA)
private val DangerRed = Color(0xFFE27C7C)

@Composable
internal fun TextPresetEditorSheet(
    preset: TextPreset,
    hasOverride: Boolean,
    onDismiss: () -> Unit,
    onSave: (TextPreset) -> Unit,
    onSaveAsNew: (TextPreset, String) -> Unit,
    onReset: () -> Unit,
) {
    val rs = preset.animator.rangeSelector
    val anim = preset.animator

    var name by remember(preset.id) { mutableStateOf(preset.name) }
    var start by remember(preset.id) { mutableFloatStateOf(rs.start) }
    var end by remember(preset.id) { mutableFloatStateOf(rs.end) }
    var offsetStart by remember(preset.id) {
        mutableFloatStateOf(preset.offsetKeyframes?.firstOrNull()?.v?.toFloatOrNull() ?: rs.offset)
    }
    var offsetEnd by remember(preset.id) {
        mutableFloatStateOf(preset.offsetKeyframes?.lastOrNull()?.v?.toFloatOrNull() ?: rs.offset)
    }
    var duration by remember(preset.id) {
        mutableFloatStateOf(
            preset.offsetKeyframes?.lastOrNull()?.t
                ?: preset.startKeyframesSeconds?.lastOrNull()?.t
                ?: 0.9f,
        )
    }
    var shape by remember(preset.id) { mutableStateOf(rs.shape) }
    var randomizeOrder by remember(preset.id) { mutableStateOf(rs.randomizeOrder) }
    var perChar3D by remember(preset.id) { mutableStateOf(preset.perCharacter3D) }

    var scaleX by remember(preset.id) { mutableFloatStateOf((anim.scale?.getOrNull(0) ?: 1f) * 100f) }
    var scaleY by remember(preset.id) { mutableFloatStateOf((anim.scale?.getOrNull(1) ?: 1f) * 100f) }
    var scaleZ by remember(preset.id) { mutableFloatStateOf((anim.scale?.getOrNull(2) ?: 1f) * 100f) }

    var rotX by remember(preset.id) { mutableFloatStateOf(anim.rotation?.getOrNull(0) ?: 0f) }
    var rotY by remember(preset.id) { mutableFloatStateOf(anim.rotation?.getOrNull(1) ?: 0f) }
    var rotZ by remember(preset.id) { mutableFloatStateOf(anim.rotation?.getOrNull(2) ?: 0f) }

    var posX by remember(preset.id) { mutableFloatStateOf(anim.position?.getOrNull(0) ?: 0f) }
    var posY by remember(preset.id) { mutableFloatStateOf(anim.position?.getOrNull(1) ?: 0f) }

    var opacity by remember(preset.id) { mutableFloatStateOf((anim.opacity ?: 1f) * 100f) }
    var tracking by remember(preset.id) { mutableFloatStateOf(anim.trackingAmount ?: 0f) }
    var blurX by remember(preset.id) { mutableFloatStateOf(anim.blurX ?: 0f) }
    var blurY by remember(preset.id) { mutableFloatStateOf(anim.blurY ?: 0f) }
    var shareJson by remember { mutableStateOf<String?>(null) }

    fun buildEdited(): TextPreset {
        val nextOffsetKeys = if (kotlin.math.abs(offsetEnd - offsetStart) > 0.01f) {
            listOf(
                Keyframe(0f, formatNum(offsetStart)),
                Keyframe(duration.coerceIn(0.1f, 5f), formatNum(offsetEnd), "cubicBezier 0 0 0.58 1"),
            )
        } else {
            null
        }
        val nextRs = rs.copy(
            start = start,
            end = end,
            offset = offsetStart,
            shape = shape,
            randomizeOrder = randomizeOrder,
        )
        val nextAnim = anim.copy(
            rangeSelector = nextRs,
            scale = floatArrayOf(scaleX / 100f, scaleY / 100f, scaleZ / 100f),
            rotation = floatArrayOf(rotX, rotY, rotZ),
            position = floatArrayOf(posX, posY, anim.position?.getOrNull(2) ?: 0f),
            opacity = opacity / 100f,
            trackingAmount = tracking,
            blurX = blurX,
            blurY = blurY,
        )
        return preset.copy(
            name = name.ifBlank { preset.name },
            animator = nextAnim,
            perCharacter3D = perChar3D,
            offsetKeyframes = nextOffsetKeys,
        )
    }

    EditorModalSheet(
        title = "Edit Text Preset",
        onDismiss = onDismiss,
        onShare = {
            val edited = buildEdited()
            shareJson = exportTextPresetJson(edited)
        },
        footer = {
            EditorActionRow(
                showReset = preset.isBuiltIn && hasOverride,
                onSave = { onSave(buildEdited()) },
                onSaveAsNew = {
                    val edited = buildEdited()
                    val copyName = if (edited.name == preset.name) "${preset.name} Copy" else edited.name
                    onSaveAsNew(edited, copyName)
                },
                onReset = onReset,
            )
        },
    ) {
        PresetNameField(name) { name = it }
        Spacer(Modifier.height(10.dp))

        SectionHeader("RANGE SELECTOR")
        EditorSliderRow("Start", start, 0f..100f, "%") { start = it }
        EditorSliderRow("End", end, 0f..100f, "%") { end = it }
        EditorSliderRow("Offset Start", offsetStart, -100f..100f, "%") { offsetStart = it }
        EditorSliderRow("Offset End", offsetEnd, -100f..100f, "%") { offsetEnd = it }
        EditorSliderRow("Duration", duration, 0.1f..5f, "s", decimals = 2) { duration = it }

        Text("Shape", color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TextAnimatorShape.entries.forEach { item ->
                EditorChip(item.name, selected = shape == item) { shape = item }
            }
        }
        Spacer(Modifier.height(6.dp))
        EditorToggleRow("Randomize Order", randomizeOrder) { randomizeOrder = it }
        EditorToggleRow("Per-Character 3D", perChar3D) { perChar3D = it }

        Spacer(Modifier.height(10.dp))
        SectionHeader("ANIMATOR PROPERTIES")
        EditorSliderRow("Scale X", scaleX, 0f..500f, "%") { scaleX = it }
        EditorSliderRow("Scale Y", scaleY, 0f..500f, "%") { scaleY = it }
        EditorSliderRow("Scale Z", scaleZ, 0f..500f, "%") { scaleZ = it }
        EditorSliderRow("Rotation X", rotX, -360f..360f, "°") { rotX = it }
        EditorSliderRow("Rotation Y", rotY, -360f..360f, "°") { rotY = it }
        EditorSliderRow("Rotation Z", rotZ, -360f..360f, "°") { rotZ = it }
        EditorSliderRow("Position X", posX, -500f..500f, "") { posX = it }
        EditorSliderRow("Position Y", posY, -500f..500f, "") { posY = it }
        EditorSliderRow("Opacity", opacity, 0f..100f, "%") { opacity = it }
        EditorSliderRow("Tracking", tracking, -50f..50f, "", decimals = 1) { tracking = it }
        EditorSliderRow("Blur X", blurX, 0f..100f, "", decimals = 1) { blurX = it }
        EditorSliderRow("Blur Y", blurY, 0f..100f, "", decimals = 1) { blurY = it }
    }

    shareJson?.let { json ->
        SharePresetDialog(name.ifBlank { preset.name }, json) { shareJson = null }
    }
}

@Composable
internal fun CcPresetEditorSheet(
    preset: SavedPreset,
    catalog: EffectCatalog,
    isBuiltIn: Boolean,
    hasOverride: Boolean,
    onDismiss: () -> Unit,
    onSave: (Scene) -> Unit,
    onSaveAsNew: (Scene, String) -> Unit,
    onReset: () -> Unit,
) {
    var title by remember(preset.id) { mutableStateOf(preset.title) }
    var editedScene by remember(preset.id) { mutableStateOf(preset.scene) }
    var expandedIndex by remember(preset.id) { mutableStateOf<Int?>(0) }
    var shareJson by remember { mutableStateOf<String?>(null) }
    var motionIntensity by remember(preset.id) { mutableFloatStateOf(100f) }
    var zoomIntensity by remember(preset.id) { mutableFloatStateOf(100f) }
    var durationScale by remember(preset.id) { mutableFloatStateOf(100f) }

    val baseLayer = preset.scene.layers.firstOrNull()
    val hasMotionKeys = baseLayer?.node?.child("transform")?.let { tr ->
        tr.child("location")?.isKeyframed == true || tr.child("rotation")?.isKeyframed == true
    } == true
    val hasScaleKeys = baseLayer?.node?.child("transform")?.child("scale")?.isKeyframed == true

    fun applyTransformFactors(nextMotion: Float, nextZoom: Float, nextDuration: Float) {
        val srcTransform = baseLayer?.node?.child("transform") ?: return
        val cur = editedScene.layers.firstOrNull() ?: return
        var nextTransform = cur.node.child("transform") ?: XmlNode("transform")
        val timeFactor = (nextDuration / 100f).coerceIn(0.25f, 2.5f)
        val mFactor = nextMotion / 100f
        val zFactor = nextZoom / 100f

        srcTransform.child("location")?.takeIf { it.isKeyframed }?.let { loc ->
            val keys = loc.keyframes
            val base = floats(keys.last().v, floatArrayOf(0f, 0f, 0f))
            val scaled = keys.map { k ->
                val v = floats(k.v, floatArrayOf(0f, 0f, 0f))
                val nv = floatArrayOf(
                    base[0] + (v[0] - base[0]) * mFactor,
                    base[1] + (v[1] - base[1]) * mFactor,
                    base[2] + (v[2] - base[2]) * mFactor,
                )
                k.copy(t = (k.t * timeFactor).coerceIn(0f, 1f), v = formatFloats(nv))
            }
            nextTransform = nextTransform.withChild("location", loc.withKeyframes(scaled))
        }
        srcTransform.child("rotation")?.takeIf { it.isKeyframed }?.let { rot ->
            val keys = rot.keyframes
            val base = floats(keys.last().v, floatArrayOf(0f))[0]
            val scaled = keys.map { k ->
                val v = floats(k.v, floatArrayOf(0f))[0]
                k.copy(t = (k.t * timeFactor).coerceIn(0f, 1f), v = formatFloats(floatArrayOf(base + (v - base) * mFactor)))
            }
            nextTransform = nextTransform.withChild("rotation", rot.withKeyframes(scaled))
        }
        srcTransform.child("scale")?.takeIf { it.isKeyframed }?.let { sc ->
            val keys = sc.keyframes
            val scaled = keys.map { k ->
                val v = floats(k.v, floatArrayOf(1f, 1f))
                val nv = floatArrayOf(
                    (1f + (v[0] - 1f) * zFactor).coerceAtLeast(0.05f),
                    (1f + (v[1] - 1f) * zFactor).coerceAtLeast(0.05f),
                )
                k.copy(t = (k.t * timeFactor).coerceIn(0f, 1f), v = formatFloats(nv))
            }
            nextTransform = nextTransform.withChild("scale", sc.withKeyframes(scaled))
        }
        editedScene = editedScene.update(cur.id) { l -> l.copy(node = l.node.withChild("transform", nextTransform)) }
    }

    val layer = editedScene.layers.firstOrNull()
    val effects = layer?.effects.orEmpty()

    fun updateLayer(transform: (app.absentmotion.model.Layer) -> app.absentmotion.model.Layer) {
        val current = editedScene.layers.firstOrNull() ?: return
        editedScene = editedScene.update(current.id, change = transform)
    }

    EditorModalSheet(
        title = "Edit Preset",
        onDismiss = onDismiss,
        onShare = {
            val nextTitle = title.ifBlank { preset.title }
            shareJson = exportPresetJson(SavedPreset(preset.id, editedScene.withTitle(nextTitle)))
        },
        footer = {
            EditorActionRow(
                showReset = isBuiltIn && hasOverride,
                onSave = { onSave(editedScene.withTitle(title.ifBlank { preset.title })) },
                onSaveAsNew = {
                    val nextTitle = if (title.isBlank() || title == preset.title) "${preset.title} Copy" else title
                    onSaveAsNew(editedScene.withTitle(nextTitle), nextTitle)
                },
                onReset = onReset,
            )
        },
    ) {
        PresetNameField(title) { title = it }
        Spacer(Modifier.height(10.dp))

        if (hasMotionKeys || hasScaleKeys) {
            SectionHeader("TRANSFORM ANIMATION")
            if (hasMotionKeys) {
                EditorSliderRow("Shake / Motion Intensity", motionIntensity, 0f..250f, "%") {
                    motionIntensity = it
                    applyTransformFactors(it, zoomIntensity, durationScale)
                }
            }
            if (hasScaleKeys) {
                EditorSliderRow("Zoom Punch", zoomIntensity, 0f..200f, "%") {
                    zoomIntensity = it
                    applyTransformFactors(motionIntensity, it, durationScale)
                }
            }
            EditorSliderRow("Duration Scale", durationScale, 25f..200f, "%") {
                durationScale = it
                applyTransformFactors(motionIntensity, zoomIntensity, it)
            }
            Spacer(Modifier.height(8.dp))
        }

        SectionHeader("EFFECTS (${effects.size})")
        if (effects.isEmpty()) {
            Text(
                "No effects in this preset.",
                color = TextDim,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            effects.forEachIndexed { idx, effectNode ->
                val effectId = effectNode["id"].orEmpty()
                val def = catalog.find(effectId)
                val effectName = def?.name ?: effectId.substringAfterLast('.')
                val isEnabled = effectNode["hidden"] != "true"
                val expanded = expandedIndex == idx

                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(InsetBg)
                        .border(1.dp, LineColor, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().clickable { expandedIndex = if (expanded) null else idx },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            effectName,
                            color = if (isEnabled) TextMain else TextDim,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        EditorChip(if (isEnabled) "ON" else "OFF", selected = isEnabled) {
                            updateLayer { l ->
                                l.withEffect(idx) { node -> node.with("hidden", if (isEnabled) "true" else "false") }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF33252A))
                                .clickable {
                                    updateLayer { l -> l.removeEffect(idx) }
                                    if (expandedIndex == idx) expandedIndex = null
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(ChromeIcons.Close, "Remove effect", Modifier.size(14.dp), tint = DangerRed)
                        }
                    }

                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        EffectParamsEditor(
                            effectNode = effectNode,
                            params = def?.params.orEmpty(),
                            onUpdateNode = { updated ->
                                updateLayer { l -> l.withEffect(idx) { updated } }
                            },
                        )
                    }
                }
            }
        }
    }

    shareJson?.let { json ->
        SharePresetDialog(title.ifBlank { preset.title }, json) { shareJson = null }
    }
}

@Composable
private fun EffectParamsEditor(
    effectNode: XmlNode,
    params: List<EffectParam>,
    onUpdateNode: (XmlNode) -> Unit,
) {
    if (params.isEmpty()) {
        val props = effectNode.children.filter { it.name == "property" }
        if (props.isEmpty()) {
            Text("No editable parameters", color = TextDim, fontSize = 11.sp)
            return
        }
        props.forEach { prop ->
            val pName = prop["name"].orEmpty()
            val pType = prop["type"] ?: "float"
            val raw = prop.valueAt(0f) ?: prop["value"] ?: "0"
            if (pType == "bool") {
                val checked = raw == "true" || raw == "1"
                EditorToggleRow(pName, checked) { next ->
                    onUpdateNode(effectNode.withEffectProperty(pName, pType, if (next) "true" else "false", 0f, -1e6f..1e6f))
                }
            } else {
                val v = raw.toFloatOrNull()
                if (v != null) {
                    val range = (-100f..100f)
                    EditorSliderRow(pName, v.coerceIn(range), range, "", decimals = 2) { next ->
                        onUpdateNode(effectNode.withEffectProperty(pName, pType, formatNum(next), 0f, -1e6f..1e6f))
                    }
                }
            }
        }
        return
    }

    params.forEach { param ->
        if (param.header) return@forEach
        val prop = effectNode.effectProperty(param.id)
        val raw = prop?.valueAt(0f) ?: prop?.get("value") ?: param.default
        when (param.kind) {
            "switch" -> {
                val checked = raw == "true" || raw == "1"
                EditorToggleRow(param.label, checked) { next ->
                    onUpdateNode(effectNode.withEffectProperty(param.id, param.type, if (next) "true" else "false", 0f, -1e6f..1e6f))
                }
            }
            "choice" -> {
                val selectedIdx = raw.toFloatOrNull()?.roundToInt() ?: 0
                Text(param.label, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    param.options.forEachIndexed { optIdx, label ->
                        EditorChip(label, selected = selectedIdx == optIdx) {
                            onUpdateNode(effectNode.withEffectProperty(param.id, param.type, optIdx.toString(), 0f, -1e6f..1e6f))
                        }
                    }
                }
            }
            "float", "angle" -> {
                val current = raw.toFloatOrNull() ?: param.default.toFloatOrNull() ?: 0f
                val lo = param.slider?.first ?: if (param.min > -1e6f) param.min else (current - 100f).coerceAtMost(-10f)
                val hi = param.slider?.second ?: if (param.max < 1e6f) param.max else (current + 100f).coerceAtLeast(10f)
                val range = if (lo < hi) lo..hi else 0f..1f
                val displayScale = if (param.percent) 100f else 1f
                val unit = when {
                    param.percent -> "%"
                    param.kind == "angle" -> "°"
                    param.unit.isNotBlank() -> param.unit
                    else -> ""
                }
                val decimals = if (param.step >= 1f && !param.percent) 0 else 2
                EditorSliderRow(
                    label = param.label,
                    value = (current * displayScale).coerceIn(range.start * displayScale, range.endInclusive * displayScale),
                    range = (range.start * displayScale)..(range.endInclusive * displayScale),
                    unit = unit,
                    decimals = decimals,
                ) { scaled ->
                    val actual = (scaled / displayScale).coerceIn(range)
                    onUpdateNode(effectNode.withEffectProperty(param.id, param.type, formatFloats(floatArrayOf(actual)), 0f, range))
                }
            }
        }
    }

    shareJson?.let { json ->
        SharePresetDialog(title.ifBlank { preset.title }, json) { shareJson = null }
    }
}

@Composable
private fun EditorModalSheet(
    title: String,
    onDismiss: () -> Unit,
    onShare: (() -> Unit)? = null,
    footer: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xB8000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(SheetBg)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(LineColor),
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (onShare != null) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(InsetBg)
                                .border(1.dp, LineColor, RoundedCornerShape(8.dp))
                                .clickable(onClick = onShare)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Share", color = Am.AccentLit, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(ChromeIcons.Close, "Close", Modifier.size(18.dp), tint = TextDim)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    content = content,
                )
                Spacer(Modifier.height(12.dp))
                footer()
            }
        }
    }

    shareJson?.let { json ->
        SharePresetDialog(title.ifBlank { preset.title }, json) { shareJson = null }
    }
}

@Composable
private fun PresetNameField(name: String, onNameChange: (String) -> Unit) {
    Text("Preset Name", color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(bottom = 4.dp))
    BasicTextField(
        value = name,
        onValueChange = onNameChange,
        singleLine = true,
        cursorBrush = SolidColor(Am.Accent),
        textStyle = TextStyle(color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.Medium).withUiFont(),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(InsetBg)
            .border(1.dp, LineColor, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        color = Am.AccentLit,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.7.sp,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

@Composable
private fun EditorSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    unit: String,
    decimals: Int = 0,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = TextMain, fontSize = 12.sp, modifier = Modifier.weight(1f))
            val formatted = if (decimals <= 0) {
                "${value.roundToInt()}$unit"
            } else {
                String.format(Locale.US, "%.${decimals}f%s", value, unit)
            }
            Text(formatted, color = Am.AccentLit, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        ThinSlider(
            value = value.coerceIn(range),
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun EditorToggleRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(InsetBg)
            .clickable { onToggle(!checked) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextMain, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(
            if (checked) "ON" else "OFF",
            color = if (checked) Am.Accent else TextDim,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun EditorChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) Am.Accent else InsetBg)
            .border(1.dp, if (selected) Am.Accent else LineColor, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Am.OnAccent else TextMain,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun EditorActionRow(
    showReset: Boolean,
    onSave: () -> Unit,
    onSaveAsNew: () -> Unit,
    onReset: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showReset) {
            Box(
                Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF33252A))
                    .border(1.dp, DangerRed.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onReset)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Reset", color = DangerRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Box(
            Modifier
                .weight(1f)
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(InsetBg)
                .border(1.dp, LineColor, RoundedCornerShape(10.dp))
                .clickable(onClick = onSaveAsNew),
            contentAlignment = Alignment.Center,
        ) {
            Text("Save as New", color = TextMain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(
            Modifier
                .weight(1f)
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Am.Accent)
                .clickable(onClick = onSave),
            contentAlignment = Alignment.Center,
        ) {
            Text("Save", color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

private fun formatNum(value: Float): String =
    if (kotlin.math.abs(value - value.roundToInt()) < 0.005f) {
        value.roundToInt().toString()
    } else {
        String.format(Locale.US, "%.2f", value)
    }
