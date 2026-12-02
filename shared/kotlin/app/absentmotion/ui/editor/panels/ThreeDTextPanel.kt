package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.FullColor
import app.absentmotion.editor.KeyTarget
import app.absentmotion.effects.EffectParam
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatColor
import app.absentmotion.model.parseColor
import app.absentmotion.model.withKeyframes
import app.absentmotion.ui.theme.Am

private val ParamExtrudeDepth = EffectParam("extrudeDepth", "Extrusion Depth", "float", "20", 0f, 150f, 0.5f)
private val ParamBevelDepth = EffectParam("bevelDepth", "Bevel Depth", "float", "2", 0f, 25f, 0.2f)
private val ParamFov = EffectParam("fov", "Perspective / FOV", "float", "60", 20f, 120f, 0.5f, unit = "°")
private val ParamTextureScale = EffectParam("textureScale", "Texture Scale", "float", "1", 0.1f, 10f, 0.05f)
private val ParamLightX = EffectParam("lightX", "Light Angle X", "float", "45", -180f, 180f, 1f, unit = "°")
private val ParamLightY = EffectParam("lightY", "Light Angle Y", "float", "45", -180f, 180f, 1f, unit = "°")
private val ParamMetallic = EffectParam("metallic", "Metallic", "float", "50", 0f, 100f, 1f, unit = "%")
private val ParamSpecular = EffectParam("specular", "Specular Shine", "float", "50", 0f, 100f, 1f, unit = "%")
private val ParamAmbient = EffectParam("ambient", "Ambient Shading", "float", "30", 0f, 100f, 1f, unit = "%")
private val ParamRotX = EffectParam("rotX", "Rotation X", "float", "0", -360f, 360f, 0.5f, unit = "°")
private val ParamRotY = EffectParam("rotY", "Rotation Y", "float", "0", -360f, 360f, 0.5f, unit = "°")
private val ParamRotZ = EffectParam("rotZ", "Rotation Z", "float", "0", -360f, 360f, 0.5f, unit = "°")
private val ParamPosZ = EffectParam("posZ", "Position Z", "float", "0", -500f, 500f, 1f)

private val ThreeDPropKeys: Map<String, Pair<String, String>> = mapOf(
    "extrudeDepth" to ("float" to "20"),
    "bevelDepth" to ("float" to "2"),
    "fov" to ("float" to "60"),
    "textureScale" to ("float" to "1"),
    "lightX" to ("float" to "45"),
    "lightY" to ("float" to "45"),
    "metallic" to ("float" to "50"),
    "specular" to ("float" to "50"),
    "ambient" to ("float" to "30"),
    "rotX" to ("float" to "0"),
    "rotY" to ("float" to "0"),
    "rotZ" to ("float" to "0"),
    "posZ" to ("float" to "0"),
    "frontColor" to ("color" to "#ffffffff"),
    "bevelColor" to ("color" to "#ffe8ecf5"),
    "sideColor" to ("color" to "#ff7a8292"),
)

private fun Layer.read3DBool(primary: String, fallback: String? = null, default: Boolean = false): Boolean {
    val raw = propText(primary) ?: node[primary] ?: fallback?.let { propText(it) ?: node[it] }
    return when (raw) {
        "true", "1" -> true
        "false", "0" -> false
        else -> default
    }
}

private fun Layer.read3DStr(primary: String, fallback: String? = null, default: String): String =
    propText(primary) ?: node[primary] ?: fallback?.let { propText(it) ?: node[it] } ?: default

private fun Layer.read3DRaw(param: EffectParam, fallbackKey: String? = null): String =
    propText(param.id) ?: node[param.id] ?: fallbackKey?.let { propText(it) ?: node[it] } ?: param.default

private fun Layer.withKeyframed3DProp(name: String, type: String, keys: List<Keyframe>): Layer {
    val ensured = withProp(name, type, keys.firstOrNull()?.v ?: "")
    val base = ensured.element(PropRef.shape(name)) ?: XmlNode("property", linkedMapOf("name" to name, "type" to type))
    return ensured.withElement(PropRef.shape(name), base.withKeyframes(keys))
}

private fun Layer.withStatic3DProp(name: String, type: String, value: String): Layer =
    withProp(name, type, value)

@Composable
internal fun ThreeDTextPanel(state: EditorState, layer: Layer, modifier: Modifier = Modifier) {
    var section by remember { mutableIntStateOf(0) }
    val sections = listOf("Geometry", "Material & Textures", "Lighting & Reflection", "3D Transform")
    var category by remember { mutableStateOf("All") }
    val categories = listOf("All", "Outros", "Intros", "Materials")
    var activeProp by remember { mutableStateOf("extrudeDepth") }
    val ease = "cubicBezier 0.25 0.1 0.25 1"

    SideEffect {
        val (kind, fallback) = ThreeDPropKeys[activeProp] ?: ("float" to "0")
        state.keyTarget = KeyTarget(PropRef.shape(activeProp), fallback, kind)
    }

    val presets: List<Triple<String, String, () -> Unit>> = listOf(
        Triple("AE Chrome Outro", "Outros") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Chrome")
                    .withStatic3DProp("frontColor", "color", "#ffe8eef7")
                    .withStatic3DProp("bevelColor", "color", "#ffffffff")
                    .withStatic3DProp("sideColor", "color", "#ff5c6678")
                    .withStatic3DProp("bevelStyle", "text", "Round")
                    .withStatic3DProp("bevelDepth", "float", "10")
                    .withStatic3DProp("extrudeDepth", "float", "42")
                    .withStatic3DProp("fov", "float", "45")
                    .withStatic3DProp("metallic", "float", "95")
                    .withStatic3DProp("specular", "float", "92")
                    .withStatic3DProp("lightX", "float", "-60")
                    .withStatic3DProp("lightY", "float", "35")
                    .withKeyframed3DProp("rotY", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "-18", ease)))
                    .withKeyframed3DProp("rotX", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "8", ease)))
                    .withKeyframed3DProp("posZ", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "-180", ease)))
            }
        },
        Triple("Royal Gold Outro", "Outros") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Gold")
                    .withStatic3DProp("frontColor", "color", "#fff5c747")
                    .withStatic3DProp("bevelColor", "color", "#ffffe899")
                    .withStatic3DProp("sideColor", "color", "#ff8e6114")
                    .withStatic3DProp("bevelStyle", "text", "Sharp")
                    .withStatic3DProp("bevelDepth", "float", "8")
                    .withStatic3DProp("extrudeDepth", "float", "38")
                    .withStatic3DProp("metallic", "float", "90")
                    .withStatic3DProp("specular", "float", "88")
                    .withStatic3DProp("lightX", "float", "45")
                    .withKeyframed3DProp("rotY", "float", listOf(Keyframe(0f, "-24"), Keyframe(1f, "18", ease)))
                    .withKeyframed3DProp("rotX", "float", listOf(Keyframe(0f, "10"), Keyframe(1f, "-6", ease)))
                    .withKeyframed3DProp("posZ", "float", listOf(Keyframe(0f, "40"), Keyframe(1f, "-140", ease)))
            }
        },
        Triple("Cyber Glass Neon Outro", "Outros") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Neon")
                    .withStatic3DProp("frontColor", "color", "#ff5cf2ff")
                    .withStatic3DProp("bevelColor", "color", "#ffffffff")
                    .withStatic3DProp("sideColor", "color", "#ff7b1fa2")
                    .withStatic3DProp("bevelStyle", "text", "Round")
                    .withStatic3DProp("bevelDepth", "float", "6")
                    .withStatic3DProp("extrudeDepth", "float", "30")
                    .withStatic3DProp("metallic", "float", "65")
                    .withStatic3DProp("specular", "float", "95")
                    .withKeyframed3DProp("rotY", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "22", ease)))
                    .withKeyframed3DProp("rotZ", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "-4", ease)))
                    .withKeyframed3DProp("posZ", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "-220", ease)))
            }
        },
        Triple("Dark Carbon Spin Outro", "Outros") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Carbon")
                    .withStatic3DProp("frontColor", "color", "#ff2a2d34")
                    .withStatic3DProp("bevelColor", "color", "#ff687082")
                    .withStatic3DProp("sideColor", "color", "#ff121418")
                    .withStatic3DProp("bevelStyle", "text", "Sharp")
                    .withStatic3DProp("bevelDepth", "float", "6")
                    .withStatic3DProp("extrudeDepth", "float", "45")
                    .withStatic3DProp("metallic", "float", "72")
                    .withStatic3DProp("specular", "float", "82")
                    .withKeyframed3DProp("rotY", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "360", ease)))
                    .withKeyframed3DProp("posZ", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "-160", ease)))
            }
        },
        Triple("3D Z-Sink Fade Outro", "Outros") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("extrudeDepth", "float", "28")
                    .withKeyframed3DProp("posZ", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "-420", ease)))
                    .withKeyframed3DProp("rotX", "float", listOf(Keyframe(0f, "0"), Keyframe(1f, "24", ease)))
            }
        },
        Triple("3D Title Slam", "Intros") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Brushed Metal")
                    .withStatic3DProp("frontColor", "color", "#ffcfd5df")
                    .withStatic3DProp("bevelColor", "color", "#fff2f5fa")
                    .withStatic3DProp("sideColor", "color", "#ff535a66")
                    .withStatic3DProp("bevelStyle", "text", "Sharp")
                    .withStatic3DProp("bevelDepth", "float", "5")
                    .withKeyframed3DProp("posZ", "float", listOf(Keyframe(0f, "360"), Keyframe(0.55f, "0", ease)))
                    .withKeyframed3DProp("rotX", "float", listOf(Keyframe(0f, "-18"), Keyframe(0.55f, "0", ease)))
                    .withKeyframed3DProp("extrudeDepth", "float", listOf(Keyframe(0f, "54"), Keyframe(0.55f, "32", ease)))
            }
        },
        Triple("Clean White 3D Extrude", "Materials") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Matte")
                    .withStatic3DProp("frontColor", "color", "#ffffffff")
                    .withStatic3DProp("bevelColor", "color", "#ffe6ebf5")
                    .withStatic3DProp("sideColor", "color", "#ff8a94a6")
                    .withStatic3DProp("bevelStyle", "text", "Round")
                    .withStatic3DProp("bevelDepth", "float", "4")
                    .withStatic3DProp("extrudeDepth", "float", "28")
                    .withKeyframed3DProp("rotY", "float", listOf(Keyframe(0f, "-14"), Keyframe(1f, "10", ease)))
            }
        },
        Triple("Liquid Chrome", "Materials") {
            state.editSelected { l ->
                l.withStatic3DProp("3dEnabled", "text", "true")
                    .withStatic3DProp("materialType", "text", "Chrome")
                    .withStatic3DProp("frontColor", "color", "#ffeaf0fa")
                    .withStatic3DProp("bevelColor", "color", "#ffffffff")
                    .withStatic3DProp("sideColor", "color", "#ff646e80")
                    .withStatic3DProp("bevelStyle", "text", "Convex")
                    .withStatic3DProp("bevelDepth", "float", "9")
                    .withStatic3DProp("extrudeDepth", "float", "36")
                    .withStatic3DProp("metallic", "float", "100")
                    .withStatic3DProp("specular", "float", "100")
                    .withStatic3DProp("envReflection", "text", "true")
                    .withKeyframed3DProp("lightX", "float", listOf(Keyframe(0f, "-80"), Keyframe(1f, "80", ease)))
                    .withKeyframed3DProp("rotY", "float", listOf(Keyframe(0f, "-12"), Keyframe(1f, "12", ease)))
            }
        },
    )

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text("Presets", color = Am.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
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
                Box(Modifier.width(114.dp).height(44.dp).background(Am.Field, RoundedCornerShape(8.dp)).clickable { apply() }.padding(6.dp), contentAlignment = Alignment.Center) {
                    Text(name, color = Am.OnDark, fontSize = 10.sp, maxLines = 2, textAlign = TextAlign.Center)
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
                    Text(title, color = if (section == i) Color.Black else Am.OnDark, fontSize = 10.sp, maxLines = 1, textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val onSelect = { propId: String -> activeProp = propId }
        when (section) {
            0 -> GeometrySection(state, layer, activeProp, onSelect)
            1 -> MaterialSection(state, layer, activeProp, onSelect)
            2 -> LightingSection(state, layer, activeProp, onSelect)
            3 -> TransformSection(state, layer, activeProp, onSelect)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = Am.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
private fun ToggleRow(state: EditorState, layer: Layer, key: String, fallbackKey: String? = null, label: String) {
    val active = layer.read3DBool(key, fallbackKey)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, color = Am.OnDark, fontSize = 12.sp)
        Box(
            Modifier.width(48.dp).height(24.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(12.dp))
                .clickable { state.editSelected { it.withStatic3DProp(key, "text", if (active) "false" else "true") } },
            contentAlignment = Alignment.Center,
        ) {
            Text(if (active) "On" else "Off", color = if (active) Color.Black else Am.OnDark, fontSize = 10.sp)
        }
    }
}

@Composable
private fun KeyedFloatRow(
    state: EditorState,
    layer: Layer,
    param: EffectParam,
    fallbackKey: String? = null,
    activeProp: String,
    onSelect: (String) -> Unit,
) {
    val raw = layer.read3DRaw(param, fallbackKey)
    val ref = PropRef.shape(param.id)
    val keyed = layer.keyframes(ref).isNotEmpty()
    EffectNumbers(
        state = state,
        param = param,
        raw = raw,
        enabled = true,
        active = activeProp == param.id,
        select = { onSelect(param.id) },
        keyframed = keyed,
    ) { valueText, gesture ->
        onSelect(param.id)
        state.editSelected(if (gesture) "3d-${param.id}" else null) { it.withProp(param.id, "float", valueText) }
    }
}

@Composable
private fun ColorSwatchRow(
    state: EditorState,
    layer: Layer,
    propName: String,
    label: String,
    defaultColor: Int,
    activeProp: String,
    onSelect: (String) -> Unit,
) {
    val current = parseColor(layer.propText(propName) ?: layer.node[propName]) ?: defaultColor
    val isKeyed = layer.keyframes(PropRef.shape(propName)).isNotEmpty()
    val active = activeProp == propName
    Row(
        Modifier.fillMaxWidth().height(40.dp).clickable {
            onSelect(propName)
            state.fullColor = FullColor(current) { picked, drag ->
                state.editSelected(if (drag) "3d-$propName" else null) { it.withProp(propName, "color", formatColor(picked)) }
            }
        }.padding(vertical = 4.dp),
        Arrangement.SpaceBetween,
        Alignment.CenterVertically,
    ) {
        Text(
            if (isKeyed) "$label \u25C7" else label,
            color = if (active) Am.Accent else Am.OnDark,
            fontSize = 12.sp,
        )
        Box(
            Modifier.width(72.dp).height(26.dp)
                .background(Color(current), RoundedCornerShape(6.dp))
                .border(1.dp, if (active) Am.Accent else Am.Caption, RoundedCornerShape(6.dp)),
        )
    }
}

@Composable
private fun GeometrySection(state: EditorState, layer: Layer, activeProp: String, onSelect: (String) -> Unit) {
    SectionTitle("Geometry")
    ToggleRow(state, layer, "3dEnabled", "enable3dText", "Enable 3D Text")
    KeyedFloatRow(state, layer, ParamExtrudeDepth, "extrusionDepth", activeProp, onSelect)
    Text("Bevel Style", color = Am.OnDark, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
    val styles = listOf("None", "Sharp", "Round", "Concave", "Convex")
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        styles.forEach { s ->
            val active = layer.read3DStr("bevelStyle", default = "None") == s
            Box(
                Modifier.weight(1f).height(30.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(4.dp))
                    .clickable {
                        state.editSelected { l ->
                            val curDepth = l.read3DRaw(ParamBevelDepth).toFloatOrNull() ?: 0f
                            val updated = l.withStatic3DProp("bevelStyle", "text", s)
                            if (s != "None" && curDepth <= 0.1f) updated.withStatic3DProp("bevelDepth", "float", "4") else updated
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Text(s, color = if (active) Color.Black else Am.OnDark, fontSize = 10.sp) }
        }
    }
    Spacer(Modifier.height(4.dp))
    KeyedFloatRow(state, layer, ParamBevelDepth, null, activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamFov, "perspective", activeProp, onSelect)
}

private data class MaterialDefaults(
    val front: String,
    val bevel: String,
    val side: String,
    val metal: String,
    val spec: String,
    val env: String,
)

private fun Layer.withMaterialPreset(preset: String): Layer {
    val d = when (preset) {
        "Chrome" -> MaterialDefaults("#ffe8eef7", "#ffffffff", "#ff5c6678", "95", "92", "true")
        "Gold" -> MaterialDefaults("#fff5c747", "#ffffe899", "#ff8e6114", "90", "88", "true")
        "Brushed Metal" -> MaterialDefaults("#ffcfd5df", "#fff2f5fa", "#ff535a66", "78", "72", "false")
        "Glass" -> MaterialDefaults("#c7d1f0ff", "#f0f5ffff", "#a657a3d6", "35", "95", "true")
        "Neon" -> MaterialDefaults("#ff5cf2ff", "#ffffffff", "#ff7b1fa2", "65", "95", "false")
        "Carbon" -> MaterialDefaults("#ff2a2d34", "#ff687082", "#ff121418", "72", "82", "false")
        else -> MaterialDefaults("#ffffffff", "#ffe6ebf5", "#ff8a94a6", "20", "35", "false")
    }
    return withStatic3DProp("materialType", "text", preset)
        .withStatic3DProp("frontColor", "color", d.front)
        .withStatic3DProp("bevelColor", "color", d.bevel)
        .withStatic3DProp("sideColor", "color", d.side)
        .withStatic3DProp("metallic", "float", d.metal)
        .withStatic3DProp("specular", "float", d.spec)
        .withStatic3DProp("envReflection", "text", d.env)
}

@Composable
private fun MaterialSection(state: EditorState, layer: Layer, activeProp: String, onSelect: (String) -> Unit) {
    SectionTitle("Material & Textures")
    Text("Material Preset", color = Am.OnDark, fontSize = 12.sp)
    val presets = listOf("Matte", "Chrome", "Gold", "Brushed Metal", "Glass", "Neon", "Carbon")
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
        presets.take(4).forEach { p ->
            val active = layer.read3DStr("materialType", "materialPreset", "Matte") == p
            Box(Modifier.weight(1f).height(30.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(4.dp))
                .clickable { state.editSelected { it.withMaterialPreset(p) } }, contentAlignment = Alignment.Center) {
                Text(p, color = if (active) Color.Black else Am.OnDark, fontSize = 9.sp, maxLines = 1)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
        presets.drop(4).forEach { p ->
            val active = layer.read3DStr("materialType", "materialPreset", "Matte") == p
            Box(Modifier.weight(1f).height(30.dp).background(if (active) Am.Accent else Am.Field, RoundedCornerShape(4.dp))
                .clickable { state.editSelected { it.withMaterialPreset(p) } }, contentAlignment = Alignment.Center) {
                Text(p, color = if (active) Color.Black else Am.OnDark, fontSize = 9.sp, maxLines = 1)
            }
        }
    }
    ColorSwatchRow(state, layer, "frontColor", "Front Color", 0xFFFFFFFF.toInt(), activeProp, onSelect)
    ColorSwatchRow(state, layer, "bevelColor", "Bevel Color", 0xFFE8ECF5.toInt(), activeProp, onSelect)
    ColorSwatchRow(state, layer, "sideColor", "Side Color", 0xFF7A8292.toInt(), activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamTextureScale, null, activeProp, onSelect)
    ToggleRow(state, layer, "textureTile", null, "Tile")
}

@Composable
private fun LightingSection(state: EditorState, layer: Layer, activeProp: String, onSelect: (String) -> Unit) {
    SectionTitle("Lighting & Reflection")
    KeyedFloatRow(state, layer, ParamLightX, "lightAngleX", activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamLightY, "lightAngleY", activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamMetallic, null, activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamSpecular, null, activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamAmbient, null, activeProp, onSelect)
    ToggleRow(state, layer, "envReflection", null, "Environment Reflection / Light Sweep")
}

@Composable
private fun TransformSection(state: EditorState, layer: Layer, activeProp: String, onSelect: (String) -> Unit) {
    SectionTitle("3D Transform")
    KeyedFloatRow(state, layer, ParamRotX, null, activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamRotY, null, activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamRotZ, null, activeProp, onSelect)
    KeyedFloatRow(state, layer, ParamPosZ, null, activeProp, onSelect)
}