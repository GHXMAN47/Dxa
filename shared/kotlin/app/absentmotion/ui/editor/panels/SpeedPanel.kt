package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.font.FontWeight
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.KeyTarget
import app.absentmotion.editor.applySpeedCurve
import app.absentmotion.editor.applyTimeRemapPreset
import app.absentmotion.editor.convertTimeRemap
import app.absentmotion.editor.fitVideoEnd
import app.absentmotion.editor.fitVideoStart
import app.absentmotion.editor.gotoSpeedKeyframe
import app.absentmotion.editor.hasSpeedKeyframe
import app.absentmotion.editor.reverseRemap
import app.absentmotion.editor.setVideoSpeed
import app.absentmotion.editor.setVideoSpeedAtPlayhead
import app.absentmotion.editor.toggleKeyframe
import app.absentmotion.editor.toggleReverse
import app.absentmotion.editor.turnOffRemap
import app.absentmotion.editor.turnOnRemap
import app.absentmotion.library.AeTimeRemapPresets
import app.absentmotion.library.CustomTimeRemapPresetStore
import app.absentmotion.library.TimeRemapPreset
import app.absentmotion.library.extractTimeRemapKeys
import app.absentmotion.model.FASTEST_SPEED
import app.absentmotion.model.Layer
import app.absentmotion.model.RemapRef
import app.absentmotion.model.SpeedRef
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.remapped
import app.absentmotion.model.remappedLocalMs
import app.absentmotion.model.SLOWEST_SPEED
import app.absentmotion.model.SPEED_UI_MAX
import app.absentmotion.model.SPEED_UI_MIN
import app.absentmotion.model.flatCurve
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.normalSpeed
import app.absentmotion.model.layerSpeed
import app.absentmotion.model.mediaTimed
import app.absentmotion.model.rulerTick
import app.absentmotion.model.speedCurve
import app.absentmotion.model.speedable
import app.absentmotion.model.steppedSpeed
import app.absentmotion.model.tickSpeed
import app.absentmotion.platform.BackHandler
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.editor.RecordingKeyframeButton
import app.absentmotion.ui.editor.effects.AiSmoothDialog
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Swap
import app.absentmotion.ui.theme.animatedColor
import app.absentmotion.ui.theme.fadeBackground
import kotlin.math.roundToInt
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import app.absentmotion.ui.HoldName
import app.absentmotion.ai.AiAction
import app.absentmotion.ai.AiKind
import app.absentmotion.ai.AiTools
import app.absentmotion.ai.aiMarks
import app.absentmotion.editor.moveLayerStartToPlayhead
import app.absentmotion.editor.moveLayerEndToPlayhead
import app.absentmotion.editor.trimLayerStartToPlayhead
import app.absentmotion.editor.trimLayerEndToPlayhead

@Composable
fun SpeedPanel(state: EditorState, layer: Layer, modifier: Modifier = Modifier) {
    val ai = state.aiTools
    val context = LocalContext.current
    val video = layer.mediaFill?.video == true
    val speedable = layer.speedable
    val timed = layer.mediaTimed
    val keyframed = layer.node.child("speedMap")?.isKeyframed == true
    val remapped = layer.remapped
    var tab by remember(layer.id) { mutableIntStateOf(if (remapped && speedable) 2 else if (keyframed) 1 else 0) }
    var customRev by remember { mutableIntStateOf(0) }
    val customPresets = remember(customRev) { CustomTimeRemapPresetStore.list(context) }
    SideEffect { state.keyTarget = KeyTarget(SpeedRef, "1.000000") }
    DisposableEffect(Unit) {
        onDispose {
            state.speedGraphOpen = false
            state.speedPresetsOpen = false
        }
    }
    if (state.easingOpen) {
        EasingPanel(state, modifier)
        return
    }
    BackHandler(state.speedGraphOpen) { state.speedGraphOpen = false }
    if (state.speedGraphOpen) {
        val curve = layer.speedCurve() ?: flatCurve(layer.normalSpeed().coerceIn(SPEED_UI_MIN, SPEED_UI_MAX))
        SpeedCurveEditor(state, layer, ai, curve, { state.speedGraphOpen = false }, modifier)
        return
    }

    // For non-speedable layers (Image, Shape, Adjustment, etc.), we still show NormalSpeed tab for duration scaling
    // but hide the Curve/Remap tabs
    val showTabs = speedable || timed

    // Usable states for the 4 timing buttons
    val playheadMs = state.sampleMs
    val layerStart = layer.startTime
    val layerEnd = layer.endTime
    val layerDuration = layerEnd - layerStart
    val minDuration = 1
    val canMoveStart = playheadMs != layerStart && playheadMs >= 0
    val canTrimStart = playheadMs < layerEnd - minDuration && playheadMs > layerStart
    val canTrimEnd = playheadMs > layerStart + minDuration && playheadMs < layerEnd
    val canMoveEnd = playheadMs != layerEnd

    val usable = listOf(state.sampleMs < layerStart, state.sampleMs in (layerStart + 1) until layerEnd,
        state.sampleMs in (layerStart + 1) until layerEnd, state.sampleMs > layerEnd)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 15.dp, end = 15.dp, top = 8.dp).fillMaxWidth().height(30.dp)) {
            RetimeButtons(state, usable, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(6.dp))
        if (showTabs) {
            val locked = remapped && speedable
            if (locked && tab != 2) SideEffect { tab = 2 }
            SpeedTabs(tab, 3, Modifier.align(Alignment.CenterHorizontally), locked) { tab = it }
            Swap(tab, Modifier.fillMaxWidth().weight(1f), rise = 0.dp) {
                when (tab) {
                    1 -> CurvePresets(state, layer, Modifier.fillMaxSize()) { points ->
                        state.applySpeedCurve(points)
                        state.speedGraphOpen = true
                    }
                    2 -> RemapTime(state, layer, Modifier.fillMaxSize())
                    else -> NormalSpeed(state, layer, Modifier.fillMaxSize())
                }
            }
        } else {
            // For non-speedable layers, just show NormalSpeed
            NormalSpeed(state, layer, Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(6.dp))
        SpeedActionBar(state, layer, ai, keyframed)
        Spacer(Modifier.height(6.dp))

        // AMZ-Style 4 Timing Buttons (available on ALL layers including Image, Shape, Text, Adjustment)
        TimingButtonBar(state, layer, playheadMs, canMoveStart, canTrimStart, canTrimEnd, canMoveEnd)
        Spacer(Modifier.height(6.dp))
    }
    if (state.speedPresetsOpen) {
        TimeRemapPresetsDialog(
            layer = layer,
            customPresets = customPresets,
            onApply = { preset ->
                state.applyTimeRemapPreset(preset)
                state.speedPresetsOpen = false
            },
            onSaveCurrent = { name ->
                val keys = layer.extractTimeRemapKeys()
                if (keys.isNotEmpty()) {
                    CustomTimeRemapPresetStore.save(context, name, keys)
                    customRev++
                }
            },
            onRenameCustom = { id, newName ->
                CustomTimeRemapPresetStore.rename(context, id, newName)
                customRev++
            },
            onDeleteCustom = { id ->
                CustomTimeRemapPresetStore.delete(context, id)
                customRev++
            },
            onDismiss = { state.speedPresetsOpen = false },
        )
    }
    AiSmoothDialog(ai, state.scene)
}

// 4 AMZ-Style Timing Buttons at bottom of SpeedPanel
@Composable
private fun TimingButtonBar(
    state: EditorState,
    layer: Layer,
    playheadMs: Int,
    canMoveStart: Boolean,
    canTrimStart: Boolean,
    canTrimEnd: Boolean,
    canMoveEnd: Boolean
) {
    val icons = listOf(
        PanelIcons.MoveStartToPlayhead,
        PanelIcons.TrimStartToPlayhead,
        PanelIcons.TrimEndToPlayhead,
        PanelIcons.MoveEndToPlayhead
    )
    val labels = listOf(
        R.string.a11y_move_start_to_playhead,
        R.string.a11y_trim_start_to_playhead,
        R.string.a11y_trim_end_to_playhead,
        R.string.a11y_move_end_to_playhead
    )
    val enabled = listOf(canMoveStart, canTrimStart, canTrimEnd, canMoveEnd)
    val actions = listOf(
        { state.moveLayerStartToPlayhead() },
        { state.trimLayerStartToPlayhead() },
        { state.trimLayerEndToPlayhead() },
        { state.moveLayerEndToPlayhead() }
    )

    Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(36.dp), Arrangement.spacedBy(4.dp)) {
        for (i in 0..3) {
            val first = i == 0
            val last = i == 3
            val shape = RoundedCornerShape(
                topStart = if (first) 4.dp else 0.dp,
                bottomStart = if (first) 4.dp else 0.dp,
                topEnd = if (last) 4.dp else 0.dp,
                bottomEnd = if (last) 4.dp else 0.dp
            )
            val isEnabled = enabled[i]
            val contentDesc = stringResource(labels[i])
            Box(
                Modifier.weight(1f).fillMaxHeight().alpha(if (isEnabled) 1f else 0.35f)
                    .clip(shape).background(Am.Button).clickable(enabled = isEnabled, onClick = actions[i]).semantics { contentDescription = contentDesc },
                Alignment.Center
            ) {
                PanelIcon(icons[i], Am.OnDark, size = 20.dp, description = contentDesc)
                HoldName(contentDesc)
            }
        }
    }
}

@Composable
private fun SpeedTabs(current: Int, count: Int, modifier: Modifier, locked: Boolean, choose: (Int) -> Unit) {
    Row(modifier.height(28.dp).clip(PanelShape).background(Am.Field)) {
        for (option in 0 until count) {
            val chosen = option == current
            val usable = !locked || option == 2
            Box(
                Modifier.width(92.dp).fillMaxHeight().alpha(if (usable) 1f else 0.35f).clip(PanelShape).fadeBackground(chosen, PanelDark)
                    .semantics { selected = chosen }.clickable(enabled = usable, role = Role.Tab) { choose(option) },
                Alignment.Center,
            ) {
                Text(stringResource(SpeedTabNames[option]), Modifier.padding(horizontal = 3.dp), color = animatedColor(if (chosen) Am.Accent else Am.OnDark),
                    maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(8.sp, 12.5.sp, 0.5.sp))
            }
        }
    }
}

private val SpeedTabNames = listOf(R.string.speed_normal, R.string.speed_curve, R.string.speed_remap)

@Composable
private fun RemapTime(state: EditorState, layer: Layer, modifier: Modifier) {
    if (!layer.remapped) {
        Column(modifier.padding(horizontal = 24.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Text(stringResource(R.string.remap_about), Modifier.weight(1f, fill = false), color = Am.OnDarkDim, textAlign = TextAlign.Center, autoSize = TextAutoSize.StepBased(9.sp, 13.sp, 0.5.sp))
            RampChip(stringResource(R.string.remap_turn_on), true, modifier = Modifier.height(36.dp)) { state.turnOnRemap() }
        }
        return
    }
    val local = (state.sampleMs - layer.startTime).coerceIn(0, (layer.endTime - layer.startTime).coerceAtLeast(0))
    val video = layer.mediaFill?.video == true
    val timing = VideoTiming(layer)
    val (seconds, longest, label) = if (video) {
        val mediaMs = timing.mediaMs(local.toDouble())
        val maxMs = (layer.mediaFill?.let { state.scene.media(it.uri)?.duration } ?: 0L) / 1_000_000.0
        Triple((mediaMs / 1000.0).toFloat(), maxMs.coerceAtLeast(mediaMs / 1_000_000.0).toFloat(), stringResource(R.string.remap_clip_time))
    } else {
        val remappedMs = layer.remappedLocalMs(local.toDouble()) ?: local.toDouble()
        val maxMs = (layer.endTime - layer.startTime).toDouble()
        Triple((remappedMs / 1000.0).toFloat(), (maxMs / 1000.0).coerceAtLeast(remappedMs / 1_000_000.0).toFloat(), stringResource(R.string.remap_layer_time))
    }
    Column(modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.padding(horizontal = 15.dp), color = Am.OnDarkDim, fontSize = 12.sp)
        Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            EffectRuler(seconds, 1f / state.scene.fps, 0f, longest, true, {}, { v -> state.setNumber(RemapRef, v.coerceIn(0f, longest), "remap") }, state::endGesture,
                Modifier.weight(1f).fillMaxHeight(), null, state.settings.vibration)
            Box(
                Modifier.padding(start = 8.dp).width(88.dp).height(40.dp).clip(PanelShape).background(Am.Field)
                    .typeOnDoubleTap(role = Role.Button) { state.askNumber(label, seconds, "s", 0f, longest) { state.setNumber(RemapRef, it); state.endGesture() } }
                    .padding(horizontal = 8.dp),
                Alignment.CenterEnd,
            ) { Text(formatFixed(seconds, 2) + "s", color = Am.OnDark, fontSize = 13.sp, maxLines = 1) }
        }
        Row(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 15.dp), Arrangement.spacedBy(6.dp)) {
            RampChip(stringResource(R.string.remap_reverse), true) { state.reverseRemap() }
            RampChip(stringResource(R.string.remap_turn_off), true) { state.turnOffRemap() }
        }
    }
}

@Composable
private fun NormalSpeed(state: EditorState, layer: Layer, modifier: Modifier) {
    val timed = layer.mediaTimed
    val keyframed = layer.node.child("speedMap")?.isKeyframed == true
    val speed = remember(layer.node, state.sampleMs) {
        when {
            !timed -> layer.layerSpeed().coerceIn(SPEED_UI_MIN, SPEED_UI_MAX)
            keyframed -> VideoTiming(layer).speed((state.sampleMs - layer.startTime).toDouble().coerceAtLeast(0.0)).coerceIn(0f, FASTEST_SPEED)
            else -> layer.normalSpeed().coerceIn(SPEED_UI_MIN, SPEED_UI_MAX)
        }
    }
    val speedLabel = stringResource(R.string.a11y_speed)
    val shown = speed.coerceIn(if (keyframed) 0f else SPEED_UI_MIN, SPEED_UI_MAX)

    Column(modifier.padding(top = 6.dp)) {
        Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
                val low = if (keyframed) SLOWEST_SPEED else SPEED_UI_MIN
                val minTick = rulerTick(low)
                val maxTick = rulerTick(SPEED_UI_MAX).coerceAtLeast(minTick + 1)
                val held = remember { arrayOfNulls<Layer>(1) }
                EffectRuler(rulerTick(shown.coerceAtLeast(low)).toFloat(), 1f, minTick.toFloat(), maxTick.toFloat(), true,
                    { held[0] = state.selected },
                    { tick ->
                        val value = tickSpeed(tick.roundToInt()).coerceIn(low, SPEED_UI_MAX)
                        held[0]?.let { if (keyframed) state.setVideoSpeedAtPlayhead(value, it) else state.setVideoSpeed(steppedSpeed(value), it) }
                    },
                    state::endGesture,
                    Modifier.fillMaxSize(), rulerTick(1f).toFloat(), state.settings.vibration)
                Text(formatFixed(shown, 2) + "x", Modifier.align(Alignment.Center).clip(RoundedCornerShape(4.dp)).background(Am.Panel.copy(alpha = 0.92f)).padding(horizontal = 6.dp, vertical = 1.dp),
                    color = Am.OnDark, fontSize = 12.sp, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
            }
            SpeedValue(shown, Modifier.padding(start = 8.dp).width(88.dp).height(38.dp)) {
                state.askNumber(speedLabel, shown, "x", if (keyframed) 0f else SPEED_UI_MIN, SPEED_UI_MAX) { v ->
                    state.selected?.let {
                        if (keyframed) state.setVideoSpeedAtPlayhead(v.coerceIn(0f, SPEED_UI_MAX), it)
                        else state.setVideoSpeed(v.coerceIn(SPEED_UI_MIN, SPEED_UI_MAX), it)
                        state.endGesture()
                    }
                }
            }
        }
        if (timed && keyframed) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(30.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                RampChip("< Prev", state.hasSpeedKeyframe(-1), modifier = Modifier.weight(1f)) { state.gotoSpeedKeyframe(-1) }
                RecordingKeyframeButton(state, Modifier.size(30.dp), true, { state.toggleKeyframe() }) {
                    PanelIcon(PanelIcons.Keyframe, Am.OnDark, size = 17.dp, description = stringResource(R.string.a11y_add_keyframe))
                }
                RampChip("Next >", state.hasSpeedKeyframe(1), modifier = Modifier.weight(1f)) { state.gotoSpeedKeyframe(1) }
                RampChip("Graph", true, state.easingOpen, Modifier.weight(1f)) {
                    if (layer.easing(SpeedRef) != null) state.easingOpen = true else state.hintEasing(layer.keyframes(SpeedRef).size)
                }
                RampChip("Presets", true, state.speedPresetsOpen, Modifier.weight(1f)) { state.speedPresetsOpen = true }
            }
        }
    }
}

@Composable
private fun SpeedActionBar(state: EditorState, layer: Layer, ai: AiTools, keyframed: Boolean) {
    val reversed = remember(layer.node) {
        val length = (layer.endTime - layer.startTime).toDouble()
        layer.remapped && length > 0 && VideoTiming(layer).let { it.mediaMs(0.0) > it.mediaMs(length) }
    }
    val smoothActive = layer.aiMarks.any { it.kind == AiKind.Smooth }
    Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(30.dp), Arrangement.spacedBy(6.dp)) {
        RampChip("SMOOTH", true, smoothActive, Modifier.weight(1f)) { state.playing = false; ai.apply(AiAction.Smooth) }
        RampChip("REVERSE", true, reversed, Modifier.weight(1f)) { state.toggleReverse() }
        RampChip("CONVERT", !layer.remapped, false, Modifier.weight(1f)) { state.convertTimeRemap() }
        RampChip("RAMP", true, keyframed, Modifier.weight(1f)) { if (!keyframed) state.convertTimeRemap() }
    }
}

@Composable
private fun TimeRemapMiniCurve(preset: TimeRemapPreset, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val keys = preset.keys
        if (keys.isEmpty()) {
            val midY = size.height * 0.65f
            drawLine(Am.Accent, Offset(0f, midY), Offset(size.width, midY), 1.8.dp.toPx(), StrokeCap.Round)
            return@Canvas
        }
        val maxSpeed = (keys.maxOfOrNull { it.speed } ?: 1f).coerceAtLeast(1.5f)
        val path = Path()
        keys.forEachIndexed { idx, k ->
            val x = k.u.coerceIn(0f, 1f) * size.width
            val y = size.height - (k.speed / maxSpeed).coerceIn(0f, 1f) * (size.height - 4f) - 2f
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Am.Accent, style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun TimeRemapPresetsDialog(
    layer: Layer,
    customPresets: List<TimeRemapPreset>,
    onApply: (TimeRemapPreset) -> Unit,
    onSaveCurrent: (String) -> Unit,
    onRenameCustom: (String, String) -> Unit,
    onDeleteCustom: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var saveOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<TimeRemapPreset?>(null) }
    var nameInput by remember { mutableStateOf("") }
    val canSave = layer.node.child("speedMap")?.isKeyframed == true

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Time Remapping Presets", color = Am.OnDark, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                if (canSave) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(Am.Accent)
                            .clickable { nameInput = ""; saveOpen = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text("+ Save Preset", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().height(340.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (customPresets.isNotEmpty()) {
                    Text("Custom Presets", color = Am.OnDarkDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    for (preset in customPresets) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Am.Well).clickable { onApply(preset) }.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TimeRemapMiniCurve(preset, Modifier.width(56.dp).height(28.dp))
                            Text(preset.name, Modifier.weight(1f), color = Am.OnDark, fontSize = 12.sp, maxLines = 1)
                            Text("Rename", Modifier.clickable { nameInput = preset.name; renameTarget = preset }.padding(horizontal = 4.dp), color = Am.Accent, fontSize = 11.sp)
                            Text("Delete", Modifier.clickable { onDeleteCustom(preset.id) }.padding(horizontal = 4.dp), color = Color(0xFFFF6B6B), fontSize = 11.sp)
                        }
                    }
                }
                Text("AE Velocity Presets", color = Am.OnDarkDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                for (preset in AeTimeRemapPresets) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Am.Well).border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(8.dp))
                            .clickable { onApply(preset) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TimeRemapMiniCurve(preset, Modifier.width(64.dp).height(30.dp))
                        Text(preset.name, Modifier.weight(1f), color = Am.OnDark, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        },
        confirmButton = {
            DialogPill(stringResource(R.string.action_close), primary = false, editor = true, onClick = onDismiss)
        },
        containerColor = Am.Field,
    )

    if (saveOpen) {
        AlertDialog(
            onDismissRequest = { saveOpen = false },
            title = { Text("Save Time Remap Preset", color = Am.OnDark) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    placeholder = { Text("Preset name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                DialogPill("Save") {
                    onSaveCurrent(nameInput)
                    saveOpen = false
                }
            },
            dismissButton = {
                DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { saveOpen = false }
            },
            containerColor = Am.Field,
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Preset", color = Am.OnDark) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                DialogPill("Save") {
                    onRenameCustom(target.id, nameInput)
                    renameTarget = null
                }
            },
            dismissButton = {
                DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { renameTarget = null }
            },
            containerColor = Am.Field,
        )
    }
}

@Composable
internal fun SpeedValue(speed: Float, modifier: Modifier, onClick: (() -> Unit)?) {
    Row(
        modifier.clip(PanelShape).background(Am.Field).then(if (onClick != null) Modifier.typeOnDoubleTap(role = Role.Button, onType = onClick) else Modifier)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelIcon(paceIcon(speed), Am.OnDark, size = 18.dp)
        Text(formatFixed(speed, 2) + "x", Modifier.weight(1f), color = Am.OnDark, fontSize = 13.sp, maxLines = 1, softWrap = false, textAlign = TextAlign.End)
    }
}

@Composable
internal fun RampChip(label: String, enabled: Boolean, active: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.fillMaxHeight().alpha(if (enabled) 1f else 0.35f).clip(RoundedCornerShape(4.dp)).background(if (active) Am.Accent else Am.Button)
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp), Alignment.Center) {
        Text(label, color = if (active) Am.OnAccent else Am.OnDark, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(8.sp, 12.sp, 0.5.sp))
    }
}

@Composable
private fun RetimeButtons(state: EditorState, usable: List<Boolean>, modifier: Modifier) {
    Row(modifier, Arrangement.spacedBy(1.5.dp)) {
        val shown = (0..3).filter { usable[it] }.ifEmpty { (0..3).toList() }
        for (i in shown) {
            val first = i == shown.first()
            val last = i == shown.last()
            val shape = RoundedCornerShape(topStart = if (first) 4.dp else 0.dp, bottomStart = if (first) 4.dp else 0.dp, topEnd = if (last) 4.dp else 0.dp, bottomEnd = if (last) 4.dp else 0.dp)
            val name = stringResource(RetimeNames[i])
            Box(Modifier.weight(1f).fillMaxHeight().alpha(if (usable[i]) 1f else 0.35f)
                .clip(shape).background(Am.Button).clickable(enabled = usable[i], role = Role.Button) { if (i < 2) state.fitVideoStart() else state.fitVideoEnd() }.semantics { contentDescription = name }, Alignment.Center) {
                RetimeGlyph(i, Modifier.size(23.dp))
                HoldName(name)
            }
        }
    }
}

private val RetimeNames = listOf(R.string.a11y_extend_start, R.string.a11y_trim_start, R.string.a11y_trim_end, R.string.a11y_extend_end)

internal fun paceIcon(speed: Float) = when {
    speed < 0.3f -> PanelIcons.Snail
    speed < 0.75f -> PanelIcons.Turtle
    speed < 1.5f -> PanelIcons.Walk
    speed < 4f -> PanelIcons.Rabbit
    speed < 20f -> PanelIcons.Horse
    else -> PanelIcons.Cheetah
}

@Composable
private fun RetimeGlyph(index: Int, modifier: Modifier) {
    Canvas(modifier) {
        val k = size.width / 24
        val start = index < 2
        val extend = index == 0 || index == 3
        fun p(x: Float, y: Float) = Offset((if (start) x else 24 - x) * k, y * k)
        val edge = if (extend) 1f else 12f
        drawLine(Am.OnDark, p(edge, 1f), p(edge, 23f), k, StrokeCap.Round)
        val left = if (extend) 4f else 1f
        val right = if (extend) 23f else 10f
        val box = Path().apply {
            moveTo(p(left, 6f).x, p(left, 6f).y); lineTo(p(right, 6f).x, p(right, 6f).y)
            lineTo(p(right, 18f).x, p(right, 18f).y); lineTo(p(left, 18f).x, p(left, 18f).y); close()
        }
        drawPath(box, Am.OnDark, style = Stroke(k))
        val dx = if (extend) 19f else 18f
        val diamond = Path().apply {
            val points = listOf(p(dx, 9f), p(dx + 1.7f, 12f), p(dx, 15f), p(dx - 1.7f, 12f))
            moveTo(points[0].x, points[0].y); points.drop(1).forEach { lineTo(it.x, it.y) }; close()
        }
        drawPath(diamond, Am.OnDark)
        val ax = if (extend) 8f else 6f
        drawLine(Am.OnDark, p(ax - 3f, 12f), p(ax + 2f, 12f), k)
        val tip = if (extend) ax - 3 else ax + 2
        drawLine(Am.OnDark, p(tip, 12f), p(tip + if (extend) 2 else -2, 10f), k)
        drawLine(Am.OnDark, p(tip, 12f), p(tip + if (extend) 2 else -2, 14f), k)
    }
}