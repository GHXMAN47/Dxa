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
    val strokeColor: Int? = null,
    val strokeWidth: Float? = null,
    val trackingAmount: Float? = null,
    val characterOffset: Float? = null,
    val blurX: Float? = null,
    val blurY: Float? = null,
) {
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
            strokeColor == other.strokeColor &&
            strokeWidth == other.strokeWidth &&
            trackingAmount == other.trackingAmount &&
            characterOffset == other.characterOffset &&
            blurX == other.blurX &&
            blurY == other.blurY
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
        result = 31 * result + (strokeColor?.hashCode() ?: 0)
        result = 31 * result + (strokeWidth?.hashCode() ?: 0)
        result = 31 * result + (trackingAmount?.hashCode() ?: 0)
        result = 31 * result + (characterOffset?.hashCode() ?: 0)
        result = 31 * result + (blurX?.hashCode() ?: 0)
        result = 31 * result + (blurY?.hashCode() ?: 0)
        return result
    }
}

val Layer.enablePerCharacter3D: Boolean get() = node["enablePerCharacter3D"] == "true"

fun Layer.withEnablePerCharacter3D(on: Boolean): Layer =
    copy(node = node.with("enablePerCharacter3D", if (on) "true" else null))

val Layer.textAnimators: List<TextAnimator> get() =
    node.children.filter { it.name == "textAnimator" }.map { it.toTextAnimator() }

fun Layer.withTextAnimators(list: List<TextAnimator>): Layer =
    copy(node = node.copy(children = node.children.filterNot { it.name == "textAnimator" } + list.map { it.toXmlNode() }))

fun Layer.addTextAnimator(animator: TextAnimator): Layer =
    withTextAnimators(textAnimators + animator)

private fun XmlNode.toTextAnimator(): TextAnimator {
    val rs = children.firstOrNull { it.name == "rangeSelector" }
    val rangeSelector = RangeSelector(
        start = rs?.get("start")?.finiteFloat() ?: 0f,
        end = rs?.get("end")?.finiteFloat() ?: 100f,
        offset = rs?.get("offset")?.finiteFloat() ?: 0f,
        basedOn = rs?.get("basedOn")?.let { TextAnimatorBasedOn.valueOf(it) } ?: TextAnimatorBasedOn.Characters,
        shape = rs?.get("shape")?.let { TextAnimatorShape.valueOf(it) } ?: TextAnimatorShape.Square,
        easeHigh = rs?.get("easeHigh")?.finiteFloat() ?: 0f,
        easeLow = rs?.get("easeLow")?.finiteFloat() ?: 0f,
        randomizeOrder = rs?.get("randomizeOrder") == "true",
        randomSeed = rs?.get("randomSeed")?.toIntOrNull() ?: 0,
    )
    return TextAnimator(
        rangeSelector = rangeSelector,
        anchorPoint = rs?.get("anchorPoint")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.toFloatArray(),
        position = rs?.get("position")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.toFloatArray(),
        scale = rs?.get("scale")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.toFloatArray(),
        skew = rs?.get("skew")?.finiteFloat(),
        skewAxis = rs?.get("skewAxis")?.finiteFloat(),
        rotation = rs?.get("rotation")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.toFloatArray(),
        opacity = rs?.get("opacity")?.finiteFloat(),
        fillColor = rs?.get("fillColor")?.let { runCatching { it.removePrefix("#").toLong(16).toInt() }.getOrNull() },
        strokeColor = rs?.get("strokeColor")?.let { runCatching { it.removePrefix("#").toLong(16).toInt() }.getOrNull() },
        strokeWidth = rs?.get("strokeWidth")?.finiteFloat(),
        trackingAmount = rs?.get("trackingAmount")?.finiteFloat(),
        characterOffset = rs?.get("characterOffset")?.finiteFloat(),
        blurX = rs?.get("blurX")?.finiteFloat(),
        blurY = rs?.get("blurY")?.finiteFloat(),
    )
}

private fun TextAnimator.toXmlNode(): XmlNode =
    XmlNode("textAnimator", children = listOf(
        XmlNode("rangeSelector", buildMap {
            put("start", startStr(rangeSelector.start))
            put("end", startStr(rangeSelector.end))
            put("offset", startStr(rangeSelector.offset))
            put("basedOn", rangeSelector.basedOn.name)
            put("shape", rangeSelector.shape.name)
            put("easeHigh", startStr(rangeSelector.easeHigh))
            put("easeLow", startStr(rangeSelector.easeLow))
            put("randomizeOrder", if (rangeSelector.randomizeOrder) "true" else "false")
            put("randomSeed", rangeSelector.randomSeed.toString())
            anchorPoint?.let { put("anchorPoint", it.joinToString(",")) }
            position?.let { put("position", it.joinToString(",")) }
            scale?.let { put("scale", it.joinToString(",")) }
            skew?.let { put("skew", startStr(it)) }
            skewAxis?.let { put("skewAxis", startStr(it)) }
            rotation?.let { put("rotation", it.joinToString(",")) }
            opacity?.let { put("opacity", startStr(it)) }
            fillColor?.let { put("fillColor", "#%06X".format(it and 0xFFFFFF)) }
            strokeColor?.let { put("strokeColor", "#%06X".format(it and 0xFFFFFF)) }
            strokeWidth?.let { put("strokeWidth", startStr(it)) }
            trackingAmount?.let { put("trackingAmount", startStr(it)) }
            characterOffset?.let { put("characterOffset", startStr(it)) }
            blurX?.let { put("blurX", startStr(it)) }
            blurY?.let { put("blurY", startStr(it)) }
        }),
    ))

private fun startStr(v: Float): String = v.toString()

data class TextPreset(
    val category: String,
    val name: String,
    val animator: TextAnimator,
    val perCharacter3D: Boolean = false,
)

val TextPresetCategories: List<String> = listOf(
    "Animate In", "Animate Out", "Blurs", "3D Text", "Expressions",
    "Fill and Stroke", "Lights and Optical", "Multi-Line", "Organic",
)

val TextPresets: List<TextPreset> = listOf(
    TextPreset("3D Text", "3D Random Spike Tumble In", TextAnimator(
        rangeSelector = RangeSelector(start = 0f, end = 100f, offset = -100f, shape = TextAnimatorShape.RampUp, randomizeOrder = true),
        scale = floatArrayOf(1f, 8f, 1f),
        rotation = floatArrayOf(360f, 0f, 0f),
        opacity = 0f,
        fillColor = 0xFFCC00,
        trackingAmount = 5f,
        blurX = 5f,
        blurY = 200f,
    ), perCharacter3D = true),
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
)

fun Layer.withTextPreset(preset: TextPreset): Layer =
    withEnablePerCharacter3D(preset.perCharacter3D).withTextAnimators(listOf(preset.animator))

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
