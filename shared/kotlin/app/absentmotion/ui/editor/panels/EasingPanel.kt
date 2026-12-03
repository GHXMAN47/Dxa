package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.absentmotion.R
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.canPasteCurve
import app.absentmotion.editor.copyCurve
import app.absentmotion.editor.easing
import app.absentmotion.editor.gotoStretch
import app.absentmotion.editor.hasStretch
import app.absentmotion.editor.keyLayer
import app.absentmotion.editor.pasteCurve
import app.absentmotion.editor.pasteCurveToAll
import app.absentmotion.editor.setEasing
import app.absentmotion.engine.NativeEngine
import app.absentmotion.library.CustomGraphPresetStore
import app.absentmotion.library.DefaultGraphEasing
import app.absentmotion.library.GraphPreset
import app.absentmotion.library.TimeRemapGraphPresets
import app.absentmotion.library.ZoomVelocityPresets
import app.absentmotion.model.Easing
import app.absentmotion.model.EasingCatalog
import app.absentmotion.model.EasingHandle
import app.absentmotion.model.SpeedRef
import app.absentmotion.model.handles
import app.absentmotion.model.reversed
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.editor.deskSp
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.theme.pressShape
import app.absentmotion.ui.theme.withUiFont
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private val MatteBg = Color(0xFF11141A)
private val MatteBorder = Color(0xFF282E38)
private val ToolbarBg = Color(0xFF181C24)
private val ChipBg = Color(0xFF212733)
private val HandleP1 = Color(0xFFFFB454)
private val HandleP2 = Color(0xFF56C2FF)
private val SpeedColor = Color(0xFF4BE0B8)
private val Yellow get() = Am.Gold
private const val HANDLE_KEY = "easing-handle"
private const val SAMPLES = 201
private const val DIM = 0.35f
private const val SNAP_THRESHOLD = 0.025f

private enum class GraphMode { Value, Speed }

@Composable
internal fun EasingPanel(state: EditorState, modifier: Modifier = Modifier) {
    val easing = state.easing
    if (easing == null) {
        LaunchedEffect(Unit) { state.easingOpen = false }
        Box(modifier)
        return
    }
    val context = LocalContext.current
    val family = EasingCatalog.familyOf(easing)
    val basic = easing.type == "linear" || easing.type == "cubicBezier"
    val extremeOvershoot = easing.type == "cubicBezier" && easing.p.any { it < -0.4f || it > 1.4f }
    var lockWide by remember { mutableStateOf(false) }
    var disableWide by remember(easing.type) { mutableStateOf(false) }
    val wideOvershoot = state.panel != EditorPanel.Speed && basic && !disableWide && (state.overshoot || extremeOvershoot || lockWide)
    LaunchedEffect(wideOvershoot) { lockWide = wideOvershoot }

    var graphMode by remember { mutableStateOf(GraphMode.Value) }
    var familyMenu by remember { mutableStateOf(false) }
    var presetsSheetOpen by remember { mutableStateOf(false) }
    var saveDialogOpen by remember { mutableStateOf(false) }
    var customRev by remember { mutableIntStateOf(0) }
    val customPresets = remember(customRev) { CustomGraphPresetStore.list(context) }

    Column(modifier.background(ToolbarBg).padding(horizontal = 8.dp, vertical = 6.dp)) {
        // Top Bar: Back | Value / Speed Toggle | Quick Toolbar & Families
        Row(
            Modifier.fillMaxWidth().height(34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(ChipBg)
                    .clickable { state.easingOpen = false },
                contentAlignment = Alignment.Center,
            ) {
                PanelIcon(PanelIcons.Back, Am.OnDark, size = 18.dp, description = stringResource(R.string.topbar_back))
                HoldName(stringResource(R.string.topbar_back))
            }

            // Value / Speed Segmented Toggle
            Row(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MatteBg)
                    .border(1.dp, MatteBorder, RoundedCornerShape(8.dp))
                    .padding(2.dp),
            ) {
                ModePill("Value", graphMode == GraphMode.Value) { graphMode = GraphMode.Value }
                ModePill("Speed", graphMode == GraphMode.Speed) { graphMode = GraphMode.Speed }
            }

            // Prominent Visual Presets Button
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Am.Accent.copy(alpha = 0.20f))
                    .border(1.dp, Am.Accent.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .clickable { presetsSheetOpen = true }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Presets", color = Am.AccentLit, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }

            Spacer(Modifier.weight(1f))

            // Quick Curve Toolbar
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarChip("Copy") {
                    state.copyCurve()
                    Toast.makeText(context, "Curve copied", Toast.LENGTH_SHORT).show()
                }
                ToolbarChip("Paste", enabled = state.canPasteCurve) {
                    state.pasteCurve()
                }
                ToolbarChip("Apply All") {
                    state.copyCurve()
                    state.pasteCurveToAll()
                    Toast.makeText(context, "Applied to all keyframes", Toast.LENGTH_SHORT).show()
                }
                val reversed = easing.reversed()
                ToolbarChip("Invert", enabled = reversed != null) {
                    reversed?.let { state.setEasing(it) }
                }
                ToolbarChip("Default", enabled = !easing.isLinear || easing.type != "cubicBezier") {
                    state.setEasing(DefaultGraphEasing)
                }
                ToolbarChip("Linear", enabled = !easing.isLinear) {
                    state.setEasing(Easing.Linear)
                }
                Box {
                    ToolbarChip(if (family == 0) "Curves ▾" else if (family == 1) "Bounce ▾" else "Steps ▾") {
                        familyMenu = true
                    }
                    Presence(familyMenu) {
                        FamilyOverflowMenu(
                            state = state,
                            family = family,
                            bezier = basic,
                            wideOvershoot = wideOvershoot,
                            onToggleWide = {
                                state.overshoot = !wideOvershoot
                                disableWide = wideOvershoot
                                lockWide = !wideOvershoot
                            },
                            onDismiss = { familyMenu = false },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // Main Interactive Dark-Matte Graph Canvas
        GraphCanvas(
            state = state,
            easing = easing,
            graphMode = graphMode,
            wideOvershoot = wideOvershoot,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 260.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, MatteBorder, RoundedCornerShape(10.dp)),
        )

        Spacer(Modifier.height(6.dp))

        // Bottom Zoom & Velocity Presets Strip + Custom Graph Preset Saver
        Row(
            Modifier.fillMaxWidth().height(56.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (basic) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Am.Accent.copy(alpha = 0.16f))
                        .border(1.dp, Am.Accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .clickable { saveDialogOpen = true }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("+ Save", color = Am.AccentLit, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text("Curve", color = Am.OnDarkDim, fontSize = 9.sp)
                    }
                }
            }

            customPresets.forEach { preset ->
                val selected = EasingCatalog.matches(preset.easing, easing.copy(prefixes = emptyList()))
                VelocityPresetChip(
                    preset = preset,
                    selected = selected,
                    onClick = { state.setEasing(preset.easing) },
                    onDelete = {
                        CustomGraphPresetStore.delete(context, preset.id)
                        customRev++
                    },
                )
            }

            val quickPresets = if (state.keyTarget?.ref == SpeedRef) TimeRemapGraphPresets else ZoomVelocityPresets
            quickPresets.forEach { preset ->
                val selected = EasingCatalog.matches(preset.easing, easing.copy(prefixes = emptyList()))
                VelocityPresetChip(
                    preset = preset,
                    selected = selected,
                    onClick = { state.setEasing(preset.easing) },
                    onDelete = null,
                )
            }
        }
    }

    if (presetsSheetOpen) {
        GraphPresetsSheet(
            current = easing,
            customPresets = customPresets,
            canSave = basic,
            defaultTimeRemap = state.keyTarget?.ref == SpeedRef,
            onSelect = { chosen ->
                state.setEasing(chosen)
                presetsSheetOpen = false
            },
            onSaveCurrent = {
                presetsSheetOpen = false
                saveDialogOpen = true
            },
            onDeleteCustom = { id ->
                CustomGraphPresetStore.delete(context, id)
                customRev++
            },
            onDismiss = { presetsSheetOpen = false },
        )
    }

    if (saveDialogOpen) {
        SaveGraphPresetDialog(
            easing = easing,
            onDismiss = { saveDialogOpen = false },
            onSave = { name ->
                CustomGraphPresetStore.save(context, name, easing)
                customRev++
                saveDialogOpen = false
                Toast.makeText(context, "Saved curve \"$name\"", Toast.LENGTH_SHORT).show()
            },
        )
    }
}

@Composable
private fun ModePill(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) Am.Accent else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (active) Am.OnAccent else Am.OnDarkDim,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ToolbarChip(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(ChipBg)
            .alpha(if (enabled) 1f else DIM)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Am.OnDark, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

private class Geo(val k: Float, val h: Float, val s: Float, val c: Float, val vMin: Float, val vMax: Float) {
    fun x(u: Float) = 42f + 491f * u
    fun y(v: Float) = h / 2f - (v - c) * s
}

private fun geoOf(size: IntSize, easing: Easing, wideOvershoot: Boolean, allowHeadroom: Boolean): Geo? {
    if (size.width == 0 || size.height == 0) return null
    val k = size.width / 575f
    val h = size.height / k
    val reverseCount = easing.prefixes.count { it == "reverse" }
    var lo = when (easing.type) {
        "elastic" -> -0.3f
        "cyclic" -> -0.5f
        else -> if (allowHeadroom) -0.45f else -0.15f
    }
    var hi = when (easing.type) {
        "elastic" -> 2.05f
        "cyclic" -> 1.5f
        else -> if (allowHeadroom) 1.45f else 1.15f
    }
    repeat(reverseCount) { i ->
        val origin = if (easing.type == "elastic" && i == 0) 0.6f else 1f
        val bottom = origin - hi
        hi = origin - lo
        lo = bottom
    }
    if (wideOvershoot) {
        lo = -2f
        hi = 3f
    }
    val span = (hi - lo).coerceAtLeast(0.1f)
    return Geo(k, h, (h - 54f).coerceAtLeast(40f) / span, (lo + hi) / 2f, lo, hi)
}

private fun snapValue(v: Float, lastSnap: Float?): Pair<Float, Boolean> {
    val targets = floatArrayOf(0f, 0.5f, 1f)
    for (t in targets) {
        if (abs(v - t) <= SNAP_THRESHOLD) {
            return t to (lastSnap != t)
        }
    }
    return v to false
}

@Composable
private fun GraphCanvas(
    state: EditorState,
    easing: Easing,
    graphMode: GraphMode,
    wideOvershoot: Boolean,
    modifier: Modifier = Modifier,
) {
    val samples = remember(easing) { NativeEngine.ease(easing.toString(), FloatArray(SAMPLES) { it / (SAMPLES - 1f) }) }
    val speedSamples = remember(samples) {
        FloatArray(SAMPLES) { i ->
            when {
                i == 0 -> abs(samples[1] - samples[0]) * (SAMPLES - 1f)
                i == SAMPLES - 1 -> abs(samples[SAMPLES - 1] - samples[SAMPLES - 2]) * (SAMPLES - 1f)
                else -> abs(samples[i + 1] - samples[i - 1]) * (SAMPLES - 1f) * 0.5f
            }
        }
    }
    val peakSpeed = remember(speedSamples) { (speedSamples.maxOrNull() ?: 1f).coerceAtLeast(1f) }

    val handles = easing.handles()
    val progress = state.keyTarget?.ref?.let { state.keyLayer?.stretchProgress(it) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val allowHeadroom = state.panel != EditorPanel.Speed
    val geo = geoOf(size, easing, wideOvershoot, allowHeadroom)

    val liveGeo by rememberUpdatedState(geo)
    val liveEasing by rememberUpdatedState(easing)
    val liveAllowHeadroom by rememberUpdatedState(allowHeadroom)
    val liveMode by rememberUpdatedState(graphMode)
    val haptic = LocalHapticFeedback.current

    Box(modifier.background(MatteBg)) {
        Canvas(
            Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (liveMode != GraphMode.Value) return@awaitEachGesture
                        val g = liveGeo ?: return@awaitEachGesture
                        val hs = liveEasing.handles()
                        val grabbed = hs.indices.minByOrNull { hypot(down.position.x - g.x(hs[it].x) * g.k, down.position.y - g.y(hs[it].y) * g.k) }
                            ?.takeIf { (Offset(g.x(hs[it].x) * g.k, g.y(hs[it].y) * g.k) - down.position).getDistance() <= 36.dp.toPx() }
                            ?: return@awaitEachGesture
                        down.consume()
                        val position = Offset(hs[grabbed].x, hs[grabbed].y)
                        val damping = hs[grabbed].dampingFactor
                        val handleOvershoot = liveAllowHeadroom || hs[grabbed].allowOvershoot
                        var lastSnapX: Float? = null
                        var lastSnapY: Float? = null
                        drag(down.id) { change ->
                            val now = liveGeo ?: return@drag
                            val live = liveEasing.handles()
                            if (grabbed >= live.size) return@drag
                            change.consume()
                            val delta = (change.position - down.position) * damping
                            val rawU = (position.x + delta.x / (491f * now.k)).coerceIn(0f, 1f)
                            val rawV = (position.y - delta.y / (now.s * now.k)).let {
                                if (handleOvershoot) it.coerceIn(now.vMin, now.vMax) else it.coerceIn(0f, 1f)
                            }
                            val (u, didSnapX) = snapValue(rawU, lastSnapX)
                            val (v, didSnapY) = snapValue(rawV, lastSnapY)
                            lastSnapX = if (u == rawU) null else u
                            lastSnapY = if (v == rawV) null else v
                            if (didSnapX || didSnapY) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            state.setEasing(live[grabbed].moved(u, v), HANDLE_KEY)
                        }
                        state.endGesture()
                    }
                },
        ) {
            if (geo != null) {
                scale(geo.k, geo.k, Offset.Zero) {
                    if (graphMode == GraphMode.Value) {
                        drawValueGraph(geo, samples, handles, progress, easing.type == "random" && "reverse" !in easing.prefixes)
                    } else {
                        drawSpeedGraph(geo, speedSamples, peakSpeed, progress)
                    }
                }
            }
        }

        // Live Numeric Readout Overlay (top-left)
        val readout = remember(easing, graphMode, peakSpeed) {
            if (graphMode == GraphMode.Speed) {
                String.format(Locale.US, "Peak Velocity: %.2fx", peakSpeed)
            } else if (easing.isLinear) {
                "cubic-bezier(0.00, 0.00, 1.00, 1.00)"
            } else if (easing.type == "cubicBezier" && easing.p.size >= 4) {
                String.format(Locale.US, "cubic-bezier(%.2f, %.2f, %.2f, %.2f)", easing.p[0], easing.p[1], easing.p[2], easing.p[3])
            } else {
                easing.type.replaceFirstChar { it.uppercaseChar() }
            }
        }
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MatteBg.copy(alpha = 0.82f))
                .border(1.dp, MatteBorder, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                readout,
                color = if (graphMode == GraphMode.Speed) SpeedColor else Am.OnDark,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            )
        }

        // Stretch Interval Navigation (bottom corners)
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StretchButton(state, -1)
            StretchButton(state, 1)
        }
    }
}

@Composable
private fun StretchButton(state: EditorState, direction: Int) {
    val enabled = state.hasStretch(direction)
    val press = remember { MutableInteractionSource() }
    val label = stringResource(if (direction > 0) R.string.export_next else R.string.export_previous)
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ChipBg.copy(alpha = if (enabled) 0.88f else 0.35f))
            .pressShape(press, RoundedCornerShape(8.dp))
            .then(if (enabled) Modifier.clickable(press, null) { state.gotoStretch(direction) } else Modifier),
        Alignment.Center,
    ) {
        ChevronIcon(next = direction > 0, tint = Am.OnDark.copy(alpha = if (enabled) 0.85f else 0.25f))
        HoldName(label)
    }
}

private fun DrawScope.drawGrid(g: Geo) {
    val left = g.x(0f)
    val right = g.x(1f)
    val top = g.y(1f)
    val bottom = g.y(0f)
    val step = (right - left) / 16f
    for (i in 0..16) {
        val x = left + i * step
        val major = i % 4 == 0
        drawLine(Color.White.copy(alpha = if (major) 0.08f else 0.03f), Offset(x, 0f), Offset(x, g.h), if (major) 1.6f else 1f)
    }
    var y = bottom - ceil(bottom / step) * step
    while (y <= g.h) {
        if (y >= 0f) {
            val onUnit = abs(y - top) < 2f || abs(y - bottom) < 2f
            drawLine(Color.White.copy(alpha = if (onUnit) 0.14f else 0.035f), Offset(left, y), Offset(right, y), 1.2f)
        }
        y += step
    }
    val dashes = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
    drawLine(Color.White.copy(alpha = 0.28f), Offset(left, top), Offset(right, top), 2.2f, pathEffect = dashes)
    drawLine(Color.White.copy(alpha = 0.28f), Offset(left, bottom), Offset(right, bottom), 2.2f, pathEffect = dashes)
}

private fun DrawScope.drawValueGraph(g: Geo, samples: FloatArray, handles: List<EasingHandle>, progress: Float?, random: Boolean) {
    drawGrid(g)
    val left = g.x(0f)
    val right = g.x(1f)
    val top = g.y(1f)
    val bottom = g.y(0f)

    // Diagonal linear reference line
    drawLine(Color.White.copy(alpha = 0.07f), Offset(left, bottom), Offset(right, top), 1.5f)

    // Tangent lines
    handles.forEachIndexed { idx, h ->
        val from = Offset(g.x(h.fromX ?: return@forEachIndexed), g.y(h.fromY ?: return@forEachIndexed))
        val colour = when {
            h.lineAccent -> Am.Accent
            h.lineParam -> Yellow
            idx == 0 -> HandleP1.copy(alpha = 0.85f)
            else -> HandleP2.copy(alpha = 0.85f)
        }
        if (!h.dashed) {
            drawLine(colour, from, Offset(g.x(h.x), g.y(h.y)), 4.5f, StrokeCap.Round)
        } else if (random) {
            drawLine(colour, from, Offset(g.x(h.x), g.y(0f)), 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 7f)))
        }
    }

    // Glowing Bezier curve path
    val path = Path()
    for (i in samples.indices) {
        val p = Offset(g.x(i / (samples.size - 1f)), g.y(samples[i]))
        if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    drawPath(path, Am.Accent.copy(alpha = 0.22f), style = Stroke(14f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(path, Am.Accent, style = Stroke(5.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))

    // Anchor endpoints
    drawCircle(Am.Accent, 7f, Offset(left, bottom))
    drawCircle(Am.Accent, 7f, Offset(right, top))

    // Live playhead progress marker
    if (progress != null) {
        val u = progress.coerceIn(0f, 1f)
        val idx = (u * (samples.size - 1)).roundToInt().coerceIn(0, samples.lastIndex)
        val px = g.x(u)
        val py = g.y(samples[idx])
        drawLine(Color.White.copy(alpha = 0.45f), Offset(px, 0f), Offset(px, g.h), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f)))
        drawCircle(Color.White.copy(alpha = 0.28f), 14f, Offset(px, py))
        drawCircle(Color.White, 7f, Offset(px, py))
    }

    // Draggable P1 / P2 handles
    handles.forEachIndexed { idx, h ->
        val center = Offset(g.x(h.x), g.y(h.y))
        val fill = when {
            h.param -> Yellow
            idx == 0 -> HandleP1
            else -> HandleP2
        }
        drawCircle(fill.copy(alpha = 0.25f), 32f, center)
        drawCircle(MatteBg, 18f, center)
        drawCircle(fill, 14.5f, center)
        drawCircle(Color.White, 5f, center)
    }
}

private fun DrawScope.drawSpeedGraph(g: Geo, speedSamples: FloatArray, peakSpeed: Float, progress: Float?) {
    drawGrid(g)
    val left = g.x(0f)
    val right = g.x(1f)
    val bottom = g.y(0f)
    val top = g.y(1f)
    val span = (bottom - top).coerceAtLeast(1f)
    val maxPlot = max(peakSpeed * 1.15f, 1.5f)
    fun sy(speed: Float): Float = bottom - (speed / maxPlot).coerceIn(0f, 1.2f) * span

    val curve = Path()
    val fill = Path()
    for (i in speedSamples.indices) {
        val px = g.x(i / (speedSamples.size - 1f))
        val py = sy(speedSamples[i])
        if (i == 0) {
            curve.moveTo(px, py)
            fill.moveTo(px, bottom)
            fill.lineTo(px, py)
        } else {
            curve.lineTo(px, py)
            fill.lineTo(px, py)
        }
    }
    fill.lineTo(right, bottom)
    fill.close()

    drawPath(fill, Brush.verticalGradient(listOf(SpeedColor.copy(alpha = 0.30f), Color.Transparent), startY = top, endY = bottom))
    drawPath(curve, SpeedColor.copy(alpha = 0.22f), style = Stroke(12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(curve, SpeedColor, style = Stroke(4.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))

    if (progress != null) {
        val u = progress.coerceIn(0f, 1f)
        val idx = (u * (speedSamples.size - 1)).roundToInt().coerceIn(0, speedSamples.lastIndex)
        val px = g.x(u)
        val py = sy(speedSamples[idx])
        drawLine(Color.White.copy(alpha = 0.45f), Offset(px, 0f), Offset(px, g.h), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f)))
        drawCircle(SpeedColor.copy(alpha = 0.30f), 14f, Offset(px, py))
        drawCircle(Color.White, 7f, Offset(px, py))
    }
}

@Composable
private fun GraphPresetsSheet(
    current: Easing,
    customPresets: List<GraphPreset>,
    canSave: Boolean,
    defaultTimeRemap: Boolean,
    onSelect: (Easing) -> Unit,
    onSaveCurrent: () -> Unit,
    onDeleteCustom: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val cleanCurrent = current.copy(prefixes = emptyList())
    var showTimeRemapTab by remember(defaultTimeRemap) { mutableStateOf(defaultTimeRemap) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 520.dp)
                .heightIn(max = 560.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(ToolbarBg)
                .border(1.dp, MatteBorder, RoundedCornerShape(16.dp))
                .padding(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (showTimeRemapTab) "Time Remap Graph Presets" else "Zoom & Velocity Presets",
                    color = Am.OnDark,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (canSave) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Am.Accent.copy(alpha = 0.18f))
                            .border(1.dp, Am.Accent.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .clickable(onClick = onSaveCurrent)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("+ Save", color = Am.AccentLit, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(ChipBg)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ChromeIcons.Close, "Close", Modifier.size(15.dp), tint = Am.OnDark)
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MatteBg)
                    .border(1.dp, MatteBorder, RoundedCornerShape(8.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ModePill("Time Remap", showTimeRemapTab) { showTimeRemapTab = true }
                ModePill("Zoom & Beat", !showTimeRemapTab) { showTimeRemapTab = false }
            }

            Spacer(Modifier.height(10.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (customPresets.isNotEmpty()) {
                    Text("Saved Curves", color = Am.OnDarkDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    PresetCardGrid(
                        presets = customPresets,
                        current = cleanCurrent,
                        onSelect = onSelect,
                        onDelete = onDeleteCustom,
                    )
                }
                if (showTimeRemapTab) {
                    Text("AE Time Remap Curves", color = Am.OnDarkDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    PresetCardGrid(
                        presets = TimeRemapGraphPresets,
                        current = cleanCurrent,
                        onSelect = onSelect,
                        onDelete = null,
                    )
                } else {
                    Text("Zoom & Beat Presets", color = Am.OnDarkDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    PresetCardGrid(
                        presets = ZoomVelocityPresets,
                        current = cleanCurrent,
                        onSelect = onSelect,
                        onDelete = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetCardGrid(
    presets: List<GraphPreset>,
    current: Easing,
    onSelect: (Easing) -> Unit,
    onDelete: ((String) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.chunked(2).forEach { rowItems ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { preset ->
                    val selected = EasingCatalog.matches(preset.easing, current)
                    VisualCurvePresetCard(
                        preset = preset,
                        selected = selected,
                        onClick = { onSelect(preset.easing) },
                        onDelete = onDelete?.let { del -> { del(preset.id) } },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun VisualCurvePresetCard(
    preset: GraphPreset,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val samples = remember(preset.easing) { NativeEngine.ease(preset.easing.toString(), FloatArray(48) { it / 47f }) }
    val handles = remember(preset.easing) { preset.easing.handles() }
    val coords = remember(preset.easing) {
        if (preset.easing.type == "cubicBezier" && preset.easing.p.size >= 4) {
            String.format(Locale.US, "%.2f, %.2f, %.2f, %.2f", preset.easing.p[0], preset.easing.p[1], preset.easing.p[2], preset.easing.p[3])
        } else {
            preset.easing.type
        }
    }
    Column(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Am.Accent.copy(alpha = 0.16f) else MatteBg)
            .border(1.dp, if (selected) Am.Accent else MatteBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(68.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF0C0F14))
                .border(1.dp, Color(0xFF202630), RoundedCornerShape(7.dp)),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val padX = 8.dp.toPx()
                val padY = 10.dp.toPx()
                val w = (size.width - padX * 2f).coerceAtLeast(1f)
                val h = (size.height - padY * 2f).coerceAtLeast(1f)
                val lo = -0.45f
                val hi = 1.45f
                fun mx(u: Float) = padX + u * w
                fun my(v: Float) = padY + (1f - (v - lo) / (hi - lo)) * h

                val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
                drawLine(Color.White.copy(alpha = 0.16f), Offset(mx(0f), my(0f)), Offset(mx(1f), my(0f)), 1f, pathEffect = dash)
                drawLine(Color.White.copy(alpha = 0.16f), Offset(mx(0f), my(1f)), Offset(mx(1f), my(1f)), 1f, pathEffect = dash)
                drawLine(Color.White.copy(alpha = 0.06f), Offset(mx(0f), my(0f)), Offset(mx(1f), my(1f)), 1f)

                handles.forEachIndexed { idx, hd ->
                    val fx = hd.fromX ?: return@forEachIndexed
                    val fy = hd.fromY ?: return@forEachIndexed
                    val col = if (idx == 0) HandleP1 else HandleP2
                    drawLine(col.copy(alpha = 0.65f), Offset(mx(fx), my(fy)), Offset(mx(hd.x), my(hd.y)), 1.5.dp.toPx(), StrokeCap.Round)
                    drawCircle(col, 3.dp.toPx(), Offset(mx(hd.x), my(hd.y)))
                }

                val path = Path()
                for (i in samples.indices) {
                    val px = mx(i / (samples.size - 1f))
                    val py = my(samples[i].coerceIn(lo, hi))
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                val curveCol = if (selected) Am.AccentLit else Am.Accent
                drawPath(path, curveCol.copy(alpha = 0.25f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, curveCol, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            if (onDelete != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF33252A))
                        .clickable(onClick = onDelete),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ChromeIcons.Close, "Delete custom curve", Modifier.size(11.dp), tint = Color(0xFFE27C7C))
                }
            }
        }

        Text(
            preset.name,
            color = if (selected) Am.AccentLit else Am.OnDark,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            coords,
            color = Am.OnDarkDim,
            fontSize = 9.5.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VelocityPresetChip(
    preset: GraphPreset,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Am.Accent.copy(alpha = 0.18f) else ChipBg)
            .border(1.dp, if (selected) Am.Accent else MatteBorder, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        MiniVelocityCurveThumb(preset.easing, if (selected) Am.Accent else Am.OnDark)
        Text(
            preset.name,
            color = if (selected) Am.AccentLit else Am.OnDark,
            fontSize = deskSp(10.5f),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onDelete != null) {
            Box(
                Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF33252A))
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Icon(ChromeIcons.Close, "Delete custom curve", Modifier.size(11.dp), tint = Color(0xFFE27C7C))
            }
        }
    }
}

@Composable
private fun MiniVelocityCurveThumb(easing: Easing, tint: Color) {
    val samples = remember(easing) { NativeEngine.ease(easing.toString(), FloatArray(32) { it / 31f }) }
    Canvas(Modifier.size(34.dp)) {
        val pad = 3.dp.toPx()
        val w = size.width - pad * 2
        val h = size.height - pad * 2
        val lo = -0.38f
        val hi = 1.38f
        fun mapX(u: Float) = pad + u * w
        fun mapY(v: Float) = pad + (1f - (v - lo) / (hi - lo)) * h

        drawLine(Color.White.copy(alpha = 0.18f), Offset(mapX(0f), mapY(0f)), Offset(mapX(1f), mapY(0f)), 1f)
        drawLine(Color.White.copy(alpha = 0.18f), Offset(mapX(0f), mapY(1f)), Offset(mapX(1f), mapY(1f)), 1f)

        val path = Path()
        for (i in samples.indices) {
            val px = mapX(i / (samples.size - 1f))
            val py = mapY(samples[i].coerceIn(lo, hi))
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, tint, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun SaveGraphPresetDialog(
    easing: Easing,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save Custom Curve", color = Am.OnDark, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (easing.type == "cubicBezier" && easing.p.size >= 4) {
                        String.format(Locale.US, "cubic-bezier(%.2f, %.2f, %.2f, %.2f)", easing.p[0], easing.p[1], easing.p[2], easing.p[3])
                    } else {
                        easing.toString()
                    },
                    color = Am.AccentLit,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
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
                            if (name.isEmpty()) Text("Preset name (e.g. My Snappy Zoom)", color = Am.OnDarkDim, fontSize = 14.sp)
                            inner()
                        }
                    },
                )
            }
        },
        confirmButton = {
            Row {
                DialogPill("Cancel", primary = false, editor = true, onClick = onDismiss)
                Spacer(Modifier.width(8.dp))
                DialogPill("Save") { onSave(name.ifBlank { "Custom Curve" }) }
            }
        },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
    )
}

private object BelowAnchor : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = if (anchorBounds.bottom + popupContentSize.height <= windowSize.height) anchorBounds.bottom else (anchorBounds.top - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

@Composable
private fun FamilyOverflowMenu(
    state: EditorState,
    family: Int,
    bezier: Boolean,
    wideOvershoot: Boolean,
    onToggleWide: () -> Unit,
    onDismiss: () -> Unit,
) {
    Popup(BelowAnchor, onDismiss, PopupProperties(focusable = true)) {
        Column(
            Modifier
                .presence(scaleFrom = 0.92f, origin = TransformOrigin(1f, 0f))
                .width(230.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Am.Field)
                .border(1.dp, MatteBorder, RoundedCornerShape(8.dp)),
        ) {
            val speedPanel = state.panel == EditorPanel.Speed
            MenuRow("Curves (Cubic Bezier)", enabled = true, divider = false, active = family == 0) {
                state.setEasing(EasingCatalog.families[0][0].easing)
                onDismiss()
            }
            MenuRow("Bounce / Elastic / Cyclic", enabled = !speedPanel, divider = true, active = family == 1) {
                state.setEasing(EasingCatalog.families[1][0].easing)
                onDismiss()
            }
            MenuRow("Steps / Elastic Steps", enabled = !speedPanel, divider = true, active = family == 2) {
                state.setEasing(EasingCatalog.families[2][0].easing)
                onDismiss()
            }
            if (family == 1 && !speedPanel) {
                EasingCatalog.families[1].forEach { preset ->
                    MenuRow("  • ${stringResource(preset.label)}", enabled = true, divider = false) {
                        state.setEasing(preset.easing)
                        onDismiss()
                    }
                }
            }
            if (family == 2 && !speedPanel) {
                EasingCatalog.families[2].forEach { preset ->
                    MenuRow("  • ${stringResource(preset.label)}", enabled = true, divider = false) {
                        state.setEasing(preset.easing)
                        onDismiss()
                    }
                }
            }
            if (bezier && !speedPanel) {
                MenuRow(
                    if (wideOvershoot) "Standard Range (-0.4..1.4)" else "Extended Overshoot (-2..3)",
                    enabled = true,
                    divider = true,
                ) {
                    onToggleWide()
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun MenuRow(text: String, enabled: Boolean, divider: Boolean, active: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .drawBehind { if (divider) drawRect(Am.MenuLine, size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) },
    ) {
        Text(
            text,
            color = if (active) Am.AccentLit else Am.OnDark,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp).alpha(if (enabled) 1f else DIM),
        )
    }
}
