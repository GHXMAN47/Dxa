package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.absentmotion.editor.EditorState
import app.absentmotion.model.Layer
import app.absentmotion.model.RangeSelector
import app.absentmotion.model.TextAnimator
import app.absentmotion.model.TextAnimatorBasedOn
import app.absentmotion.model.TextAnimatorShape
import app.absentmotion.model.TextPreset
import app.absentmotion.model.TextPresetCategories
import app.absentmotion.model.TextPresets
import app.absentmotion.model.enablePerCharacter3D
import app.absentmotion.model.textAnimators
import app.absentmotion.model.withEnablePerCharacter3D
import app.absentmotion.model.withTextAnimators
import app.absentmotion.model.withTextPreset
import app.absentmotion.ui.theme.Am

private val animatorProperties = listOf(
    "Anchor Point", "Position", "Scale", "Skew", "Skew Axis", "Rotation", "Opacity",
    "Fill Color", "Stroke Color", "Stroke Width", "Tracking Amount", "Character Offset", "Blur",
)

@Composable
fun TextAnimatorPanel(state: EditorState, modifier: Modifier = Modifier) {
    val layer: Layer? = state.selected
    val animators: List<TextAnimator> = layer?.textAnimators ?: emptyList()
    var menuOpen by remember { mutableStateOf(false) }
    var browserOpen by remember(state.textPresetBrowserOpen) { mutableStateOf(state.textPresetBrowserOpen) }
    if (state.textPresetBrowserOpen && !browserOpen) browserOpen = true
    if (browserOpen) state.textPresetBrowserOpen = true

    Column(modifier.fillMaxSize().padding(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { state.textPresetBrowserOpen = true; browserOpen = true }) { Text("Presets") }
            Button(onClick = { menuOpen = true }) { Text("+ Animate") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = Am.Field) {
                animatorProperties.forEach { prop ->
                    DropdownMenuItem(text = { Text(prop, color = Am.OnDark) }, onClick = {
                        menuOpen = false
                        addAnimatorProperty(state, prop)
                    })
                }
            }
            Spacer(Modifier.weight(1f))
            Text("Per-char 3D", fontWeight = FontWeight.Medium, color = Am.OnDark)
            PanelSwitch(layer?.enablePerCharacter3D == true) { on ->
                state.editSelected { it.withEnablePerCharacter3D(on) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (animators.isEmpty()) {
            Text("Tap + Animate or Presets to animate text", color = Color.Gray, modifier = Modifier.padding(8.dp))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            animators.forEachIndexed { index, animator ->
                AnimatorCard(state, index, animator)
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    if (state.textPresetBrowserOpen || browserOpen) {
        TextPresetBrowserDialog(state) { browserOpen = false; state.textPresetBrowserOpen = false }
    }
}

private fun addAnimatorProperty(state: EditorState, prop: String) {
    state.editSelected { layer ->
        val list = layer.textAnimators.toMutableList()
        if (list.isEmpty()) list.add(TextAnimator())
        val a = list[0]
        val na = when (prop) {
            "Anchor Point" -> a.copy(anchorPoint = floatArrayOf(0f, 0f, 0f))
            "Position" -> a.copy(position = floatArrayOf(0f, 0f, 0f))
            "Scale" -> a.copy(scale = floatArrayOf(1f, 1f, 1f))
            "Skew" -> a.copy(skew = 0f)
            "Skew Axis" -> a.copy(skewAxis = 0f)
            "Rotation" -> a.copy(rotation = floatArrayOf(0f, 0f, 0f))
            "Opacity" -> a.copy(opacity = 1f)
            "Fill Color" -> a.copy(fillColor = 0xFFFFFF)
            "Stroke Color" -> a.copy(strokeColor = 0x000000)
            "Stroke Width" -> a.copy(strokeWidth = 1f)
            "Tracking Amount" -> a.copy(trackingAmount = 0f)
            "Character Offset" -> a.copy(characterOffset = 0f)
            "Blur" -> a.copy(blurX = 0f, blurY = 0f)
            else -> a
        }
        list[0] = na
        layer.withTextAnimators(list)
    }
}

@Composable
private fun AnimatorCard(state: EditorState, index: Int, animator: TextAnimator) {
    var advanced by remember(index) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(4.dp)) {
        Text("Animator ${index + 1}", fontWeight = FontWeight.Bold)
        Text("Range Selector ${index + 1}", fontWeight = FontWeight.SemiBold)
        RangeSelectorEditor(state, index, animator.rangeSelector)
        Text("Advanced", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide Advanced" else "Show Advanced") }
        if (advanced) {
            AdvancedRangeEditor(state, index, animator.rangeSelector)
        }
        // properties
        animator.anchorPoint?.let { arr ->
            FloatArray3Editor(state, index, "Anchor Point", arr) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(anchorPoint = n); l.withTextAnimators(list)
            } }
        }
        animator.position?.let { arr ->
            FloatArray3Editor(state, index, "Position", arr) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(position = n); l.withTextAnimators(list)
            } }
        }
        animator.scale?.let { arr ->
            FloatArray3Editor(state, index, "Scale", arr) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(scale = n); l.withTextAnimators(list)
            } }
        }
        animator.skew?.let { v ->
            FloatEditor(state, index, "Skew", v, -360f, 360f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(skew = n); l.withTextAnimators(list)
            } }
        }
        animator.skewAxis?.let { v ->
            FloatEditor(state, index, "Skew Axis", v, -360f, 360f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(skewAxis = n); l.withTextAnimators(list)
            } }
        }
        animator.rotation?.let { arr ->
            FloatArray3Editor(state, index, "Rotation", arr) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(rotation = n); l.withTextAnimators(list)
            } }
        }
        animator.opacity?.let { v ->
            FloatEditor(state, index, "Opacity", v, 0f, 1f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(opacity = n); l.withTextAnimators(list)
            } }
        }
        animator.fillColor?.let { c ->
            ColorEditor(state, "Fill Color", c) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(fillColor = n); l.withTextAnimators(list)
            } }
        }
        animator.strokeColor?.let { c ->
            ColorEditor(state, "Stroke Color", c) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(strokeColor = n); l.withTextAnimators(list)
            } }
        }
        animator.strokeWidth?.let { v ->
            FloatEditor(state, index, "Stroke Width", v, 0f, 100f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(strokeWidth = n); l.withTextAnimators(list)
            } }
        }
        animator.trackingAmount?.let { v ->
            FloatEditor(state, index, "Tracking", v, -100f, 100f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(trackingAmount = n); l.withTextAnimators(list)
            } }
        }
        animator.characterOffset?.let { v ->
            FloatEditor(state, index, "Character Offset", v, -100f, 100f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(characterOffset = n); l.withTextAnimators(list)
            } }
        }
        animator.blurX?.let { v ->
            FloatEditor(state, index, "Blur X", v, 0f, 200f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(blurX = n); l.withTextAnimators(list)
            } }
        }
        animator.blurY?.let { v ->
            FloatEditor(state, index, "Blur Y", v, 0f, 200f) { n -> state.editSelected { l ->
                val list = l.textAnimators.toMutableList(); if (index in list.indices) list[index] = list[index].copy(blurY = n); l.withTextAnimators(list)
            } }
        }
    }
}

@Composable
private fun RangeSelectorEditor(state: EditorState, index: Int, rs: RangeSelector) {
    Column {
        LabeledSlider("Start", rs.start, 0f, 100f) { v -> updateRS(state, index, rs.copy(start = v)) }
        LabeledSlider("End", rs.end, 0f, 100f) { v -> updateRS(state, index, rs.copy(end = v)) }
        LabeledSlider("Offset", rs.offset, -100f, 100f) { v -> updateRS(state, index, rs.copy(offset = v)) }
    }
}

private fun updateRS(state: EditorState, index: Int, newRs: RangeSelector) {
    state.editSelected { l ->
        val list = l.textAnimators.toMutableList()
        if (index in list.indices) list[index] = list[index].copy(rangeSelector = newRs)
        l.withTextAnimators(list)
    }
}

@Composable
private fun AdvancedRangeEditor(state: EditorState, index: Int, rs: RangeSelector) {
    Column {
        Text("Based On: ${rs.basedOn}")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextAnimatorBasedOn.values().forEach { b ->
                TextButton(onClick = { updateRS(state, index, rs.copy(basedOn = b)) }) { Text(b.name.take(4)) }
            }
        }
        Text("Shape: ${rs.shape}")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextAnimatorShape.values().forEach { s ->
                TextButton(onClick = { updateRS(state, index, rs.copy(shape = s)) }) { Text(s.name.take(4)) }
            }
        }
        LabeledSlider("Ease High", rs.easeHigh, 0f, 1f) { v -> updateRS(state, index, rs.copy(easeHigh = v)) }
        LabeledSlider("Ease Low", rs.easeLow, 0f, 1f) { v -> updateRS(state, index, rs.copy(easeLow = v)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Randomize Order")
            Spacer(Modifier.width(8.dp))
            PanelSwitch(rs.randomizeOrder) { v -> updateRS(state, index, rs.copy(randomizeOrder = v)) }
        }
        Text("Random Seed: ${rs.randomSeed}")
        LabeledSlider("Seed", rs.randomSeed.toFloat(), 0f, 1000f) { v -> updateRS(state, index, rs.copy(randomSeed = v.toInt())) }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
    Column {
        val suffix = if (label == "Start" || label == "End" || label == "Offset") "%" else ""
        Text("$label: ${"%.1f".format(value)}$suffix", color = Am.OnDark)
        ThinSlider(value, onChange, Modifier.fillMaxWidth(), valueRange = min..max)
    }
}

@Composable
private fun FloatEditor(state: EditorState, index: Int, label: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
    Column {
        val display = if (label.contains("Blur")) "${"%.0f".format(value)}" else "${"%.2f".format(value)}"
        Text("$label: $display", color = Am.OnDark)
        ThinSlider(value, onChange, Modifier.fillMaxWidth(), valueRange = min..max)
    }
}

@Composable
private fun FloatArray3Editor(state: EditorState, index: Int, label: String, arr: FloatArray, onChange: (FloatArray) -> Unit) {
    val suffixes = listOf("X", "Y", "Z")
    Column {
        Text(label, color = Am.OnDark)
        for (i in 0..2) {
            val v = arr.getOrElse(i) { 0f }
            val axis = suffixes.getOrElse(i) { (i + 1).toString() }
            val display = if (label == "Scale") "${label} $axis: ${(v * 100f).toInt()}%" else "$label $axis: ${"%.2f".format(v)}"
            Text(display, color = Am.OnDark)
            ThinSlider(v, { nv ->
                val n = arr.copyOf()
                if (i < n.size) n[i] = nv else {}
                onChange(n)
            }, Modifier.fillMaxWidth(), valueRange = 0f..8f)
        }
    }
}

@Composable
private fun ColorEditor(state: EditorState, label: String, color: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label)
        Spacer(Modifier.width(8.dp))
        ColourSwatch(color, 24.dp) {
            state.fullColor = app.absentmotion.editor.FullColor(color) { c, _ -> onChange(c) }
        }
    }
}

@Composable
private fun TextPresetBrowserDialog(state: EditorState, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    val favs = remember { mutableSetOf<String>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
        title = { Text("Text Presets", color = Am.OnDark) },
        text = {
            Column(Modifier.fillMaxWidth().height(400.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search") }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Favorites")
                    Spacer(Modifier.width(8.dp))
                    PanelSwitch(favoritesOnly) { favoritesOnly = it }
                }
                val filtered = TextPresets.filter { p ->
                    (query.isBlank() || p.name.contains(query, ignoreCase = true)) &&
                        (!favoritesOnly || favs.contains(p.name))
                }
                val cats = TextPresetCategories
                cats.forEach { cat ->
                    val inCat = filtered.filter { it.category == cat }
                    if (inCat.isNotEmpty()) {
                        Text(cat, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                        inCat.forEach { preset ->
                            TextButton(onClick = {
                                state.editSelected { it.withTextPreset(preset) }
                                if (preset.perCharacter3D) state.editSelected { it.withEnablePerCharacter3D(true) }
                                favs.add(preset.name)
                                onDismiss()
                            }) {
                                Text(preset.name)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
