package app.absentmotion.effects

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.InputStream
import java.io.StringReader

/**
 * Union type for all Nova parameter types.
 */
sealed interface NovaParam {
    val id: String
    val label: String
}

/**
 * Represents a texture parameter in a Nova effect (src="buffer", "content", or a buffer name, optional scale).
 */
data class NovaTextureParam(override val id: String, override val label: String, val src: String, val scale: Float = 1.0f) : NovaParam

/**
 * Represents a slider parameter in a Nova effect.
 */
data class NovaSliderParam(
    override val id: String,
    override val label: String,
    val defaultValue: Float,
    val min: Float,
    val max: Float,
    val step: Float = 0.01f,
    val snap: List<Float> = emptyList(),  // snap values
) : NovaParam

/**
 * Represents a switch (boolean) parameter in a Nova effect.
 */
data class NovaSwitchParam(override val id: String, override val label: String, val defaultValue: Boolean) : NovaParam

/**
 * Represents a selector (choice) parameter in a Nova effect.
 */
data class NovaSelectorParam(override val id: String, override val label: String, val defaultValue: String, val options: List<String>) : NovaParam

/**
 * Represents a color parameter in a Nova effect (hex color like "#FF0000" or "#FFFF0000").
 */
data class NovaColorParam(override val id: String, override val label: String, val defaultValue: String) : NovaParam

/**
 * Represents a single render pass in a Nova effect.
 */
data class NovaPass(
    val target: String,  // empty string means final output
)

/**
 * Parsed Nova effect metadata and content.
 */
data class NovaEffect(
    val id: String,
    val name: String,
    val nameEn: String?,
    val description: String?,
    val descriptionEn: String?,
    val category: String?,
    val tags: String?,
    val blend: String?,
    val params: List<NovaParam>,
    val passes: List<NovaPass>,
    val shader: String,  // raw GLSL from <shader><![CDATA[...]]></shader>
)

/**
 * Parses Nova-style <effect> XML files using XmlPullParser.
 */
object NovaEffectParser {

    /**
     * Parses a Nova effect from an InputStream.
     */
    @Throws(XmlPullParserException::class, IOException::class)
    fun parse(input: InputStream): NovaEffect {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, "UTF-8")
        return parseEffect(parser)
    }

    /**
     * Parses a Nova effect from a String.
     */
    @Throws(XmlPullParserException::class, IOException::class)
    fun parseString(xml: String): NovaEffect {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))
        return parseEffect(parser)
    }

    private fun parseEffect(parser: XmlPullParser): NovaEffect {
        var eventType = parser.eventType
        while (eventType != XmlPullParser.START_TAG && eventType != XmlPullParser.END_DOCUMENT) {
            eventType = parser.next()
        }
        require(eventType == XmlPullParser.START_TAG) { "Expected start tag" }
        require(parser.name == "effect") { "Root element must be <effect>, found <${parser.name}>" }

        // Parse effect attributes
        val id = parser.getAttributeValue(null, "id") ?: ""
        val name = parser.getAttributeValue(null, "name") ?: ""
        val nameEn = parser.getAttributeValue(null, "name-en")
        val description = parser.getAttributeValue(null, "desc")
        val descriptionEn = parser.getAttributeValue(null, "desc-en")
        val category = parser.getAttributeValue(null, "category")
        val tags = parser.getAttributeValue(null, "tags")
        val blend = parser.getAttributeValue(null, "blend")

        var params: List<NovaParam> = emptyList()
        var passes: List<NovaPass> = emptyList()
        var shader = ""

        eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "params" -> params = parseParams(parser)
                        "passes" -> passes = parsePasses(parser)
                        "shader" -> shader = parseShader(parser)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "effect") {
                        return NovaEffect(
                            id = id,
                            name = name,
                            nameEn = nameEn,
                            description = description,
                            descriptionEn = descriptionEn,
                            category = category,
                            tags = tags,
                            blend = blend,
                            params = params,
                            passes = passes,
                            shader = shader,
                        )
                    }
                }
            }
            eventType = parser.next()
        }
        throw XmlPullParserException("Unexpected end of document")
    }

    private fun parseParams(parser: XmlPullParser): List<NovaParam> {
        val params = mutableListOf<NovaParam>()
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "texture" -> params.add(parseTexture(parser))
                        "slider" -> params.add(parseSlider(parser))
                        "switch" -> params.add(parseSwitch(parser))
                        "selector" -> params.add(parseSelector(parser))
                        "color" -> params.add(parseColor(parser))
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "params") return params
                }
            }
            eventType = parser.next()
        }
        throw XmlPullParserException("Unexpected end of document in <params>")
    }

    private fun skipToEndTag(parser: XmlPullParser, tagName: String) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("Unexpected end of document in <$tagName>")
            }
        }
    }

    private fun parseTexture(parser: XmlPullParser): NovaTextureParam {
        val id = requireAttribute(parser, "id")
        val src = parser.getAttributeValue(null, "src")
            ?: parser.getAttributeValue(null, "srcType")
            ?: "content"
        val scale = parser.getAttributeValue(null, "scale")?.toFloatOrNull() ?: 1.0f
        skipToEndTag(parser, "texture")
        return NovaTextureParam(id, id, src, scale)
    }

    private fun parseSlider(parser: XmlPullParser): NovaSliderParam {
        val id = requireAttribute(parser, "id")
        val label = parser.getAttributeValue(null, "label") ?: id
        val defaultValue = parser.getAttributeValue(null, "default")?.toFloatOrNull() ?: 0.0f
        val min = parser.getAttributeValue(null, "min")?.toFloatOrNull() ?: 0.0f
        val max = parser.getAttributeValue(null, "max")?.toFloatOrNull() ?: 1.0f
        val step = parser.getAttributeValue(null, "step")?.toFloatOrNull() ?: 0.01f
        val snapStr = parser.getAttributeValue(null, "snap") ?: ""
        val snap = if (snapStr.isNotBlank()) {
            snapStr.split(",").mapNotNull { it.trim().toFloatOrNull() }
        } else emptyList()
        skipToEndTag(parser, "slider")
        return NovaSliderParam(id, label, defaultValue, min, max, step, snap)
    }

    private fun parseSwitch(parser: XmlPullParser): NovaSwitchParam {
        val id = requireAttribute(parser, "id")
        val label = parser.getAttributeValue(null, "label") ?: id
        val rawDefault = parser.getAttributeValue(null, "default")?.trim()?.lowercase()
        val defaultValue = rawDefault == "true" || rawDefault == "1"
        skipToEndTag(parser, "switch")
        return NovaSwitchParam(id, label, defaultValue)
    }

    private fun parseSelector(parser: XmlPullParser): NovaSelectorParam {
        val id = requireAttribute(parser, "id")
        val label = parser.getAttributeValue(null, "label") ?: id
        val defaultValue = parser.getAttributeValue(null, "default") ?: ""
        val optionsStr = parser.getAttributeValue(null, "options") ?: ""
        val sep = if ('|' in optionsStr) '|' else ','
        val options = if (optionsStr.isNotBlank()) {
            optionsStr.split(sep).map { it.trim() }.filter { it.isNotEmpty() }
        } else emptyList()
        skipToEndTag(parser, "selector")
        return NovaSelectorParam(id, label, defaultValue, options)
    }

    private fun parseColor(parser: XmlPullParser): NovaColorParam {
        val id = requireAttribute(parser, "id")
        val label = parser.getAttributeValue(null, "label") ?: id
        val defaultValue = parser.getAttributeValue(null, "default") ?: "#ffffffff"
        skipToEndTag(parser, "color")
        return NovaColorParam(id, label, defaultValue)
    }

    private fun parsePasses(parser: XmlPullParser): List<NovaPass> {
        val passes = mutableListOf<NovaPass>()
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "pass") {
                        val target = parser.getAttributeValue(null, "target") ?: ""
                        passes.add(NovaPass(target))
                        skipToEndTag(parser, "pass")
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "passes") return passes
                }
            }
            eventType = parser.next()
        }
        throw XmlPullParserException("Unexpected end of document in <passes>")
    }

    private fun parseShader(parser: XmlPullParser): String {
        // The shader content is inside CDATA, so we need to get the text content
        var eventType = parser.next()
        val shaderContent = StringBuilder()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    shaderContent.append(parser.text)
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "shader") return shaderContent.toString()
                }
            }
            eventType = parser.next()
        }
        throw XmlPullParserException("Unexpected end of document in <shader>")
    }

    private fun requireAttribute(parser: XmlPullParser, name: String): String {
        return parser.getAttributeValue(null, name)
            ?: throw XmlPullParserException("Missing required attribute '$name' on <${parser.name}>")
    }
}