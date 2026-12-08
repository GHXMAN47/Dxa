package app.absentmotion.model

enum class TextAnimatorBasedOn {
    Characters,
    CharactersExcludingSpaces,
    Words,
    Lines,
}

enum class TextAnimatorShape {
    Square,
    RampUp,
    RampDown,
    Triangle,
    Round,
    Smooth,
}

enum class SelectorCombineMode {
    Intersect,
    Add,
    Subtract,
    Min,
    Max,
}

enum class CharacterRangeMode {
    FullUnicode,
    PreserveCaseAndDigits,
}

enum class CharacterAlignment {
    Center,
    Left,
    Right,
    Bottom,
    Top,
}

data class RangeSelector(
    val start: Float = 0f,
    val end: Float = 100f,
    val offset: Float = 0f,
    val basedOn: TextAnimatorBasedOn = TextAnimatorBasedOn.Characters,
    val shape: TextAnimatorShape = TextAnimatorShape.Square,
    val easeHigh: Float = 0f,
    val easeLow: Float = 0f,
    val randomizeOrder: Boolean = false,
    val randomSeed: Int = 0,
    val mode: SelectorCombineMode = SelectorCombineMode.Intersect,
)

data class WigglySelector(
    val mode: SelectorCombineMode = SelectorCombineMode.Intersect,
    val maxAmount: Float = 100f,
    val minAmount: Float = -100f,
    val wigglesPerSecond: Float = 2f,
    val correlation: Float = 50f,
    val temporalPhase: Float = 0f,
    val spatialPhase: Float = 0f,
    val lockDimensions: Boolean = false,
    val randomSeed: Int = 0,
)

data class TextAnimator(
    val rangeSelector: RangeSelector = RangeSelector(),
    val anchorPoint: FloatArray? = null,
    val position: FloatArray? = null,
    val scale: FloatArray? = null,
    val skew: Float? = null,
    val skewAxis: Float? = null,
    val rotation: FloatArray? = null,
    val opacity: Float? = null,
    val fillColor: Int? = null,
    val colorAmount: Float? = null,
    val strokeColor: Int? = null,
    val strokeWidth: Float? = null,
    val trackingAmount: Float? = null,
    val characterOffset: Float? = null,
    val blurX: Float? = null,
    val blurY: Float? = null,
    val flickerAmount: Float? = null,
    val flickerSpeed: Float? = null,
    val characterValue: Float? = null,
    val characterRange: CharacterRangeMode? = null,
    val characterAlignment: CharacterAlignment? = null,
    val extraRangeSelectors: List<RangeSelector> = emptyList(),
    val wigglySelectors: List<WigglySelector> = emptyList(),
) {
    val allRangeSelectors: List<RangeSelector> get() = listOf(rangeSelector) + extraRangeSelectors

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TextAnimator) return false
        return rangeSelector == other.rangeSelector &&
            anchorPoint.contentEquals(other.anchorPoint) &&
            position.contentEquals(other.position) &&
            scale.contentEquals(other.scale) &&
            skew == other.skew &&
            skewAxis == other.skewAxis &&
            rotation.contentEquals(other.rotation) &&
            opacity == other.opacity &&
            fillColor == other.fillColor &&
            colorAmount == other.colorAmount &&
            strokeColor == other.strokeColor &&
            strokeWidth == other.strokeWidth &&
            trackingAmount == other.trackingAmount &&
            characterOffset == other.characterOffset &&
            blurX == other.blurX &&
            blurY == other.blurY &&
            flickerAmount == other.flickerAmount &&
            flickerSpeed == other.flickerSpeed &&
            characterValue == other.characterValue &&
            characterRange == other.characterRange &&
            characterAlignment == other.characterAlignment &&
            extraRangeSelectors == other.extraRangeSelectors &&
            wigglySelectors == other.wigglySelectors
    }

    override fun hashCode(): Int {
        var result = rangeSelector.hashCode()
        result = 31 * result + (anchorPoint?.contentHashCode() ?: 0)
        result = 31 * result + (position?.contentHashCode() ?: 0)
        result = 31 * result + (scale?.contentHashCode() ?: 0)
        result = 31 * result + (skew?.hashCode() ?: 0)
        result = 31 * result + (skewAxis?.hashCode() ?: 0)
        result = 31 * result + (rotation?.contentHashCode() ?: 0)
        result = 31 * result + (opacity?.hashCode() ?: 0)
        result = 31 * result + (fillColor?.hashCode() ?: 0)
        result = 31 * result + (colorAmount?.hashCode() ?: 0)
        result = 31 * result + (strokeColor?.hashCode() ?: 0)
        result = 31 * result + (strokeWidth?.hashCode() ?: 0)
        result = 31 * result + (trackingAmount?.hashCode() ?: 0)
        result = 31 * result + (characterOffset?.hashCode() ?: 0)
        result = 31 * result + (blurX?.hashCode() ?: 0)
        result = 31 * result + (blurY?.hashCode() ?: 0)
        result = 31 * result + (flickerAmount?.hashCode() ?: 0)
        result = 31 * result + (flickerSpeed?.hashCode() ?: 0)
        result = 31 * result + (characterValue?.hashCode() ?: 0)
        result = 31 * result + (characterRange?.hashCode() ?: 0)
        result = 31 * result + (characterAlignment?.hashCode() ?: 0)
        result = 31 * result + extraRangeSelectors.hashCode()
        result = 31 * result + wigglySelectors.hashCode()
        return result
    }
}

val Layer.enabled: Boolean get() = node["enabled"] != "false"

fun Layer.withEnabled(on: Boolean): Layer =
    copy(node = node.with("enabled", if (on) "true" else "false"))

val Layer.enablePerCharacter3D: Boolean get() = node["enablePerCharacter3D"] == "true"

fun Layer.withEnablePerCharacter3D(on: Boolean): Layer =
    copy(node = node.with("enablePerCharacter3D", if (on) "true" else null))

val Layer.textAnimators: List<TextAnimator> get() =
    node.children.filter { it.name == "textAnimator" }.map { it.toTextAnimator() }

fun Layer.withTextAnimators(list: List<TextAnimator>): Layer =
    copy(node = node.copy(children = node.children.filterNot { it.name == "textAnimator" } + list.map { it.toXmlNode() }))

fun Layer.addTextAnimator(animator: TextAnimator): Layer =
    withTextAnimators(textAnimators + animator)

/** A property reference inside the [index]th `<textAnimator>` child of this layer. */
fun animatorRef(index: Int, path: String): PropRef =
    PropRef(PropRef.Kind.Child, "textAnimator[$index]/$path")

fun Layer.textAnimatorNode(index: Int): XmlNode? =
    node.children.filter { it.name == "textAnimator" }.getOrNull(index)

fun Layer.withTextAnimatorNode(index: Int, change: (XmlNode) -> XmlNode): Layer {
    if (textAnimatorNode(index) == null) return this
    var at = -1
    return copy(node = node.copy(children = node.children.map { child ->
        if (child.name != "textAnimator") child
        else if (++at == index) change(child) else child
    }))
}

/**
 * The value of an animator leaf at the layer playhead. New scenes store every leaf as a child
 * element so it can carry keyframes; older scenes kept range-selector values as attributes.
 */
fun Layer.textAnimatorValue(index: Int, path: String, fallback: String): String {
    element(animatorRef(index, path))?.let { return it.valueAt(t) ?: fallback }
    val parent = path.substringBeforeLast('/', "")
    val attribute = path.substringAfterLast('/')
    if (parent.isEmpty()) return fallback
    return element(animatorRef(index, parent))?.get(attribute) ?: fallback
}

fun Layer.hasTextAnimatorValue(index: Int, path: String): Boolean = element(animatorRef(index, path)) != null

private fun XmlNode.leafValue(name: String): String? =
    child(name)?.let { node -> node.keyframes.firstOrNull()?.v ?: node["value"] } ?: this[name]

private fun XmlNode.floats(name: String): FloatArray? =
    leafValue(name)?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.toFloatArray()?.takeIf { it.isNotEmpty() }

private fun XmlNode.float(name: String): Float? = leafValue(name)?.finiteFloat()

private fun XmlNode.color(name: String): Int? {
    val hex = leafValue(name)?.removePrefix("#") ?: return null
    val value = hex.toLongOrNull(16) ?: return null
    return (if (hex.length <= 6) value or 0xFF000000L else value).toInt()
}

private fun XmlNode.toRangeSelector(): RangeSelector = RangeSelector(
    start = float("start") ?: 0f,
    end = float("end") ?: 100f,
    offset = float("offset") ?: 0f,
    basedOn = leafValue("basedOn")?.let { runCatching { TextAnimatorBasedOn.valueOf(it) }.getOrNull() }
        ?: TextAnimatorBasedOn.Characters,
    shape = leafValue("shape")?.let { runCatching { TextAnimatorShape.valueOf(it) }.getOrNull() }
        ?: TextAnimatorShape.Square,
    easeHigh = float("easeHigh") ?: 0f,
    easeLow = float("easeLow") ?: 0f,
    randomizeOrder = leafValue("randomizeOrder") == "true",
    randomSeed = leafValue("randomSeed")?.toIntOrNull() ?: 0,
    mode = leafValue("mode")?.let { runCatching { SelectorCombineMode.valueOf(it) }.getOrNull() }
        ?: SelectorCombineMode.Intersect,
)

private fun XmlNode.toWigglySelector(): WigglySelector = WigglySelector(
    mode = leafValue("mode")?.let { runCatching { SelectorCombineMode.valueOf(it) }.getOrNull() }
        ?: SelectorCombineMode.Intersect,
    maxAmount = float("maxAmount") ?: 100f,
    minAmount = float("minAmount") ?: -100f,
    wigglesPerSecond = float("wigglesPerSecond") ?: 2f,
    correlation = float("correlation") ?: 50f,
    temporalPhase = float("temporalPhase") ?: 0f,
    spatialPhase = float("spatialPhase") ?: 0f,
    lockDimensions = leafValue("lockDimensions") == "true",
    randomSeed = leafValue("randomSeed")?.toIntOrNull() ?: 0,
)

private fun XmlNode.toTextAnimator(): TextAnimator {
    val rsNodes = children.filter { it.name == "rangeSelector" }
    val allRanges = if (rsNodes.isNotEmpty()) rsNodes.map { it.toRangeSelector() } else listOf(this.toRangeSelector())
    val wigglyNodes = children.filter { it.name == "wigglySelector" }.map { it.toWigglySelector() }
    return TextAnimator(
        rangeSelector = allRanges.first(),
        anchorPoint = floats("anchorPoint"),
        position = floats("position"),
        scale = floats("scale"),
        skew = float("skew"),
        skewAxis = float("skewAxis"),
        rotation = floats("rotation"),
        opacity = float("opacity"),
        fillColor = color("fillColor"),
        colorAmount = float("colorAmount"),
        strokeColor = color("strokeColor"),
        strokeWidth = float("strokeWidth"),
        trackingAmount = float("trackingAmount"),
        characterOffset = float("characterOffset"),
        blurX = float("blurX"),
        blurY = float("blurY"),
        flickerAmount = float("flickerAmount"),
        flickerSpeed = float("flickerSpeed"),
        characterValue = float("characterValue"),
        characterRange = leafValue("characterRange")?.let { runCatching { CharacterRangeMode.valueOf(it) }.getOrNull() },
        characterAlignment = leafValue("characterAlignment")?.let { runCatching { CharacterAlignment.valueOf(it) }.getOrNull() },
        extraRangeSelectors = allRanges.drop(1),
        wigglySelectors = wigglyNodes,
    )
}

private fun valueNode(name: String, value: String) = XmlNode(name, mapOf("value" to value))

private fun floatList(value: FloatArray): String =
    value.joinToString(",") { String.format(java.util.Locale.US, "%.6f", it) }

private fun RangeSelector.toXmlNode(): XmlNode = XmlNode(
    "rangeSelector",
    buildMap {
        put("basedOn", basedOn.name)
        put("shape", shape.name)
        put("easeHigh", startStr(easeHigh))
        put("easeLow", startStr(easeLow))
        put("randomizeOrder", if (randomizeOrder) "true" else "false")
        put("randomSeed", randomSeed.toString())
        put("mode", mode.name)
    },
    listOf(
        valueNode("start", startStr(start)),
        valueNode("end", startStr(end)),
        valueNode("offset", startStr(offset)),
    ),
)

private fun WigglySelector.toXmlNode(): XmlNode = XmlNode(
    "wigglySelector",
    buildMap {
        put("mode", mode.name)
        put("lockDimensions", if (lockDimensions) "true" else "false")
        put("randomSeed", randomSeed.toString())
    },
    listOf(
        valueNode("maxAmount", startStr(maxAmount)),
        valueNode("minAmount", startStr(minAmount)),
        valueNode("wigglesPerSecond", startStr(wigglesPerSecond)),
        valueNode("correlation", startStr(correlation)),
        valueNode("temporalPhase", startStr(temporalPhase)),
        valueNode("spatialPhase", startStr(spatialPhase)),
    ),
)

private fun TextAnimator.toXmlNode(): XmlNode {
    val selectors = allRangeSelectors.map { it.toXmlNode() } + wigglySelectors.map { it.toXmlNode() }
    val properties = buildList {
        anchorPoint?.let { add(valueNode("anchorPoint", floatList(it))) }
        position?.let { add(valueNode("position", floatList(it))) }
        scale?.let { add(valueNode("scale", floatList(it))) }
        skew?.let { add(valueNode("skew", startStr(it))) }
        skewAxis?.let { add(valueNode("skewAxis", startStr(it))) }
        rotation?.let { add(valueNode("rotation", floatList(it))) }
        opacity?.let { add(valueNode("opacity", startStr(it))) }
        fillColor?.let { add(valueNode("fillColor", formatColor(it or 0xFF000000.toInt()))) }
        colorAmount?.let { add(valueNode("colorAmount", startStr(it))) }
        strokeColor?.let { add(valueNode("strokeColor", formatColor(it or 0xFF000000.toInt()))) }
        strokeWidth?.let { add(valueNode("strokeWidth", startStr(it))) }
        trackingAmount?.let { add(valueNode("trackingAmount", startStr(it))) }
        characterOffset?.let { add(valueNode("characterOffset", startStr(it))) }
        characterValue?.let { add(valueNode("characterValue", startStr(it))) }
        characterRange?.let { add(valueNode("characterRange", it.name)) }
        characterAlignment?.let { add(valueNode("characterAlignment", it.name)) }
        blurX?.let { add(valueNode("blurX", startStr(it))) }
        blurY?.let { add(valueNode("blurY", startStr(it))) }
        flickerAmount?.let { add(valueNode("flickerAmount", startStr(it))) }
        flickerSpeed?.let { add(valueNode("flickerSpeed", startStr(it))) }
    }
    return XmlNode("textAnimator", children = selectors + properties)
}

private fun startStr(v: Float): String = String.format(java.util.Locale.US, "%.6f", v)

data class TextPreset(
    val category: String,
    val name: String,
    val animator: TextAnimator,
    val perCharacter3D: Boolean = false,
    val offsetKeyframes: List<Keyframe>? = null,
    val startKeyframesSeconds: List<Keyframe>? = null,
    val id: String = "builtin." + name.lowercase(java.util.Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-'),
    val isBuiltIn: Boolean = true,
)

val TextPresetCategories: List<String> = listOf(
    "Animate In", "Animate Out", "Blurs", "3D Text", "Expressions",
    "Fill and Stroke", "Lights and Optical", "Multi-Line", "Organic",
)

val TextPresets: List<TextPreset> = listOf(
    TextPreset("3D Text", "3D Random Spike Tumble In", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.RampUp, randomizeOrder = true),
        scale = floatArrayOf(1f, 2.6f, 1f),
        rotation = floatArrayOf(50f, 0f, 0f),
        opacity = 0f,
        trackingAmount = 2.5f,
        blurX = 2.5f,
        blurY = 75f,
    ), perCharacter3D = true, offsetKeyframes = listOf(
        Keyframe(0f, "-100"),
        Keyframe(0.90f, "100", "cubicBezier 0 0 0.58 1"),
    )),
    TextPreset("3D Text", "3D Flip In", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.RampUp),
        rotation = floatArrayOf(90f, 0f, 0f),
        opacity = 0f,
    ), perCharacter3D = true),
    TextPreset("Blurs", "Blur Glitch", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f, randomizeOrder = true),
        blurX = 20f, blurY = 20f, opacity = 0.5f,
    )),
    TextPreset("Multi-Line", "Typewriter", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.Square),
        opacity = 0f,
    ), offsetKeyframes = listOf(
        Keyframe(0f, "-100"),
        Keyframe(0.85f, "100"),
    )),
    TextPreset("Animate In", "Fade Up By Character", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.RampUp),
        position = floatArrayOf(0f, 36f, 0f),
        opacity = 0f,
    ), offsetKeyframes = listOf(
        Keyframe(0f, "-100"),
        Keyframe(0.75f, "100", "cubicBezier 0 0 0.58 1"),
    )),
    TextPreset("Organic", "Pop & Bounce", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.Round),
        scale = floatArrayOf(0f, 0f, 1f),
        opacity = 0f,
    ), offsetKeyframes = listOf(
        Keyframe(0f, "-100"),
        Keyframe(0.80f, "100", "cubicBezier 0.22 1 0.36 1"),
    )),
    TextPreset("Organic", "Wave", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 40f, offset = -40f, shape = TextAnimatorShape.Smooth),
        position = floatArrayOf(0f, -24f, 0f),
    ), offsetKeyframes = listOf(
        Keyframe(0f, "-40"),
        Keyframe(1.0f, "100"),
    )),
    TextPreset("Animate In", "Slide In By Word", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, basedOn = TextAnimatorBasedOn.Words, shape = TextAnimatorShape.RampUp),
        position = floatArrayOf(-80f, 0f, 0f),
        opacity = 0f,
    ), offsetKeyframes = listOf(
        Keyframe(0f, "-100"),
        Keyframe(0.75f, "100", "cubicBezier 0 0 0.58 1"),
    )),
    TextPreset("Animate In", "Tracking Expand", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.RampUp),
        trackingAmount = 18f,
        opacity = 0f,
    ), offsetKeyframes = listOf(
        Keyframe(0f, "-100"),
        Keyframe(0.75f, "100", "cubicBezier 0 0 0.58 1"),
    )),
    TextPreset("Organic", "Random Jitter", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f, randomizeOrder = true),
        position = floatArrayOf(12f, 12f, 0f),
        rotation = floatArrayOf(0f, 0f, 12f),
        wigglySelectors = listOf(WigglySelector(wigglesPerSecond = 8f, maxAmount = 100f, minAmount = -100f)),
    )),
    TextPreset("Animate Out", "Opacity Flicker Out", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f),
        opacity = 0f,
    )),
    TextPreset("Fill and Stroke", "Flicker Color", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f, randomizeOrder = true),
        fillColor = 0xFF0000,
    )),
    TextPreset("Organic", "Bounce", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.Round),
        scale = floatArrayOf(0f, 0f, 1f), opacity = 0f,
    )),
    TextPreset("Animate In", "Per-Character Scale Pop + Fade-In", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.RampUp),
        scale = floatArrayOf(0f, 0f, 1f), opacity = 0f,
    )),
    TextPreset("Expressions", "Expression Pulse", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f),
        scale = floatArrayOf(1.2f, 1.2f, 1f),
    )),
    TextPreset("Lights and Optical", "Light Leak", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f),
        blurX = 10f, blurY = 10f, opacity = 0.8f,
    )),
    TextPreset(
        "Animate In",
        "Pop-In Flicker",
        TextAnimator(
            rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f, shape = TextAnimatorShape.Square, randomizeOrder = false),
            scale = floatArrayOf(0.15f, 0.15f, 1f),
            opacity = 0f,
            flickerAmount = 70f,
            flickerSpeed = 16f,
            blurX = 0f,
            blurY = 0f,
        ),
        startKeyframesSeconds = listOf(
            Keyframe(0f, "0"),
            Keyframe(0.38f, "100", "cubicBezier 0 0 0.58 1"),
        ),
    ),
    TextPreset("Animate In", "Blur Rise In", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f, shape = TextAnimatorShape.RampUp, randomizeOrder = false),
        position = floatArrayOf(0f, 45f, 0f),
        opacity = 0f,
        blurX = 18f,
        blurY = 18f,
    )),
    TextPreset("Animate In", "Blur Rise In (Fast)", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = 0f, shape = TextAnimatorShape.RampUp, randomizeOrder = false),
        position = floatArrayOf(0f, 55f, 0f),
        opacity = 0f,
        blurX = 10f,
        blurY = 26f,
    )),
)

fun Layer.withTextPreset(preset: TextPreset): Layer {
    val base = withEnablePerCharacter3D(preset.perCharacter3D).withTextAnimators(listOf(preset.animator))
    val offsetKeys = preset.offsetKeyframes
    val startSecKeys = preset.startKeyframesSeconds
    if (offsetKeys == null && startSecKeys == null) return base
    val durationSec = ((endTime - startTime).coerceAtLeast(1)) / 1000f
    val startKeys = startSecKeys?.map { it.copy(t = (it.t / durationSec).coerceIn(0f, 1f)) }
    return base.withTextAnimatorNode(0) { node ->
        node.copy(children = node.children.map { child ->
            if (child.name != "rangeSelector") child
            else {
                var leaves = child.children
                if (offsetKeys != null) {
                    leaves = leaves.map { if (it.name == "offset") it.withKeyframes(offsetKeys) else it }
                    if (leaves.none { it.name == "offset" }) leaves = leaves + XmlNode("offset").withKeyframes(offsetKeys)
                }
                if (startKeys != null) {
                    leaves = leaves.map { if (it.name == "start") it.withKeyframes(startKeys) else it }
                    if (leaves.none { it.name == "start" }) leaves = leaves + XmlNode("start").withKeyframes(startKeys)
                }
                child.copy(children = leaves)
            }
        })
    }
}

fun Layer.applyTextPreset(preset: TextPreset): Layer = withTextPreset(preset)

fun TextPreset.applyTo(layer: Layer): Layer = layer.withTextPreset(this)

// Aliases
typealias TextAnimatorPreset = TextPreset
val TextAnimatorPresets: List<TextPreset> = TextPresets
val TextAnimatorPresetCategories: List<String> = TextPresetCategories

object TextPresetBrowser {
    val categories: List<String> = TextPresetCategories
    val presets: List<TextPreset> = TextPresets
    fun presetsIn(category: String): List<TextPreset> = TextPresets.filter { it.category == category }
    fun find(name: String): TextPreset? = TextPresets.firstOrNull { it.name == name }
}

val TextAnimatorPresetBrowser = TextPresetBrowser
