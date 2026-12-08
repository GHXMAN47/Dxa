package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.FullColor
import app.absentmotion.editor.KeyTarget
import app.absentmotion.editor.toggleKeyframe
import app.absentmotion.model.CharacterAlignment
import app.absentmotion.model.CharacterRangeMode
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.SelectorCombineMode
import app.absentmotion.model.TextAnimator
import app.absentmotion.library.TextPresetStore
import app.absentmotion.library.exportTextPresetJson
import app.absentmotion.model.TextPreset
import app.absentmotion.model.TextPresetCategories
import app.absentmotion.model.WigglySelector
import app.absentmotion.model.XmlNode
import app.absentmotion.model.animatorRef
import app.absentmotion.model.enablePerCharacter3D
import app.absentmotion.model.enabled
import app.absentmotion.model.formatColor
import app.absentmotion.model.formatFloats
import app.absentmotion.model.hasTextAnimatorValue
import app.absentmotion.model.keyframes
import app.absentmotion.model.parseColor
import app.absentmotion.model.textAnimatorNode
import app.absentmotion.model.textAnimatorValue
import app.absentmotion.model.textAnimators
import app.absentmotion.model.withEnablePerCharacter3D
import app.absentmotion.model.withEnabled
import app.absentmotion.model.withTextAnimatorNode
import app.absentmotion.model.withTextAnimators
import app.absentmotion.model.withTextPreset
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.ui.editor.DropOrRise
import app.absentmotion.ui.editor.ImportPresetDialog
import app.absentmotion.ui.editor.MenuPopup
import app.absentmotion.ui.editor.MenuRow
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.editor.SharePresetDialog
import app.absentmotion.ui.editor.TextPresetEditorSheet
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.withUiFont
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val CardBg = Color(0xFF1D2128)
private val CardInset = Color(0xFF272C35)
private val CardText = Color(0xFFF5F7FB)
private val CardDim = Color(0xFFB4BDCA)
private val CardLine = Color(0xFF3A414C)
private val Amber = Color(0xFFFFC24B)
private val RemoveRed = Color(0xFFE27C7C)

private data class AnimAxis(
    val name: String,
    val min: Float,
    val max: Float,
    val fallback: Float,
    val percent: Boolean = false,
)

private data class AnimLeaf(
    val key: String,
    val label: String,
    val default: String,
    val axes: List<AnimAxis>,
    val color: Int? = null,
    val choices: List<Pair<String, String>> = emptyList(),
)

private data class AnimProperty(val name: String, val leaves: List<AnimLeaf>)

private fun axis(name: String, min: Float, max: Float, fallback: Float = 0f, percent: Boolean = false) =
    AnimAxis(name, min, max, fallback, percent)

private fun scalar(key: String, label: String, default: String, min: Float, max: Float, fallback: Float = 0f, percent: Boolean = false) =
    AnimLeaf(key, label, default, listOf(axis("", min, max, fallback, percent)))

private fun choiceLeaf(key: String, label: String, default: String, choices: List<Pair<String, String>>) =
    AnimLeaf(key, label, default, emptyList(), choices = choices)

private fun vector(key: String, label: String, default: String, x: AnimAxis, y: AnimAxis, z: AnimAxis) =
    AnimLeaf(key, label, default, listOf(x, y, z))

private val AnimatorProperties: List<AnimProperty> = listOf(
    AnimProperty("Anchor Point", listOf(vector(
        "anchorPoint", "Anchor Point", "0,0,0",
        axis("X", -300f, 300f), axis("Y", -300f, 300f), axis("Z", -500f, 500f),
    ))),
    AnimProperty("Position", listOf(vector(
        "position", "Position", "0,0,0",
        axis("X", -500f, 500f), axis("Y", -500f, 500f), axis("Z", -800f, 800f),
    ))),
    AnimProperty("Scale", listOf(vector(
        "scale", "Scale", "1,1,1",
        axis("X", 0f, 4f, 1f, true), axis("Y", 0f, 4f, 1f, true), axis("Z", 0f, 4f, 1f, true),
    ))),
    AnimProperty("Skew", listOf(scalar("skew", "Skew", "0", -89f, 89f))),
    AnimProperty("Skew Axis", listOf(scalar("skewAxis", "Skew Axis", "0", -180f, 180f))),
    AnimProperty("Rotation", listOf(vector(
        "rotation", "Rotation", "0,0,0",
        axis("X", -1080f, 1080f), axis("Y", -1080f, 1080f), axis("Z", -1080f, 1080f),
    ))),
    AnimProperty("Opacity", listOf(scalar("opacity", "Opacity", "1", 0f, 1f, 1f, true))),
    AnimProperty("Fill Color", listOf(
        AnimLeaf("fillColor", "Fill Color", "#ffffffff", emptyList(), 0xFFFFFFFF.toInt()),
        scalar("colorAmount", "Color Amount", "100", 0f, 100f),
    )),
    AnimProperty("Stroke Color", listOf(AnimLeaf("strokeColor", "Stroke Color", "#ff000000", emptyList(), 0xFF000000.toInt()))),
    AnimProperty("Stroke Width", listOf(scalar("strokeWidth", "Stroke Width", "0", 0f, 40f))),
    AnimProperty("Tracking Amount", listOf(scalar("trackingAmount", "Tracking Amount", "0", -100f, 100f))),
    AnimProperty("Character Offset", listOf(scalar("characterOffset", "Character Offset", "0", -20f, 20f))),
    AnimProperty("Character Value", listOf(scalar("characterValue", "Character Value", "0", 0f, 255f))),
    AnimProperty("Character Range", listOf(choiceLeaf(
        "characterRange",
        "Character Range",
        CharacterRangeMode.FullUnicode.name,
        listOf(
            CharacterRangeMode.FullUnicode.name to "Full Unicode",
            CharacterRangeMode.PreserveCaseAndDigits.name to "Preserve Case",
        ),
    ))),
    AnimProperty("Character Alignment", listOf(choiceLeaf(
        "characterAlignment",
        "Character Alignment",
        CharacterAlignment.Center.name,
        CharacterAlignment.entries.map { it.name to it.name },
    ))),
    AnimProperty("Blur", listOf(
        scalar("blurX", "Blur X", "0", 0f, 100f),
        scalar("blurY", "Blur Y", "0", 0f, 100f),
    )),
    AnimProperty("Flicker", listOf(
        scalar("flickerAmount", "Flicker Amount", "0", 0f, 100f),
        scalar("flickerSpeed", "Flicker Speed", "12", 0f, 60f),
    )),
)

private sealed interface AnimateSheetAction {
    data class PropertyItem(val property: AnimProperty) : AnimateSheetAction
    data object TogglePerChar3D : AnimateSheetAction
    data object AddRangeSelector : AnimateSheetAction
    data object AddWigglySelector : AnimateSheetAction
}

@Composable
fun TextAnimatorPanel(state: EditorState, modifier: Modifier = Modifier) {
    val selected = state.selected
    if (selected == null || selected.kind != "text") {
        Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            Text("Select a text layer", color = CardDim, fontSize = 12.sp)
        }
        return
    }
    val layer = selected
    val context = LocalContext.current
    val animators = layer.textAnimators
    var pickerOpen by remember(layer.id) { mutableStateOf(false) }
    var presetsOpen by remember(layer.id) { mutableStateOf(state.textPresetBrowserOpen) }
    var savePresetOpen by remember(layer.id) { mutableStateOf(false) }
    var activeIndex by remember(layer.id) { mutableIntStateOf(0) }
    if (activeIndex > animators.lastIndex && animators.isNotEmpty()) activeIndex = animators.lastIndex.coerceAtLeast(0)
    var active by remember(layer.id) { mutableStateOf<KeyTarget?>(null) }
    val fallback = defaultTarget(layer, activeIndex)
    SideEffect {
        state.keyTarget = active ?: fallback
        state.textPresetBrowserOpen = presetsOpen
    }
    Column(modifier.fillMaxSize().padding(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton("Presets") { presetsOpen = true }
            if (animators.isNotEmpty()) {
                BarButton("Save Preset") { savePresetOpen = true }
            }
            BarButton("+ Add Animator") {
                state.editSelected { it.withTextAnimators(it.textAnimators + TextAnimator()) }
                activeIndex = animators.size
                active = null
            }
            BarButton("+ Animate", accent = true) { pickerOpen = true }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Animator", color = CardText, fontSize = 10.sp, maxLines = 1)
                PanelSwitch(layer.enabled) { on -> state.editSelected { it.withEnabled(on) } }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Per-char 3D", color = CardText, fontSize = 10.sp, maxLines = 1)
                PanelSwitch(layer.enablePerCharacter3D) { on -> state.editSelected { it.withEnablePerCharacter3D(on) } }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (animators.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().clipCard().background(CardBg).padding(horizontal = 14.dp, vertical = 18.dp),
            ) {
                Text("No animators yet. Tap + Animate to add a property and start keyframing.", color = CardDim, fontSize = 11.sp)
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            animators.forEachIndexed { i, _ ->
                AnimatorCard(
                    state, layer, i, i == activeIndex,
                    onActivate = { activeIndex = i },
                    onRemoveAnimator = {
                        state.editSelected { current ->
                            current.withTextAnimators(current.textAnimators.filterIndexed { idx, _ -> idx != i })
                        }
                        if (activeIndex >= i && activeIndex > 0) activeIndex -= 1
                        active = null
                    },
                    active = active,
                    onActive = { active = it },
                )
                Spacer(Modifier.height(8.dp))
            }
            if (animators.isNotEmpty()) {
                Box(
                    Modifier.fillMaxWidth().clipCard().border(1.dp, CardLine, RoundedCornerShape(10.dp))
                        .clickable { pickerOpen = true }.padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("+ Add another property", color = CardDim, fontSize = 10.sp)
                }
            }
        }
    }
    if (pickerOpen) {
        AnimateSheet(perChar3D = layer.enablePerCharacter3D, onDismiss = { pickerOpen = false }) { action ->
            when (action) {
                is AnimateSheetAction.PropertyItem -> {
                    state.addProperty(activeIndex, action.property)
                    pickerOpen = false
                    active = null
                }
                AnimateSheetAction.TogglePerChar3D -> {
                    state.editSelected { it.withEnablePerCharacter3D(!it.enablePerCharacter3D) }
                }
                AnimateSheetAction.AddRangeSelector -> {
                    state.addRangeSelector(activeIndex)
                    pickerOpen = false
                    active = null
                }
                AnimateSheetAction.AddWigglySelector -> {
                    state.addWigglySelector(activeIndex)
                    pickerOpen = false
                    active = null
                }
            }
        }
    }
    if (presetsOpen) {
        PresetSheet(onDismiss = { presetsOpen = false }) { preset ->
            state.editSelected { it.withTextPreset(preset) }
            presetsOpen = false
            active = null
        }
    }
    if (savePresetOpen && animators.isNotEmpty()) {
        SaveTextAnimatorPresetDialog(
            onDismiss = { savePresetOpen = false },
            onSave = { name ->
                val idx = activeIndex.coerceIn(0, animators.lastIndex)
                val anim = animators[idx]
                val animNode = layer.textAnimatorNode(idx)
                val rsNode = animNode?.children?.firstOrNull { it.name == "rangeSelector" }
                val offsetKeys = rsNode?.child("offset")?.keyframes?.takeIf { it.isNotEmpty() }
                val durationSec = ((layer.endTime - layer.startTime).coerceAtLeast(1)) / 1000f
                val startSecKeys = rsNode?.child("start")?.keyframes?.takeIf { it.isNotEmpty() }
                    ?.map { it.copy(t = (it.t.coerceIn(0f, 1f)) * durationSec) }
                val preset = TextPreset(
                    category = "Custom",
                    name = name,
                    animator = anim,
                    perCharacter3D = layer.enablePerCharacter3D,
                    offsetKeyframes = offsetKeys,
                    startKeyframesSeconds = startSecKeys,
                    isBuiltIn = false,
                )
                TextPresetStore.saveAsNew(context, preset, name)
                savePresetOpen = false
                Toast.makeText(context, "Saved text preset \"$name\"", Toast.LENGTH_SHORT).show()
            },
        )
    }
}

@Composable
private fun SaveTextAnimatorPresetDialog(
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save Text Animator Preset", color = Am.OnDark, fontWeight = FontWeight.Bold) },
        text = {
            BasicTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                cursorBrush = SolidColor(Am.Accent),
                textStyle = TextStyle(color = Am.OnDark, fontSize = 14.sp).withUiFont(),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Am.Panel)
                    .border(1.dp, Am.Line, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                decorationBox = { inner ->
                    Box {
                        if (name.isEmpty()) Text("Preset name", color = Am.OnDarkDim, fontSize = 14.sp)
                        inner()
                    }
                },
            )
        },
        confirmButton = {
            Row {
                DialogPill("Cancel", primary = false, editor = true, onClick = onDismiss)
                Spacer(Modifier.width(8.dp))
                DialogPill("Save") { onSave(name.trim().ifBlank { "Custom Text Preset" }) }
            }
        },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
    )
}

@Composable
private fun AnimatorCard(
    state: EditorState,
    layer: Layer,
    index: Int,
    selected: Boolean,
    onActivate: () -> Unit,
    onRemoveAnimator: () -> Unit,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
) {
    val animatorNode = layer.textAnimatorNode(index)
    val rangeNodes = animatorNode?.children?.filter { it.name == "rangeSelector" }.orEmpty()
    val rangeCount = rangeNodes.size.coerceAtLeast(1)
    val wigglyNodes = animatorNode?.children?.filter { it.name == "wigglySelector" }.orEmpty()
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(CardBg)
            .border(1.dp, if (selected) Am.Accent else CardLine, shape).padding(10.dp),
    ) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onActivate), verticalAlignment = Alignment.CenterVertically) {
            Text("Animator ${index + 1}", color = CardText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (selected) Text("EDITING", color = Am.Accent, fontSize = 8.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier.size(22.dp).clip(CircleShape).clickable { onRemoveAnimator() },
                contentAlignment = Alignment.Center,
            ) {
                Text("×", color = RemoveRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        for (selIdx in 0 until rangeCount) {
            Spacer(Modifier.height(8.dp))
            var rangeOpen by remember(layer.id, index, selIdx) { mutableStateOf(selIdx == 0) }
            var advancedOpen by remember(layer.id, index, selIdx) { mutableStateOf(false) }
            val rsPrefix = if (rangeNodes.isEmpty()) "rangeSelector" else "rangeSelector[$selIdx]"
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardInset).padding(8.dp)) {
                Row(Modifier.fillMaxWidth().clickable { rangeOpen = !rangeOpen }, verticalAlignment = Alignment.CenterVertically) {
                    Text(if (rangeOpen) "▾" else "▸", color = CardDim, fontSize = 11.sp)
                    Spacer(Modifier.width(5.dp))
                    Text("Range Selector ${selIdx + 1}", color = CardText, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    if (rangeCount > 1) {
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).clickable {
                                state.removeRangeSelector(index, selIdx)
                                onActive(null)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("×", color = RemoveRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (rangeOpen) {
                    Spacer(Modifier.height(4.dp))
                    ScalarLeaf(state, layer, index, "$rsPrefix/start", "Start", "0", 0f, 100f, active, onActive, suffix = "%", percentUnits = false)
                    ScalarLeaf(state, layer, index, "$rsPrefix/end", "End", "100", 0f, 100f, active, onActive, suffix = "%", percentUnits = false)
                    ScalarLeaf(state, layer, index, "$rsPrefix/offset", "Offset", "0", -100f, 100f, active, onActive, suffix = "%", percentUnits = false)
                    Row(Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (advancedOpen) "▾" else "▸", color = CardDim, fontSize = 9.sp)
                        Spacer(Modifier.width(4.dp))
                        Text("Advanced", color = CardDim, fontSize = 9.sp, fontWeight = FontWeight.Medium)
                    }
                    if (advancedOpen) {
                        AdvancedSection(state, layer, index, selIdx, rangeCount > 1)
                    }
                }
            }
        }
        wigglyNodes.forEachIndexed { wIdx, wNode ->
            Spacer(Modifier.height(8.dp))
            WigglySelectorCard(state, layer, index, wIdx, wNode, active, onActive) {
                state.removeWigglySelector(index, wIdx)
                onActive(null)
            }
        }
        AnimatorProperties.forEach { property ->
            if (property.present(layer, index)) {
                Spacer(Modifier.height(6.dp))
                PropertyCard(state, layer, index, property, active, onActive) {
                    state.removeProperty(index, property)
                    onActive(null)
                }
            }
        }
    }
}

@Composable
private fun PropertyCard(
    state: EditorState,
    layer: Layer,
    index: Int,
    property: AnimProperty,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clipCard().background(CardBg).border(1.dp, CardLine, RoundedCornerShape(10.dp)).padding(8.dp)) {
        property.leaves.forEachIndexed { leafIndex, leaf ->
            if (leafIndex > 0) Spacer(Modifier.height(6.dp))
            if (leaf.color != null) {
                ColorLeaf(state, layer, index, leaf, active, onActive, if (leafIndex == 0) onRemove else null)
            } else if (leaf.choices.isNotEmpty()) {
                ChoiceLeaf(state, layer, index, leaf, active, onActive, if (leafIndex == 0) onRemove else null)
            } else if (leaf.axes.size == 1) {
                val axis = leaf.axes[0]
                ScalarLeaf(
                    state, layer, index, leaf.key,
                    if (property.leaves.size > 1) leaf.label else property.name,
                    leaf.default, axis.min, axis.max, active, onActive,
                    suffix = if (axis.percent) "%" else "",
                    percentUnits = axis.percent,
                    onRemove = if (leafIndex == 0) onRemove else null,
                )
            } else {
                val ref = animatorRef(index, leaf.key)
                val raw = layer.textAnimatorValue(index, leaf.key, leaf.default)
                val values = parseValues(raw, leaf)
                val latestRaw by rememberUpdatedState(raw)
                val latestValues by rememberUpdatedState(values)
                val latestOnActive by rememberUpdatedState(onActive)
                val shown = values.mapIndexed { i, value ->
                    val scaled = if (leaf.axes[i].percent) value * 100f else value
                    "${leaf.axes[i].name} ${numberText(scaled)}"
                }.joinToString("  ")
                LeafHead(state, layer, ref, property.name, shown, raw, active, onActive, if (leafIndex == 0) onRemove else null)
                leaf.axes.forEachIndexed { i, axis ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(axis.name, color = CardDim, fontSize = 9.sp, modifier = Modifier.width(12.dp))
                        ThinSlider(
                            values[i].coerceIn(axis.min, axis.max), { changed ->
                                val updated = latestValues.copyOf()
                                updated[i] = changed
                                val text = formatFloats(updated)
                                if (text != latestRaw) {
                                    latestOnActive(KeyTarget(ref, text))
                                    state.editSelected(ref) { it.withValue(ref, text) }
                                }
                            },
                            Modifier.weight(1f), valueRange = axis.min..axis.max,
                            active = Amber, inactive = CardLine, thumb = Amber,
                            onValueChangeFinished = { state.endGesture() },
                        )
                        val scaled = if (axis.percent) values[i] * 100f else values[i]
                        val suffix = if (axis.percent) "%" else ""
                        val numberOpenState = remember(i) { mutableStateOf(false) }
                        Box(
                            Modifier.width(46.dp).sizeIn(minHeight = 24.dp)
                                .clip(RoundedCornerShape(6.dp)).background(CardInset)
                                .clickable { numberOpenState.value = true }
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(numberText(scaled) + suffix, color = CardText, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                        }
                        if (numberOpenState.value) {
                            val isPercent = axis.percent
                            val dMin = if (isPercent) axis.min * 100f else axis.min
                            val dMax = if (isPercent) axis.max * 100f else axis.max
                            NumericInputDialog(
                                initial = scaled,
                                suffix = suffix,
                                min = dMin,
                                max = dMax,
                                onDismiss = { numberOpenState.value = false },
                                onConfirm = { entered ->
                                    val clamped = entered.coerceIn(dMin, dMax)
                                    val rawVal = if (isPercent) clamped / 100f else clamped
                                    val updated = latestValues.copyOf()
                                    updated[i] = rawVal
                                    val text = formatFloats(updated)
                                    if (text != latestRaw) {
                                        latestOnActive(KeyTarget(ref, text))
                                        state.editSelected { it.withValue(ref, text) }
                                    }
                                    numberOpenState.value = false
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScalarLeaf(
    state: EditorState,
    layer: Layer,
    index: Int,
    key: String,
    label: String,
    default: String,
    min: Float,
    max: Float,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
    suffix: String = "",
    percentUnits: Boolean = true,
    onRemove: (() -> Unit)? = null,
) {
    val ref = animatorRef(index, key)
    val raw = layer.textAnimatorValue(index, key, default)
    val value = raw.split(',').firstOrNull()?.trim()?.toFloatOrNull() ?: run {
        default.split(',').firstOrNull()?.trim()?.toFloatOrNull() ?: 0f
    }
    val latestRaw by rememberUpdatedState(raw)
    val latestOnActive by rememberUpdatedState(onActive)
    val percent = suffix == "%" && percentUnits
    val display = if (percent) value * 100f else value
    var numberOpen by remember(ref) { mutableStateOf(false) }
    LeafHead(state, layer, ref, label, numberText(display) + suffix, raw, active, onActive, onRemove, onValueClick = { numberOpen = true })
    ThinSlider(
        value.coerceIn(min, max), { changed ->
            val text = formatFloats(floatArrayOf(changed.coerceIn(min, max)))
            if (text != latestRaw) {
                latestOnActive(KeyTarget(ref, text))
                state.editSelected(ref) { it.withValue(ref, text) }
            }
        },
        Modifier.fillMaxWidth(), valueRange = min..max, active = Amber, inactive = CardLine, thumb = Amber,
        onValueChangeFinished = { state.endGesture() },
    )
    if (numberOpen) {
        val dMin = if (percent) min * 100f else min
        val dMax = if (percent) max * 100f else max
        NumericInputDialog(
            initial = display,
            suffix = suffix,
            min = dMin,
            max = dMax,
            onDismiss = { numberOpen = false },
            onConfirm = { entered ->
                val clamped = entered.coerceIn(dMin, dMax)
                val passed = if (percent) clamped / 100f else clamped
                val text = formatFloats(floatArrayOf(passed))
                if (text != latestRaw) {
                    latestOnActive(KeyTarget(ref, text))
                    state.editSelected { it.withValue(ref, text) }
                }
                numberOpen = false
            },
        )
    }
}

@Composable
private fun LeafHead(
    state: EditorState,
    layer: Layer,
    ref: PropRef,
    label: String,
    valueText: String,
    fallback: String,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
    onRemove: (() -> Unit)?,
    onValueClick: (() -> Unit)? = null,
) {
    val isActive = active?.ref == ref
    val keyed = layer.element(ref)?.children?.any { it.name == "kf" } == true
    val onKey = layer.onKeyframe(ref)
    Row(Modifier.fillMaxWidth().clickable { onActive(KeyTarget(ref, fallback)) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (isActive) Amber else CardDim, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (onValueClick != null) {
            Box(
                Modifier.sizeIn(minWidth = 32.dp, minHeight = 24.dp)
                    .clip(RoundedCornerShape(6.dp)).background(CardInset)
                    .clickable { onValueClick() }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(valueText, color = CardText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
            }
        } else {
            Text(valueText, color = CardText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier.size(22.dp).clip(CircleShape).clickable {
                val target = KeyTarget(ref, fallback)
                state.keyTarget = target
                onActive(target)
                state.toggleKeyframe()
            },
            contentAlignment = Alignment.Center,
        ) {
            PanelIcon(
                if (onKey) PanelIcons.KeyframeRemove else PanelIcons.Keyframe,
                if (onKey) Amber else if (keyed) Am.Accent else CardDim,
                size = 13.dp,
            )
        }
        if (onRemove != null) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).clickable { onRemove() },
                contentAlignment = Alignment.Center,
            ) {
                Text("×", color = RemoveRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ColorLeaf(
    state: EditorState,
    layer: Layer,
    index: Int,
    leaf: AnimLeaf,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
    onRemove: (() -> Unit)?,
) {
    val ref = animatorRef(index, leaf.key)
    val raw = layer.textAnimatorValue(index, leaf.key, leaf.default)
    val argb = argbOf(raw, leaf.color ?: 0xFFFFFFFF.toInt())
    val text = formatColor(argb).uppercase(Locale.US)
    LeafHead(state, layer, ref, leaf.label, text, formatColor(argb), active, onActive, onRemove)
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        ColourSwatch(argb, 28.dp) {
            onActive(KeyTarget(ref, formatColor(argb), "color"))
            state.fullColor = FullColor(argb) { colour, drag ->
                state.editSelected(if (drag) ref else null) { it.withValue(ref, formatColor(colour)) }
            }
        }
        Spacer(Modifier.width(8.dp))
        Text("Tap to change", color = CardDim, fontSize = 9.sp)
    }
}

@Composable
private fun ChoiceLeaf(
    state: EditorState,
    layer: Layer,
    index: Int,
    leaf: AnimLeaf,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
    onRemove: (() -> Unit)?,
) {
    val ref = animatorRef(index, leaf.key)
    val raw = layer.textAnimatorValue(index, leaf.key, leaf.default)
    val label = leaf.choices.firstOrNull { it.first == raw }?.second ?: raw
    LeafHead(state, layer, ref, leaf.label, label, leaf.default, active, onActive, onRemove)
    Spacer(Modifier.height(4.dp))
    ChoiceGrid(leaf.choices, raw) { chosen ->
        onActive(KeyTarget(ref, chosen))
        state.editSelected { it.withValue(ref, chosen) }
    }
}

@Composable
private fun AdvancedSection(state: EditorState, layer: Layer, index: Int, selectorIndex: Int, showMode: Boolean) {
    val selector = layer.textAnimatorNode(index)?.children?.filter { it.name == "rangeSelector" }?.getOrNull(selectorIndex)
    val basedOn = selector?.get("basedOn") ?: "Characters"
    val shape = selector?.get("shape") ?: "Square"
    val mode = selector?.get("mode") ?: SelectorCombineMode.Intersect.name
    val easeHigh = selector?.get("easeHigh")?.toFloatOrNull() ?: 0f
    val easeLow = selector?.get("easeLow")?.toFloatOrNull() ?: 0f
    val randomize = selector?.get("randomizeOrder") == "true"
    val seed = selector?.get("randomSeed")?.toFloatOrNull() ?: 0f
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, start = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (showMode) {
            Text("Mode", color = CardDim, fontSize = 9.sp, fontWeight = FontWeight.Medium)
            ChoiceGrid(
                SelectorCombineMode.entries.map { it.name to it.name },
                mode,
            ) { state.setRangeAttribute(index, selectorIndex, "mode", it) }
        }
        Text("Based On", color = CardDim, fontSize = 9.sp, fontWeight = FontWeight.Medium)
        ChoiceGrid(
            listOf(
                "Characters" to "Characters",
                "CharactersExcludingSpaces" to "No spaces",
                "Words" to "Words",
                "Lines" to "Lines",
            ),
            basedOn,
        ) { state.setRangeAttribute(index, selectorIndex, "basedOn", it) }
        Text("Shape", color = CardDim, fontSize = 9.sp, fontWeight = FontWeight.Medium)
        ChoiceGrid(
            listOf(
                "Square" to "Square",
                "RampUp" to "Ramp Up",
                "RampDown" to "Ramp Down",
                "Triangle" to "Triangle",
                "Round" to "Round",
                "Smooth" to "Smooth",
            ),
            shape,
        ) { state.setRangeAttribute(index, selectorIndex, "shape", it) }
        AdvancedSlider("Ease High", easeHigh, -100f..100f, onValueChangeFinished = { state.endGesture() }) { state.setRangeAttribute(index, selectorIndex, "easeHigh", formatFloats(floatArrayOf(it)), "text-animator-easeHigh-$selectorIndex") }
        AdvancedSlider("Ease Low", easeLow, -100f..100f, onValueChangeFinished = { state.endGesture() }) { state.setRangeAttribute(index, selectorIndex, "easeLow", formatFloats(floatArrayOf(it)), "text-animator-easeLow-$selectorIndex") }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Randomize Order", color = CardDim, fontSize = 10.sp, modifier = Modifier.weight(1f))
            PanelSwitch(randomize) { state.setRangeAttribute(index, selectorIndex, "randomizeOrder", if (it) "true" else "false") }
        }
        AdvancedSlider("Seed", seed, 0f..1000f, onValueChangeFinished = { state.endGesture() }) { state.setRangeAttribute(index, selectorIndex, "randomSeed", it.roundToInt().toString(), "text-animator-seed-$selectorIndex") }
    }
}

@Composable
private fun WigglySelectorCard(
    state: EditorState,
    layer: Layer,
    animIndex: Int,
    wigglyIndex: Int,
    node: XmlNode,
    active: KeyTarget?,
    onActive: (KeyTarget?) -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember(layer.id, animIndex, wigglyIndex) { mutableStateOf(true) }
    val prefix = "wigglySelector[$wigglyIndex]"
    val mode = node["mode"] ?: SelectorCombineMode.Intersect.name
    val lockDim = node["lockDimensions"] == "true"
    val seed = node["randomSeed"]?.toFloatOrNull() ?: 0f
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardInset).padding(8.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) "▾" else "▸", color = CardDim, fontSize = 11.sp)
            Spacer(Modifier.width(5.dp))
            Text("Wiggly Selector ${wigglyIndex + 1}", color = CardText, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Box(
                Modifier.size(22.dp).clip(CircleShape).clickable { onRemove() },
                contentAlignment = Alignment.Center,
            ) {
                Text("×", color = RemoveRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (open) {
            Spacer(Modifier.height(6.dp))
            Text("Wiggle Mode", color = CardDim, fontSize = 9.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            ChoiceGrid(SelectorCombineMode.entries.map { it.name to it.name }, mode) {
                state.setWigglyAttribute(animIndex, wigglyIndex, "mode", it)
            }
            Spacer(Modifier.height(4.dp))
            ScalarLeaf(state, layer, animIndex, "$prefix/maxAmount", "Max Amount", "100", -200f, 200f, active, onActive, suffix = "%", percentUnits = false)
            ScalarLeaf(state, layer, animIndex, "$prefix/minAmount", "Min Amount", "-100", -200f, 200f, active, onActive, suffix = "%", percentUnits = false)
            ScalarLeaf(state, layer, animIndex, "$prefix/wigglesPerSecond", "Wiggles/Second", "2", 0f, 30f, active, onActive)
            ScalarLeaf(state, layer, animIndex, "$prefix/correlation", "Correlation", "50", 0f, 100f, active, onActive, suffix = "%", percentUnits = false)
            ScalarLeaf(state, layer, animIndex, "$prefix/temporalPhase", "Temporal Phase", "0", -3600f, 3600f, active, onActive, suffix = "°", percentUnits = false)
            ScalarLeaf(state, layer, animIndex, "$prefix/spatialPhase", "Spatial Phase", "0", -3600f, 3600f, active, onActive, suffix = "°", percentUnits = false)
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Lock Dimensions", color = CardDim, fontSize = 10.sp, modifier = Modifier.weight(1f))
                PanelSwitch(lockDim) { state.setWigglyAttribute(animIndex, wigglyIndex, "lockDimensions", if (it) "true" else "false") }
            }
            AdvancedSlider("Random Seed", seed, 0f..10000f, onValueChangeFinished = { state.endGesture() }) {
                state.setWigglyAttribute(animIndex, wigglyIndex, "randomSeed", it.roundToInt().toString(), "wiggly-seed-$animIndex-$wigglyIndex")
            }
        }
    }
}

@Composable
private fun ChoiceGrid(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { (value, label) ->
                    val chosen = value == selected
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(7.dp)).background(if (chosen) Am.Accent else CardBg)
                            .clickable { onSelect(value) }.padding(vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = if (chosen) Am.OnAccent else CardDim, fontSize = 9.sp, maxLines = 1)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AdvancedSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onValueChangeFinished: () -> Unit = {}, onChange: (Float) -> Unit) {
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onChange)
    var numberOpen by remember(value) { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = CardDim, fontSize = 9.sp, modifier = Modifier.weight(1f))
            Box(
                Modifier.sizeIn(minWidth = 28.dp, minHeight = 20.dp)
                    .clip(RoundedCornerShape(6.dp)).background(CardInset)
                    .clickable { numberOpen = true }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(numberText(value), color = CardText, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
            }
        }
        ThinSlider(
            value.coerceIn(range),
            { changed ->
                if (changed != latestValue) latestOnChange(changed)
            },
            Modifier.fillMaxWidth(), valueRange = range,
            active = Amber, inactive = CardLine, thumb = Amber,
            onValueChangeFinished = onValueChangeFinished,
        )
    }
    if (numberOpen) {
        NumericInputDialog(
            initial = value,
            suffix = "",
            min = range.start,
            max = range.endInclusive,
            onDismiss = { numberOpen = false },
            onConfirm = { entered ->
                val clamped = entered.coerceIn(range)
                if (clamped != value) {
                    latestOnChange(clamped)
                    onValueChangeFinished()
                }
                numberOpen = false
            },
        )
    }
}

@Composable
private fun BarButton(label: String, accent: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier.clip(shape).background(if (accent) Am.Accent else CardBg)
            .border(1.dp, if (accent) Am.Accent else CardLine, shape).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (accent) Am.OnAccent else CardText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun AnimateSheet(perChar3D: Boolean, onDismiss: () -> Unit, onPick: (AnimateSheetAction) -> Unit) {
    val entries: List<Triple<String, String?, () -> Unit>> = buildList {
        add(Triple("Range Selector", "+ Selector") { onPick(AnimateSheetAction.AddRangeSelector) })
        add(Triple("Wiggly Selector", "+ Wiggle") { onPick(AnimateSheetAction.AddWigglySelector) })
        add(Triple("Enable Per-character 3D", if (perChar3D) "ON" else "OFF") { onPick(AnimateSheetAction.TogglePerChar3D) })
        AnimatorProperties.forEach { prop ->
            add(Triple(prop.name, null) { onPick(AnimateSheetAction.PropertyItem(prop)) })
        }
    }
    SheetDialog(onDismiss) {
        SheetHandle()
        Spacer(Modifier.height(10.dp))
        Text("+ Animate", color = CardText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text("Add a selector, toggle 3D, or add a property", color = CardDim, fontSize = 10.sp)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            entries.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (title, badge, action) ->
                        Row(
                            Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(9.dp)).background(CardInset)
                                .border(1.dp, if (badge == "ON") Am.Accent else CardLine, RoundedCornerShape(9.dp))
                                .clickable(onClick = action)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(title, color = CardText, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, maxLines = 2, modifier = Modifier.weight(1f))
                            if (badge != null) {
                                Text(badge, color = if (badge == "ON") Am.Accent else CardDim, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun PresetSheet(onDismiss: () -> Unit, onPick: (TextPreset) -> Unit) {
    val context = LocalContext.current
    var rev by remember { mutableIntStateOf(0) }
    val allPresets = remember(rev) { TextPresetStore.list(context) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<TextPreset?>(null) }
    var sharing by remember { mutableStateOf<TextPreset?>(null) }
    var importing by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val matches = allPresets.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
    SheetDialog(onDismiss) {
        SheetHandle()
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Text Presets", color = CardText, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).background(CardInset).border(1.dp, CardLine, RoundedCornerShape(8.dp))
                    .clickable { importing = true }.padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Import Preset", color = Am.AccentLit, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search presets", color = CardDim, fontSize = 11.sp) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = CardText,
                unfocusedTextColor = CardText,
                cursorColor = Amber,
                focusedBorderColor = Amber,
                unfocusedBorderColor = CardLine,
                focusedContainerColor = CardInset,
                unfocusedContainerColor = CardInset,
            ),
        )
        Spacer(Modifier.height(8.dp))
        Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState())) {
            TextPresetCategories.forEach { category ->
                val presets = matches.filter { it.category == category }
                if (presets.isNotEmpty()) {
                    Text(
                        category.uppercase(Locale.US), color = Am.AccentLit, fontSize = 9.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    )
                    presets.forEach { preset ->
                        PresetRow(
                            preset = preset,
                            hasOverride = preset.isBuiltIn && TextPresetStore.isOverridden(context, preset.id),
                            menuOpen = menuFor == preset.id,
                            onMenuToggle = { menuFor = if (menuFor == preset.id) null else preset.id },
                            onMenuDismiss = { menuFor = null },
                            onClick = { onPick(preset) },
                            onEdit = { editing = preset },
                            onShare = { sharing = preset },
                            onDuplicate = {
                                TextPresetStore.saveAsNew(context, preset, "${preset.name} Copy")
                                rev++
                            },
                            onReset = {
                                TextPresetStore.reset(context, preset.id)
                                rev++
                            },
                            onDelete = {
                                TextPresetStore.deleteCustom(context, preset.id)
                                rev++
                            },
                        )
                    }
                }
            }
            val uncategorized = matches.filter { it.category !in TextPresetCategories }
            if (uncategorized.isNotEmpty()) {
                Text(
                    "CUSTOM", color = Am.AccentLit, fontSize = 9.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                uncategorized.forEach { preset ->
                    PresetRow(
                        preset = preset,
                        hasOverride = preset.isBuiltIn && TextPresetStore.isOverridden(context, preset.id),
                        menuOpen = menuFor == preset.id,
                        onMenuToggle = { menuFor = if (menuFor == preset.id) null else preset.id },
                        onMenuDismiss = { menuFor = null },
                        onClick = { onPick(preset) },
                        onEdit = { editing = preset },
                        onShare = { sharing = preset },
                        onDuplicate = {
                            TextPresetStore.saveAsNew(context, preset, "${preset.name} Copy")
                            rev++
                        },
                        onReset = {
                            TextPresetStore.reset(context, preset.id)
                            rev++
                        },
                        onDelete = {
                            TextPresetStore.deleteCustom(context, preset.id)
                            rev++
                        },
                    )
                }
            }
            if (matches.isEmpty()) {
                Text("No presets found", color = CardDim, fontSize = 11.sp, modifier = Modifier.padding(8.dp))
            }
        }
    }
    editing?.let { target ->
        TextPresetEditorSheet(
            preset = target,
            hasOverride = target.isBuiltIn && TextPresetStore.isOverridden(context, target.id),
            onDismiss = { editing = null },
            onSave = { updated ->
                TextPresetStore.save(context, updated)
                editing = null
                rev++
            },
            onSaveAsNew = { updated, newName ->
                TextPresetStore.saveAsNew(context, updated, newName)
                editing = null
                rev++
            },
            onReset = {
                TextPresetStore.reset(context, target.id)
                editing = null
                rev++
            },
        )
    }
    sharing?.let { target ->
        SharePresetDialog(target.name, exportTextPresetJson(target)) { sharing = null }
    }
    if (importing) {
        ImportPresetDialog(
            onDismiss = { importing = false },
            onImported = {
                importing = false
                rev++
            },
        )
    }
}

@Composable
private fun PresetRow(
    preset: TextPreset,
    hasOverride: Boolean,
    menuOpen: Boolean,
    onMenuToggle: () -> Unit,
    onMenuDismiss: () -> Unit,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDuplicate: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(8.dp)).background(CardInset)
            .clickable(onClick = onClick).padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(preset.name, color = CardText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (preset.perCharacter3D) {
            Spacer(Modifier.width(6.dp))
            Text("3D", color = Amber, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onEdit),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PanelIcons.Edit, "Edit preset", Modifier.size(14.dp), tint = CardDim)
        }
        Box(
            Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onMenuToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PanelIcons.More, "More options", Modifier.size(16.dp), tint = CardDim)
            Presence(menuOpen) {
                MenuPopup(DropOrRise, onMenuDismiss) {
                    MenuRow("Edit") { onMenuDismiss(); onEdit() }
                    MenuRow("Share / Export") { onMenuDismiss(); onShare() }
                    MenuRow("Duplicate") { onMenuDismiss(); onDuplicate() }
                    if (hasOverride) {
                        MenuRow("Reset to Default") { onMenuDismiss(); onReset() }
                    } else if (!preset.isBuiltIn) {
                        MenuRow("Delete") { onMenuDismiss(); onDelete() }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SheetDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color(0xB3000000)).clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(CardBg)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun SheetHandle() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.width(34.dp).height(4.dp).clip(CircleShape).background(CardLine))
    }
}

@Composable
private fun NumericInputDialog(
    initial: Float,
    suffix: String,
    min: Float,
    max: Float,
    onDismiss: () -> Unit,
    onConfirm: (Float) -> Unit,
) {
    val initialText = initial.toString().trimEnd('0').trimEnd('.')
    var text by remember { mutableStateOf(TextFieldValue(initialText, TextRange(0, initialText.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val ink = Am.OnDark
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Enter value ($min – $max)$suffix", color = ink, fontSize = 12.sp) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = text,
                    onValueChange = { nv ->
                        val filtered = nv.text.filter { it.isDigit() || it == '-' || it == '.' }
                        text = nv.copy(text = filtered)
                    },
                    modifier = Modifier.weight(1f).focusRequester(focus).clip(RoundedCornerShape(6.dp)).background(Am.Panel).padding(12.dp),
                    textStyle = TextStyle(color = ink, fontSize = 16.sp, fontFamily = FontFamily.Monospace).withUiFont(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val v = text.text.toFloatOrNull()
                        if (v != null) onConfirm(v)
                    }),
                    cursorBrush = SolidColor(Am.Accent),
                )
                if (suffix.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(suffix, color = ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = {
            DialogPill("OK", editor = true) {
                val v = text.text.toFloatOrNull()
                if (v != null) onConfirm(v) else onDismiss()
            }
        },
        dismissButton = { DialogPill("Cancel", primary = false, editor = true, onClick = onDismiss) },
        containerColor = Am.Field,
    )
}

private fun Modifier.clipCard(): Modifier = clip(RoundedCornerShape(10.dp))

private fun AnimProperty.present(layer: Layer, index: Int): Boolean =
    leaves.any { layer.hasTextAnimatorValue(index, it.key) }

private fun defaultTarget(layer: Layer, index: Int): KeyTarget {
    for (property in AnimatorProperties) {
        for (leaf in property.leaves) {
            if (layer.hasTextAnimatorValue(index, leaf.key)) return KeyTarget(animatorRef(index, leaf.key), leaf.default)
        }
    }
    return KeyTarget(animatorRef(index, "rangeSelector/offset"), layer.textAnimatorValue(index, "rangeSelector/offset", "0"))
}

private fun parseValues(raw: String, leaf: AnimLeaf): FloatArray {
    val parts = raw.split(',').mapNotNull { it.trim().toFloatOrNull() }
    return FloatArray(leaf.axes.size) { i -> parts.getOrNull(i) ?: leaf.axes[i].fallback }
}

private fun argbOf(raw: String, fallback: Int): Int {
    parseColor(raw)?.let { return it }
    val hex = raw.removePrefix("#")
    val value = hex.toLongOrNull(16) ?: return fallback
    return (if (hex.length <= 6) value or 0xFF000000L else value).toInt()
}

private fun numberText(value: Float): String {
    if (!value.isFinite()) return "0"
    val rounded = (value * 100f).roundToInt() / 100f
    return if (abs(rounded - rounded.roundToInt()) < 0.001f) rounded.roundToInt().toString()
    else String.format(Locale.US, "%.2f", rounded)
}

private fun EditorState.addProperty(index: Int, property: AnimProperty) {
    editSelected { layer ->
        val withAnimator = if (layer.textAnimators.isEmpty()) layer.withTextAnimators(listOf(TextAnimator())) else layer
        val target = index.coerceIn(0, withAnimator.textAnimators.lastIndex)
        val node = withAnimator.textAnimatorNode(target) ?: XmlNode("textAnimator")
        val updated = node.copy(children = node.children.filterNot { child -> property.leaves.any { it.key == child.name } } + property.leaves.map { XmlNode(it.key, mapOf("value" to it.default)) })
        withAnimator.withTextAnimatorNode(target) { updated }
    }
}

private fun EditorState.removeProperty(index: Int, property: AnimProperty) {
    editSelected { layer ->
        layer.withTextAnimatorNode(index) { node ->
            node.copy(children = node.children.filterNot { child -> property.leaves.any { it.key == child.name } })
        }
    }
}

private fun EditorState.addRangeSelector(index: Int) {
    editSelected { layer ->
        val withAnimator = if (layer.textAnimators.isEmpty()) layer.withTextAnimators(listOf(TextAnimator())) else layer
        val target = index.coerceIn(0, withAnimator.textAnimators.lastIndex)
        withAnimator.withTextAnimatorNode(target) { node ->
            val fresh = XmlNode(
                "rangeSelector",
                mapOf(
                    "basedOn" to "Characters",
                    "shape" to "Square",
                    "easeHigh" to "0.000000",
                    "easeLow" to "0.000000",
                    "randomizeOrder" to "false",
                    "randomSeed" to "0",
                    "mode" to SelectorCombineMode.Intersect.name,
                ),
                listOf(
                    XmlNode("start", mapOf("value" to "0.000000")),
                    XmlNode("end", mapOf("value" to "100.000000")),
                    XmlNode("offset", mapOf("value" to "0.000000")),
                ),
            )
            node.copy(children = node.children + fresh)
        }
    }
}

private fun EditorState.removeRangeSelector(index: Int, selectorIndex: Int) {
    editSelected { layer ->
        layer.withTextAnimatorNode(index) { node ->
            var seen = -1
            node.copy(children = node.children.filterNot { it.name == "rangeSelector" && ++seen == selectorIndex })
        }
    }
}

private fun EditorState.addWigglySelector(index: Int) {
    editSelected { layer ->
        val withAnimator = if (layer.textAnimators.isEmpty()) layer.withTextAnimators(listOf(TextAnimator())) else layer
        val target = index.coerceIn(0, withAnimator.textAnimators.lastIndex)
        val fresh = WigglySelector()
        val wNode = XmlNode(
            "wigglySelector",
            mapOf(
                "mode" to fresh.mode.name,
                "lockDimensions" to if (fresh.lockDimensions) "true" else "false",
                "randomSeed" to fresh.randomSeed.toString(),
            ),
            listOf(
                XmlNode("maxAmount", mapOf("value" to formatFloats(floatArrayOf(fresh.maxAmount)))),
                XmlNode("minAmount", mapOf("value" to formatFloats(floatArrayOf(fresh.minAmount)))),
                XmlNode("wigglesPerSecond", mapOf("value" to formatFloats(floatArrayOf(fresh.wigglesPerSecond)))),
                XmlNode("correlation", mapOf("value" to formatFloats(floatArrayOf(fresh.correlation)))),
                XmlNode("temporalPhase", mapOf("value" to formatFloats(floatArrayOf(fresh.temporalPhase)))),
                XmlNode("spatialPhase", mapOf("value" to formatFloats(floatArrayOf(fresh.spatialPhase)))),
            ),
        )
        withAnimator.withTextAnimatorNode(target) { node ->
            node.copy(children = node.children + wNode)
        }
    }
}

private fun EditorState.removeWigglySelector(index: Int, wigglyIndex: Int) {
    editSelected { layer ->
        layer.withTextAnimatorNode(index) { node ->
            var seen = -1
            node.copy(children = node.children.filterNot { it.name == "wigglySelector" && ++seen == wigglyIndex })
        }
    }
}

private fun EditorState.setRangeAttribute(index: Int, selectorIndex: Int, key: String, value: String, editKey: Any? = null) {
    editSelected(editKey) { layer ->
        layer.withTextAnimatorNode(index) { node ->
            var seen = -1
            val updated = node.children.map { child ->
                if (child.name == "rangeSelector" && ++seen == selectorIndex) child.with(key, value) else child
            }
            if (seen < 0 && selectorIndex == 0) {
                node.withChild("rangeSelector", XmlNode("rangeSelector").with(key, value))
            } else {
                node.copy(children = updated)
            }
        }
    }
}

private fun EditorState.setWigglyAttribute(index: Int, wigglyIndex: Int, key: String, value: String, editKey: Any? = null) {
    editSelected(editKey) { layer ->
        layer.withTextAnimatorNode(index) { node ->
            var seen = -1
            node.copy(children = node.children.map { child ->
                if (child.name == "wigglySelector" && ++seen == wigglyIndex) child.with(key, value) else child
            })
        }
    }
}
