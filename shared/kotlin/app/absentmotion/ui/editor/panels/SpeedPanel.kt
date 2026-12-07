package app.absentmotion.ui.editor.panels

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import app.absentmotion.editor.applyTimeRemapPreset
import app.absentmotion.editor.convertTimeRemap
import app.absentmotion.editor.moveLayerEndToPlayhead
import app.absentmotion.editor.moveLayerStartToPlayhead
import app.absentmotion.editor.setVideoSpeed
import app.absentmotion.editor.setVideoSpeedAtPlayhead
import app.absentmotion.editor.toggleKeyframe
import app.absentmotion.editor.toggleReverse
import app.absentmotion.editor.trimLayerEndToPlayhead
import app.absentmotion.editor.trimLayerStartToPlayhead
import app.absentmotion.library.AeTimeRemapPresets
import app.absentmotion.library.CustomTimeRemapPresetStore
import app.absentmotion.library.TimeRemapPreset
import app.absentmotion.library.extractTimeRemapKeys
import app.absentmotion.model.FASTEST_SPEED
import app.absentmotion.model.Layer
import app.absentmotion.model.SpeedRef
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.remapped
import app.absentmotion.model.SLOWEST_SPEED
import app.absentmotion.model.SPEED_UI_MAX
import app.absentmotion.model.SPEED_UI_MIN
import app.absentmotion.model.flatCurve
import app.absentmotion.model.mediaTimed
import app.absentmotion.model.speedable
import app.absentmotion.model.steppedSpeed
import app.absentmotion.platform.BackHandler
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.animatedColor
import kotlin.math.roundToInt
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import app.absentmotion.ui.HoldName
import app.absentmotion.ai.AiTools
import app.absentmotion.editor.AiSmoothDialog
import app.absentmotion.model.Scene

@Composable
fun SpeedPanel(state: EditorState, layer: Layer, modifier: Modifier = Modifier) {
    val ai = state.aiTools
    val context = LocalContext.current
    val video = layer.mediaFill?.video == true
    val speedable = layer.speedable
    val timed = layer.mediaTimed
    val keyframed = layer.node.child("speedMap")?.isKeyframed == true
    val remapped = layer.remapped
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

    // For non-speedable layers (Image, Shape, Adjustment, etc.), we still show the panel for duration scaling
    val showSpeed = speedable || timed

    // Row 1: 4-button segmented timing bar (before/at/after clip states)
    val playheadMs = state.sampleMs
    val layerStart = layer.startTime
    val layerEnd = layer.endTime
    val layerDuration = layerEnd - layerStart
    val minDuration = 1
    val canMoveStart = playheadMs != layerStart && playheadMs >= 0
    val canTrimStart = playheadMs < layerEnd - minDuration && playheadMs > layerStart
    val canTrimEnd = playheadMs > layerStart + minDuration && playheadMs < layerEnd
    val canMoveEnd = playheadMs != layerEnd

    val timingStates = listOf(
        playheadMs < layerStart,                      // before clip
        playheadMs in (layerStart + 1) until layerEnd, // inside clip
        playheadMs in (layerStart + 1) until layerEnd, // inside clip (duplicate for split)
        playheadMs > layerEnd                         // after clip
    )

    Column(modifier.fillMaxSize()) {
        // Row 1: 4-button segmented timing bar
        Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(36.dp), Arrangement.spacedBy(2.dp)) {
            val timingIcons = listOf(
                PanelIcons.MoveStartToPlayhead,   // before: move start
                PanelIcons.TrimStartToPlayhead,    // inside left: trim start
                PanelIcons.TrimEndToPlayhead,      // inside right: trim end
                PanelIcons.MoveEndToPlayhead       // after: move end
            )
            val timingLabels = listOf(
                R.string.a11y_move_start_to_playhead,
                R.string.a11y_trim_start_to_playhead,
                R.string.a11y_trim_end_to_playhead,
                R.string.a11y_move_end_to_playhead
            )
            val timingEnabled = listOf(canMoveStart, canTrimStart, canTrimEnd, canMoveEnd)
            val timingActions = listOf(
                { state.moveLayerStartToPlayhead() },
                { state.trimLayerStartToPlayhead() },
                { state.trimLayerEndToPlayhead() },
                { state.moveLayerEndToPlayhead() }
            )

            for (i in 0..3) {
                val first = i == 0
                val last = i == 3
                val shape = RoundedCornerShape(
                    topStart = if (first) 4.dp else 0.dp,
                    bottomStart = if (first) 4.dp else 0.dp,
                    topEnd = if (last) 4.dp else 0.dp,
                    bottomEnd = if (last) 4.dp else 0.dp
                )
                val isEnabled = timingEnabled[i] && timingStates[i]
                val contentDesc = stringResource(timingLabels[i])
                Box(
                    Modifier.weight(1f).fillMaxHeight().alpha(if (isEnabled) 1f else 0.35f)
                        .clip(shape).background(Am.Button).clickable(enabled = isEnabled, onClick = timingActions[i]).semantics { contentDescription = contentDesc },
                    Alignment.Center
                ) {
                    PanelIcon(timingIcons[i], Am.OnDark, size = 20.dp, description = contentDesc)
                    HoldName(contentDesc)
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // Row 2: Tortoise-to-Hare speed slider
        if (showSpeed) {
            val currentSpeed = remember(layer.node, state.sampleMs) {
                when {
                    !timed -> layer.layerSpeed().coerceIn(SPEED_UI_MIN, SPEED_UI_MAX)
                    keyframed -> VideoTiming(layer).speed((state.sampleMs - layer.startTime).toDouble().coerceAtLeast(0.0)).coerceIn(0f, FASTEST_SPEED)
                    else -> layer.normalSpeed().coerceIn(SPEED_UI_MIN, SPEED_UI_MAX)
                }
            }
            val shown = currentSpeed.coerceIn(if (keyframed) 0f else SPEED_UI_MIN, SPEED_UI_MAX)
            val low = if (keyframed) SLOWEST_SPEED else SPEED_UI_MIN
            val high = SPEED_UI_MAX

            Column(Modifier.padding(horizontal = 15.dp).fillMaxWidth()) {
                // Centered speed text above slider (double-tap to reset)
                val speedText = formatFixed(shown, 2) + "x"
                val resetSpeed = { state.selected?.let { layer ->
                    if (keyframed) state.setVideoSpeedAtPlayhead(1f, layer)
                    else state.setVideoSpeed(1f, layer)
                    state.endGesture()
                } }
                val resetSpeedDesc = stringResource(R.string.a11y_speed)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .then(androidx.compose.foundation.typeOnDoubleTap(onType = resetSpeed))
                        .clip(RoundedCornerShape(4.dp))
                        .background(Am.Panel.copy(alpha = 0.92f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(speedText, color = Am.OnDark, fontSize = 12.sp, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(4.dp))
                // Slider row: Tortoise | Slider | Hare
                Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Tortoise icon (left)
                    Box(Modifier.size(24.dp).padding(end = 8.dp), Alignment.Center) {
                        PanelIcon(PanelIcons.Turtle, Am.OnDarkDim, size = 20.dp)
                    }
                    // Material3 Slider
                    val sliderPosition = remember { mutableStateOf(shown) }
                    val held = remember { arrayOfNulls<Layer>(1) }
                    Slider(
                        modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 4.dp),
                        value = sliderPosition.value.coerceIn(low, high),
                        onValueChange = { v ->
                            sliderPosition.value = v
                            held[0]?.let { layer ->
                                if (keyframed) state.setVideoSpeedAtPlayhead(v.coerceIn(low, high), layer)
                                else state.setVideoSpeed(steppedSpeed(v).coerceIn(low, high), layer)
                            }
                        },
                        onValueChangeFinished = { state.endGesture() },
                        valueRange = low..high,
                        steps = ((high - low) / 0.01).roundToInt().coerceAtLeast(1),
                        colors = SliderDefaults.colors(
                            thumbColor = Am.OnDark,
                            activeTrackColor = Am.Accent,
                            inactiveTrackColor = Am.OnDark.copy(alpha = 0.2f),
                            disabledThumbColor = Am.OnDark.copy(alpha = 0.35f),
                            disabledActiveTrackColor = Am.Accent.copy(alpha = 0.35f),
                            disabledInactiveTrackColor = Am.OnDark.copy(alpha = 0.1f)
                        )
                    ) { _, _ -> }
                    // Speed value input
                    SpeedValue(shown, Modifier.padding(start = 8.dp).width(88.dp).height(38.dp)) {
                        state.askNumber(stringResource(R.string.a11y_speed), shown, "x", if (keyframed) 0f else SPEED_UI_MIN, SPEED_UI_MAX) { v ->
                            state.selected?.let {
                                if (keyframed) state.setVideoSpeedAtPlayhead(v.coerceIn(0f, SPEED_UI_MAX), it)
                                else state.setVideoSpeed(v.coerceIn(SPEED_UI_MIN, SPEED_UI_MAX), it)
                                state.endGesture()
                            }
                        }
                    }
                    // Hare icon (right) - tap to reset to 1.00x
                    Box(
                        Modifier
                            .size(24.dp)
                            .padding(start = 8.dp)
                            .clickable(onClick = resetSpeed)
                            .semantics { contentDescription = resetSpeedDesc },
                        Alignment.Center
                    ) {
                        PanelIcon(PanelIcons.Rabbit, Am.OnDarkDim, size = 20.dp)
                        HoldName(resetSpeedDesc)
                    }
                }
            }
        } else {
            // For non-speedable layers, show a simple duration control
            Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.a11y_speed), Modifier.padding(end = 8.dp), color = Am.OnDarkDim, fontSize = 13.sp)
                Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
                    Text("N/A", color = Am.OnDarkDim, fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // Row 3: REVERSE, CONVERT, RAMP buttons
        val reversed = remember(layer.node) {
            val length = (layer.endTime - layer.startTime).toDouble()
            layer.remapped && length > 0 && VideoTiming(layer).let { it.mediaMs(0.0) > it.mediaMs(length) }
        }
        Row(Modifier.padding(horizontal = 15.dp).fillMaxWidth().height(36.dp), Arrangement.spacedBy(6.dp)) {
            RampChip(stringResource(R.string.remap_reverse), true, reversed, Modifier.weight(1f)) { state.toggleReverse() }
            RampChip(stringResource(R.string.remap_turn_on), !layer.remapped, false, Modifier.weight(1f)) { state.convertTimeRemap() }
            RampChip("RAMP", true, keyframed, Modifier.weight(1f)) { if (!keyframed) state.convertTimeRemap() }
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
}

@Composable
internal fun SpeedValue(speed: Float, modifier: Modifier, onClick: (() -> Unit)?) {
    Row(
        modifier.clip(PanelShape).background(Am.Field).then(if (onClick != null) androidx.compose.foundation.typeOnDoubleTap(role = Role.Button, onType = onClick) else Modifier)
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

internal fun paceIcon(speed: Float) = when {
    speed < 0.3f -> PanelIcons.Snail
    speed < 0.75f -> PanelIcons.Turtle
    speed < 1.5f -> PanelIcons.Walk
    speed < 4f -> PanelIcons.Rabbit
    speed < 20f -> PanelIcons.Horse
    else -> PanelIcons.Cheetah
}

@Composable
private fun TimeRemapMiniCurve(preset: TimeRemapPreset, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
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