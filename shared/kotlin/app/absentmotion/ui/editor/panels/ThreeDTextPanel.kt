package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.editor.EditorState
import app.absentmotion.model.Layer
import app.absentmotion.ui.theme.Am

@Composable
internal fun ThreeDTextPanel(state: EditorState, layer: Layer, modifier: Modifier = Modifier) {
    var section by remember { mutableStateOf(0) }
    val sections = listOf("Geometry", "Material & Textures", "Lighting & Reflection", "3D Transform")
    var category by remember { mutableStateOf("All") }
    val categories = listOf("All", "Outros", "Intros", "Materials")
    val presets = listOf(
        Triple("AE Chrome Outro", "Outros", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Chrome")
                .with("bevelStyle", "Round")
                .with("bevelDepth", "10")
                .with("extrusionDepth", "42")
                .with("perspective", "45")
                .with("rotY", "-18")
                .with("rotX", "8")
                .with("posZ", "0")
                .with("lightAngleX", "-60")) }
        }),
        Triple("Royal Gold Outro", "Outros", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Gold")
                .with("bevelStyle", "Sharp")
                .with("bevelDepth", "8")
                .with("extrusionDepth", "38")
                .with("lightAngleX", "45")) }
        }),
        Triple("Cyber Glass Neon Outro", "Outros", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Glossy / Glass")
                .with("bevelStyle", "Round")) }
        }),
        Triple("Dark Carbon Spin Outro", "Outros", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Carbon")
                .with("extrusionDepth", "45")) }
        }),
        Triple("3D Z-Sink Fade Outro", "Outros", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("posZ", "0")
                .with("rotX", "0")) }
        }),
        Triple("3D Title Slam", "Intros", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Brushed Metal")
                .with("posZ", "320")) }
        }),
        Triple("Clean White 3D Extrude", "Materials", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Matte")
                .with("bevelStyle", "Round")) }
        }),
        Triple("Liquid Chrome", "Materials", {
            state.editSelected { l -> l.copy(node = l.node
                .with("enable3dText", "true")
                .with("materialPreset", "Chrome")
                .with("bevelStyle", "Convex")
                .with("envReflection", "true")) }
        }),
    )
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text("Presets", color = Am.Accent, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            categories.forEach { c ->
                Box(Modifier.height(28.dp).background(if (category == c) Am.Accent else Am.Field, RoundedCornerShape(14.dp)).clickable { category = c }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(c, color = if (category == c) Color.Black else Am.OnDark, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            presets.filter { category == "All" || it.second == category }.forEach { (name, _, apply) ->
                Box(Modifier.width(110.dp).height(44.dp).background(Am.Field, RoundedCornerShape(8.dp)).clickable { apply() }.padding(6.dp), contentAlignment = Alignment.Center) {
                    Text(name, color = Am.OnDark, fontSize = 10.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            sections.forEachIndexed { i, title ->
                Box(
                    Modifier.weight(1f).height(36.dp).background(if (section == i) Am.Accent else Am.Field, RoundedCornerShape(6.dp))
                        .clickable { section = i }, contentAlignment = Alignment.Center,
                ) {
                    Text(title, color = if (section == i) Color.Black else Am.OnDark, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        when (section) {
            0 -> GeometrySection(state, layer)
            1 -> MaterialSection(state, layer)
            2 -> LightingSection(state, layer)
            3 -> TransformSection(state, layer)
        }
    }
}

private fun Layer.bool(key: String, default: Boolean = false): Boolean = node[key] == "true" || (default && node[key] == null)
private fun Layer.float(key: String, default: Float): Float = node[key]?.toFloatOrNull() ?: default
private fun Layer.str(key: String, default: String): String = node[key] ?: default

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = Am.Accent, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
private fun ToggleRow(state: EditorState, layer: Layer, key: String, label: String) {
    val active = layer.bool(key)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, color = Am.OnDark, fontSize = 12.sp)
        Box(
            Modifier.width(48.dp).height(24.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(12.dp))
                .clickable { state.editSelected { it.copy(node = it.node.with(key, if (active) "false" else "true")) } },
            contentAlignment = Alignment.Center,
        ) {
            Text(if (active) "On" else "Off", color = if (active) Color.Black else Am.OnDark, fontSize = 10.sp)
        }
    }
}

@Composable
private fun SliderRow(state: EditorState, layer: Layer, key: String, label: String, min: Float, max: Float, default: Float, unit: String = "") {
    val value = layer.float(key, default)
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("$label: ${"%.2f".format(value)}$unit", color = Am.OnDark, fontSize = 12.sp)
        Slider(
            value = value.coerceIn(min, max),
            onValueChange = { v -> state.editSelected { it.copy(node = it.node.with(key, v.toString())) } },
            valueRange = min..max,
        )
    }
}

@Composable
private fun GeometrySection(state: EditorState, layer: Layer) {
    SectionTitle("Geometry")
    ToggleRow(state, layer, "enable3dText", "Enable 3D Text")
    SliderRow(state, layer, "extrusionDepth", "Extrusion Depth", 0f, 150f, 20f)
    Text("Bevel Style", color = Am.OnDark, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    val styles = listOf("None", "Sharp", "Round", "Concave", "Convex")    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        styles.forEach { s ->
            val active = layer.str("bevelStyle", "None") == s
            Box(
                Modifier.weight(1f).height(30.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(4.dp))
                    .clickable { state.editSelected { it.copy(node = it.node.with("bevelStyle", s)) } },
                contentAlignment = Alignment.Center,
            ) { Text(s, color = if (active) Color.Black else Am.OnDark, fontSize = 10.sp) }
        }
    }
    SliderRow(state, layer, "bevelDepth", "Bevel Depth", 0f, 25f, 2f)
    SliderRow(state, layer, "perspective", "Perspective / FOV", 20f, 120f, 60f, "°")
}

@Composable
private fun MaterialSection(state: EditorState, layer: Layer) {
    SectionTitle("Material & Textures")
    Text("Material Preset", color = Am.OnDark, fontSize = 12.sp)
    val presets = listOf("Matte", "Chrome", "Gold", "Brushed Metal", "Glossy / Glass", "Carbon")
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
        presets.take(3).forEach { p ->
            val active = layer.str("materialPreset", "Matte") == p
            Box(Modifier.weight(1f).height(30.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(4.dp)).clickable { state.editSelected { it.copy(node = it.node.with("materialPreset", p)) } }, contentAlignment = Alignment.Center) {
                Text(p, color = if (active) Color.Black else Am.OnDark, fontSize = 9.sp, maxLines = 1)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
        presets.drop(3).forEach { p ->
            val active = layer.str("materialPreset", "Matte") == p
            Box(Modifier.weight(1f).height(30.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(4.dp)).clickable { state.editSelected { it.copy(node = it.node.with("materialPreset", p)) } }, contentAlignment = Alignment.Center) {
                Text(p, color = if (active) Color.Black else Am.OnDark, fontSize = 9.sp, maxLines = 1)
            }
        }
    }
    SliderRow(state, layer, "textureScale", "Texture Scale", 0.1f, 10f, 1f)
    ToggleRow(state, layer, "textureTile", "Tile")
}

@Composable
private fun LightingSection(state: EditorState, layer: Layer) {
    SectionTitle("Lighting & Reflection")
    SliderRow(state, layer, "lightAngleX", "Light Angle X", -180f, 180f, 45f, "°")
    SliderRow(state, layer, "lightAngleY", "Light Angle Y", -180f, 180f, 45f, "°")
    SliderRow(state, layer, "metallic", "Metallic", 0f, 100f, 50f, "%")
    SliderRow(state, layer, "specular", "Specular Shine", 0f, 100f, 50f, "%")
    SliderRow(state, layer, "ambient", "Ambient Shading", 0f, 100f, 30f, "%")
    ToggleRow(state, layer, "envReflection", "Environment Reflection / Light Sweep")
}

@Composable
private fun TransformSection(state: EditorState, layer: Layer) {
    SectionTitle("3D Transform")
    SliderRow(state, layer, "rotX", "Rotation X", -180f, 180f, 0f, "°")
    SliderRow(state, layer, "rotY", "Rotation Y", -180f, 180f, 0f, "°")
    SliderRow(state, layer, "rotZ", "Rotation Z", -180f, 180f, 0f, "°")
    SliderRow(state, layer, "posZ", "Position Z", -500f, 500f, 0f)
}