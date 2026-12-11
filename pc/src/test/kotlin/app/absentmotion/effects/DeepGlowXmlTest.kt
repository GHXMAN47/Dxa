package app.absentmotion.effects

import app.absentmotion.gl.DynamicShader
import app.absentmotion.gl.MultiPassRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Test for Deep Glow (AE) effect XML parsing and shader compilation.
 * Uses the actual NovaEffectParser and DynamicShader from shared code.
 */
class DeepGlowXmlTest {

    private val deepGlowXml = File("../.tmp/antigravity/opencode/nova_extracted/assets/effects/deep-glow-ae.xml").readText()

    @Test
    fun parseDeepGlowEffect() {
        val effect = NovaEffectParser.parseString(deepGlowXml)

        assertEquals("nova.effect.pedg", effect.id)
        assertEquals("Deep Glow (AE)", effect.name)
        assertEquals("stylize", effect.category)

        // Check params: 15 textures + 16 controls = 31 total
        assertEquals(31, effect.params.size)

        val textures = effect.params.filterIsInstance<NovaTextureParam>()
        val sliders = effect.params.filterIsInstance<NovaSliderParam>()
        val switches = effect.params.filterIsInstance<NovaSwitchParam>()
        val selectors = effect.params.filterIsInstance<NovaSelectorParam>()
        val colors = effect.params.filterIsInstance<NovaColorParam>()

        assertEquals(15, textures.size)
        assertEquals(9, sliders.size)
        assertEquals(5, switches.size)
        assertEquals(1, selectors.size)
        assertEquals(1, colors.size)

        // Verify specific texture params
        val textureIds = textures.map { it.id }.toSet()
        val expectedTextures = setOf(
            "inputImg", "p1", "p2", "p3", "p4", "p5",
            "h1", "h2", "h3", "h4", "h5",
            "tf", "ja", "jb", "lz"
        )
        assertEquals(expectedTextures, textureIds)

        // Verify specific control params
        val controlIds = effect.params.filter { it !is NovaTextureParam }.map { it.id }.toSet()
        val expectedControls = setOf(
            "radius", "exposure", "threshold", "thresholdSmooth", "sourceOpacity",
            "unmult", "glowBlendMode", "dither", "aspectRatio", "chromaticAberration",
            "caAmount", "tint", "tintColor", "tintAmount", "autoGamma", "gammaValue"
        )
        assertEquals(expectedControls, controlIds)

        // Check passes: 29
        assertEquals(29, effect.passes.size)
        val passTargets = effect.passes.map { it.target }
        assertEquals("lz", passTargets[0])
        assertEquals("p1", passTargets[1])
        assertEquals("", passTargets[28]) // Final pass has empty target

        // Check shader
        assertTrue("Shader should not be empty", effect.shader.isNotBlank())
        assertTrue("Shader should contain main()", effect.shader.contains("void main()"))
        assertTrue("Shader should use acPass", effect.shader.contains("acPass"))
        assertTrue("Shader should use acScreenNorm", effect.shader.contains("acScreenNorm"))
        assertTrue("Shader should use acResolution", effect.shader.contains("acResolution"))
        assertTrue("Shader should use acEscalaDePixel", effect.shader.contains("acEscalaDePixel"))
        assertTrue("Shader should write fragColor", effect.shader.contains("fragColor"))
    }

    @Test
    fun buildPassConfigs() {
        val effect = NovaEffectParser.parseString(deepGlowXml)

        // Build texture scale map
        val textureScales = effect.params
            .filterIsInstance<NovaTextureParam>()
            .associate { it.id to it.scale }

        // Build PassConfigs for MultiPassRenderer
        val passConfigs = mutableListOf<MultiPassRenderer.PassConfig>()

        for ((passIdx, pass) in effect.passes.withIndex()) {
            val target = pass.target
            val scale = if (target.isNotBlank()) textureScales[target] ?: 1.0f else 1.0f
            val outputBuffer = if (target.isNotBlank()) target else "output"

            // Determine input buffers based on pass index (simplified)
            val inputBuffers = when (passIdx) {
                0 -> listOf("inputImg") // lz
                1 -> listOf("lz")       // p1
                2 -> listOf("p1")       // p2
                3 -> listOf("p2")       // p3
                4 -> listOf("p3")       // p4
                5 -> listOf("p4")       // p5
                6 -> listOf("p1")       // h1
                7 -> listOf("p2")       // h2
                8 -> listOf("p3")       // h3
                9 -> listOf("p4")       // h4
                10 -> listOf("p5")      // h5
                11 -> listOf("h1")      // p1 vertical
                12 -> listOf("h2")      // p2 vertical
                13 -> listOf("h3")      // p3 vertical
                14 -> listOf("h4")      // p4 vertical
                15 -> listOf("h5")      // p5 vertical
                16 -> listOf("p5")      // h4 join
                17 -> listOf("h4")      // h3 join
                18 -> listOf("h3")      // h2 join
                19 -> listOf("h2")      // h1 join
                20 -> listOf("lz")      // tf (fine levels)
                21 -> listOf("tf")      // ja
                22 -> listOf("ja")      // tf
                23 -> listOf("tf")      // jb
                24 -> listOf("jb")      // tf
                25 -> listOf("tf")      // ja
                26 -> listOf("ja")      // tf
                27 -> listOf("jb")      // jb
                28 -> listOf("inputImg", "lz", "jb", "h1") // final composite
                else -> emptyList()
            }

            passConfigs.add(MultiPassRenderer.PassConfig(
                name = "pass_$passIdx",
                vertexShader = "", // Will use DynamicShader passthrough
                fragmentShader = effect.shader,
                inputBuffers = inputBuffers,
                outputBuffer = outputBuffer,
                scale = scale
            ))
        }

        assertEquals(29, passConfigs.size)

        // Verify scales
        assertEquals(1.0f, passConfigs[0].scale, 0.001f) // lz
        assertEquals(0.5f, passConfigs[1].scale, 0.001f) // p1
        assertEquals(0.03125f, passConfigs[5].scale, 0.001f) // p5
        assertEquals(1.0f, passConfigs[20].scale, 0.001f) // tf
        assertEquals(1.0f, passConfigs[28].scale, 0.001f) // final

        // Verify input/output buffers don't conflict in same pass
        for (pc in passConfigs) {
            assertTrue("Pass ${pc.name} should not read its own output",
                pc.outputBuffer !in pc.inputBuffers)
        }
    }

    @Test
    fun buildDynamicShaderParams() {
        val effect = NovaEffectParser.parseString(deepGlowXml)

        val dynParams = mutableListOf<DynamicShader.Param>()

        for (param in effect.params) {
            when (param) {
                is NovaSliderParam -> dynParams.add(DynamicShader.Param(
                    name = param.id,
                    type = DynamicShader.ParamType.FLOAT,
                    defaultValue = param.defaultValue
                ))
                is NovaSwitchParam -> dynParams.add(DynamicShader.Param(
                    name = param.id,
                    type = DynamicShader.ParamType.BOOL,
                    defaultValue = param.defaultValue
                ))
                is NovaSelectorParam -> dynParams.add(DynamicShader.Param(
                    name = param.id,
                    type = DynamicShader.ParamType.INT,
                    defaultValue = param.defaultValue.toInt()
                ))
                is NovaColorParam -> dynParams.add(DynamicShader.Param(
                    name = param.id,
                    type = DynamicShader.ParamType.VEC4,
                    defaultValue = param.defaultValue // Will need hex parsing
                ))
                // Textures are handled as sampler2D uniforms by MultiPassRenderer
            }
        }

        assertEquals(16, dynParams.size)

        val paramNames = dynParams.map { it.name }.toSet()
        val expectedParams = setOf(
            "radius", "exposure", "threshold", "thresholdSmooth", "sourceOpacity",
            "unmult", "glowBlendMode", "dither", "aspectRatio", "chromaticAberration",
            "caAmount", "tint", "tintColor", "tintAmount", "autoGamma", "gammaValue"
        )
        assertEquals(expectedParams, paramNames)

        // Verify types
        val radiusParam = dynParams.find { it.name == "radius" }!!
        assertEquals(DynamicShader.ParamType.FLOAT, radiusParam.type)
        assertEquals(250.0f, radiusParam.defaultValue)

        val unmultParam = dynParams.find { it.name == "unmult" }!!
        assertEquals(DynamicShader.ParamType.BOOL, unmultParam.type)
        assertEquals(true, unmultParam.defaultValue)

        val blendParam = dynParams.find { it.name == "glowBlendMode" }!!
        assertEquals(DynamicShader.ParamType.INT, blendParam.type)
        assertEquals(0, blendParam.defaultValue)

        val colorParam = dynParams.find { it.name == "tintColor" }!!
        assertEquals(DynamicShader.ParamType.VEC4, colorParam.type)
        assertEquals("#FF8A3D", colorParam.defaultValue)
    }
}