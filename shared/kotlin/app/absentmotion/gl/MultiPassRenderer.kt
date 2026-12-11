package app.absentmotion.gl

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * A reusable OpenGL ES 3.0 multi-pass renderer that manages FBOs and texture pools.
 *
 * Textures are keyed by buffer name and scale factor (e.g., 0.5, 0.25, 0.125).
 * Textures are only resized when input dimensions change.
 *
 * For each pass:
 * 1. Bind the target FBO
 * 2. Set glViewport to the FBO's scaled width/height
 * 3. Bind all OTHER buffer textures to GL_TEXTURE0..N (never the current target)
 * 4. Draw a full-screen quad with GL_TRIANGLE_STRIP
 */
class MultiPassRenderer {

    data class PassConfig(
        val name: String,
        val vertexShader: String,
        val fragmentShader: String,
        val inputBuffers: List<String>,
        val outputBuffer: String,
        val scale: Float = 1.0f
    )

    private data class TextureKey(val bufferName: String, val scale: Float)

    private data class TextureInfo(
        val textureId: Int,
        val width: Int,
        val height: Int
    )

    private data class FboInfo(
        val fboId: Int,
        val textureId: Int,
        val width: Int,
        val height: Int
    )

    private val texturePool = ConcurrentHashMap<TextureKey, TextureInfo>()
    private val fboPool = ConcurrentHashMap<String, FboInfo>()
    private val programCache = ConcurrentHashMap<String, Int>()

    private var inputWidth = 0
    private var inputHeight = 0

    private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(
                0f, 0f,  // bottom-left
                1f, 0f,  // bottom-right
                0f, 1f,  // top-left
                1f, 1f   // top-right
            ))
            position(0)
        }

    /**
     * Initialize the renderer with input dimensions.
     * Textures and FBOs are created/resized only when dimensions change.
     */
    fun setInputDimensions(width: Int, height: Int) {
        if (width == inputWidth && height == inputHeight) return

        inputWidth = width
        inputHeight = height

        Log.d(TAG, "Input dimensions changed to ${width}x${height}, resizing texture pool")
        resizeAllTextures(width, height)
    }

    /**
     * Set up all passes with their programs, FBOs, and textures.
     * Call this after setInputDimensions.
     */
    fun setupPasses(passes: List<PassConfig>) {
        for (pass in passes) {
            // Create or get program
            val programKey = "${pass.vertexShader.hashCode()}_${pass.fragmentShader.hashCode()}"
            if (!programCache.containsKey(programKey)) {
                programCache[programKey] = createProgram(pass.vertexShader, pass.fragmentShader)
            }

            // Create FBO for output buffer at this scale
            val scaledWidth = (inputWidth * pass.scale).toInt().coerceAtLeast(1)
            val scaledHeight = (inputHeight * pass.scale).toInt().coerceAtLeast(1)
            getOrCreateFbo(pass.outputBuffer, scaledWidth, scaledHeight)
        }
    }

    /**
     * Execute all passes in order.
     * Each pass binds its output FBO, sets viewport, binds input textures, and draws.
     */
    fun executePasses(passes: List<PassConfig>) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        for (pass in passes) {
            executePass(pass, passes)
        }

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun executePass(pass: PassConfig, allPasses: List<PassConfig>) {
        val scaledWidth = (inputWidth * pass.scale).toInt().coerceAtLeast(1)
        val scaledHeight = (inputHeight * pass.scale).toInt().coerceAtLeast(1)

        // Get or create FBO for this output buffer
        val fboInfo = getOrCreateFbo(pass.outputBuffer, scaledWidth, scaledHeight)

        // Bind FBO
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboInfo.fboId)
        checkGlError("glBindFramebuffer for ${pass.name}")

        // Set viewport to FBO dimensions
        GLES30.glViewport(0, 0, scaledWidth, scaledHeight)
        checkGlError("glViewport for ${pass.name}")

        // Clear the FBO
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        // Get program
        val programKey = "${pass.vertexShader.hashCode()}_${pass.fragmentShader.hashCode()}"
        val program = programCache[programKey]
            ?: throw IllegalStateException("Program not found for pass ${pass.name}")

        GLES30.glUseProgram(program)
        checkGlError("glUseProgram for ${pass.name}")

        // Bind input textures to GL_TEXTURE0..N
        // IMPORTANT: Never bind the current target FBO's texture as input
        val textureSlots = mutableMapOf<String, Int>()
        var textureUnit = 0
        for (inputBuffer in pass.inputBuffers) {
            // Never bind the current target FBO as an input texture in the same pass
            if (inputBuffer == pass.outputBuffer) {
                Log.w(TAG, "Skipping input buffer $inputBuffer in pass ${pass.name} because it is the pass target output buffer")
                continue
            }
            // Find the texture for this input buffer
            val textureInfo = getTextureForBuffer(inputBuffer)
            if (textureInfo != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + textureUnit)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureInfo.textureId)
                checkGlError("glBindTexture ${inputBuffer} for ${pass.name}")

                // Set uniform sampler
                val uniformName = "uTexture${textureUnit}"
                val location = GLES30.glGetUniformLocation(program, uniformName)
                if (location >= 0) {
                    GLES30.glUniform1i(location, textureUnit)
                }

                textureSlots[inputBuffer] = textureUnit
                textureUnit++
            }
        }

        // Set up vertex attributes
        val positionLocation = GLES30.glGetAttribLocation(program, "aPosition")
        if (positionLocation >= 0) {
            GLES30.glEnableVertexAttribArray(positionLocation)
            GLES30.glVertexAttribPointer(
                positionLocation,
                2,
                GLES30.GL_FLOAT,
                false,
                0,
                quadBuffer
            )
            checkGlError("glVertexAttribPointer for ${pass.name}")
        }

        // Set resolution uniform if it exists
        val resolutionLocation = GLES30.glGetUniformLocation(program, "uResolution")
        if (resolutionLocation >= 0) {
            GLES30.glUniform2f(resolutionLocation, scaledWidth.toFloat(), scaledHeight.toFloat())
        }

        // Set input dimensions uniform if it exists
        val inputResLocation = GLES30.glGetUniformLocation(program, "uInputResolution")
        if (inputResLocation >= 0) {
            GLES30.glUniform2f(inputResLocation, inputWidth.toFloat(), inputHeight.toFloat())
        }

        // Draw full-screen quad
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        checkGlError("glDrawArrays for ${pass.name}")

        // Unbind textures
        for (index in textureSlots.values) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + index)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }

        // Unbind program
        GLES30.glUseProgram(0)

        // Unbind FBO (bind default)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /**
     * Get the texture ID for a specific buffer at a given scale.
     */
    fun getTextureId(bufferName: String, scale: Float = 1.0f): Int? {
        return texturePool[TextureKey(bufferName, scale)]?.textureId
    }

    /**
     * Get the texture ID for the final output of a pass.
     */
    fun getOutputTextureId(passName: String): Int? {
        val fboInfo = fboPool[passName] ?: return null
        return fboInfo.textureId
    }

    /**
     * Read pixels from a specific buffer.
     */
    fun readPixels(bufferName: String, scale: Float = 1.0f): ByteBuffer? {
        val fboInfo = fboPool[bufferName] ?: return null

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboInfo.fboId)
        GLES30.glViewport(0, 0, fboInfo.width, fboInfo.height)

        val buffer = ByteBuffer.allocateDirect(fboInfo.width * fboInfo.height * 4)
            .order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(
            0, 0,
            fboInfo.width, fboInfo.height,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            buffer
        )
        checkGlError("glReadPixels for ${bufferName}")

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        buffer.position(0)
        return buffer
    }

    /**
     * Clean up all OpenGL resources.
     */
    fun release() {
        // Delete textures
        for (info in texturePool.values) {
            GLES30.glDeleteTextures(1, intArrayOf(info.textureId), 0)
        }
        texturePool.clear()

        // Delete FBOs
        for (info in fboPool.values) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(info.fboId), 0)
        }
        fboPool.clear()

        // Delete programs
        for (program in programCache.values) {
            GLES30.glDeleteProgram(program)
        }
        programCache.clear()

        inputWidth = 0
        inputHeight = 0
    }

    private fun getOrCreateFbo(bufferName: String, width: Int, height: Int): FboInfo {
        return fboPool.getOrPut(bufferName) {
            val textureId = IntArray(1)
            GLES30.glGenTextures(1, textureId, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                width,
                height,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

            val fboId = IntArray(1)
            GLES30.glGenFramebuffers(1, fboId, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                textureId[0],
                0
            )

            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "Framebuffer incomplete for $bufferName: status=$status"
            }

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

            // Also store in texture pool
            texturePool[TextureKey(bufferName, width.toFloat() / inputWidth)] = TextureInfo(
                textureId[0],
                width,
                height
            )

            FboInfo(fboId[0], textureId[0], width, height)
        }.also {
            // Resize if dimensions changed
            if (it.width != width || it.height != height) {
                resizeFbo(it, bufferName, width, height)
            }
        }
    }

    private fun resizeFbo(fboInfo: FboInfo, bufferName: String, newWidth: Int, newHeight: Int) {
        // Delete old texture
        GLES30.glDeleteTextures(1, intArrayOf(fboInfo.textureId), 0)

        // Create new texture
        val textureId = IntArray(1)
        GLES30.glGenTextures(1, textureId, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            newWidth,
            newHeight,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        // Attach to FBO
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboInfo.fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            textureId[0],
            0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            "Framebuffer incomplete after resize for $bufferName: status=$status"
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        // Update the FBO info in place using reflection-like approach
        // Since data class is immutable, we need to replace it in the map
        fboPool[bufferName] = FboInfo(fboInfo.fboId, textureId[0], newWidth, newHeight)

        // Update texture pool
        val scale = newWidth.toFloat() / inputWidth
        texturePool[TextureKey(bufferName, scale)] = TextureInfo(textureId[0], newWidth, newHeight)
    }

    private fun resizeAllTextures(width: Int, height: Int) {
        val keysToRemove = texturePool.keys.filter {
            val scaledWidth = (width * it.scale).toInt().coerceAtLeast(1)
            val scaledHeight = (height * it.scale).toInt().coerceAtLeast(1)
            texturePool[it]?.width != scaledWidth || texturePool[it]?.height != scaledHeight
        }

        for (key in keysToRemove) {
            texturePool[key]?.let { info ->
                GLES30.glDeleteTextures(1, intArrayOf(info.textureId), 0)
            }
            texturePool.remove(key)
        }

        // Recreate FBOs with new dimensions
        val fboKeys = fboPool.keys.toList()
        for (bufferName in fboKeys) {
            val oldFbo = fboPool[bufferName] ?: continue
            val scale = oldFbo.width.toFloat() / inputWidth
            val newWidth = (width * scale).toInt().coerceAtLeast(1)
            val newHeight = (height * scale).toInt().coerceAtLeast(1)
            resizeFbo(oldFbo, bufferName, newWidth, newHeight)
        }
    }

    private fun getTextureForBuffer(bufferName: String): TextureInfo? {
        // Try to find texture at any scale, preferring scale 1.0
        return texturePool.entries
            .filter { it.key.bufferName == bufferName }
            .maxByOrNull { it.key.scale }
            ?.value
    }

    private fun createProgram(vertexShader: String, fragmentShader: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexShader)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentShader)

        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("Failed to link program: $log")
        }

        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)

        val compileStatus = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Failed to compile shader: $log")
        }

        return shader
    }

    private fun checkGlError(operation: String) {
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            throw IllegalStateException("GL error $error during $operation")
        }
    }

    companion object {
        private const val TAG = "MultiPassRenderer"
    }
}

/**
 * Dynamic shader wrapper for GLES30.
 * Prepends standard headers, handles parameter uniforms, caches compiled programs.
 */
class DynamicShader {

    data class Param(
        val name: String,
        val type: ParamType,
        val defaultValue: Any? = null
    )

    enum class ParamType {
        SAMPLER2D,
        FLOAT,
        BOOL,
        INT,
        VEC4
    }

    private val programCache = ConcurrentHashMap<String, Int>()

    private val passthroughVertexShader = """
        #version 300 es
        in vec2 aPosition;
        out vec2 acScreenNorm;
        void main() {
            acScreenNorm = aPosition;
            gl_Position = vec4(aPosition * 2.0 - 1.0, 0.0, 1.0);
        }
    """.trimIndent()

    private val fragmentHeader = """
        #version 300 es
        precision highp float;
        in vec2 acScreenNorm;
        out vec4 fragColor;
        uniform int acPass;
        uniform vec2 acResolution;
        uniform float acEscalaDePixel;
    """.trimIndent()

    /**
     * Compile or retrieve a cached program for the given fragment shader body and parameters.
     * @param fragmentBody The fragment shader body (main function and any helper functions)
     * @param params List of shader parameters that become uniforms
     * @return OpenGL program ID
     */
    fun getOrCreateProgram(fragmentBody: String, params: List<Param> = emptyList()): Int {
        val cacheKey = buildCacheKey(fragmentBody, params)
        return programCache.getOrPut(cacheKey) {
            compileProgram(fragmentBody, params)
        }
    }

    private fun buildCacheKey(fragmentBody: String, params: List<Param>): String {
        val paramsKey = params.joinToString("|") { "${it.name}:${it.type.name}" }
        return "${fragmentBody.hashCode()}_${paramsKey.hashCode()}"
    }

    private fun compileProgram(fragmentBody: String, params: List<Param>): Int {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, passthroughVertexShader, "passthrough vertex")
        val fragmentSource = buildFragmentShader(fragmentBody, params)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource, "dynamic fragment")

        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            throw IllegalStateException("Failed to link dynamic shader program: $log")
        }

        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)

        return program
    }

    private fun buildFragmentShader(body: String, params: List<Param>): String {
        val uniforms = StringBuilder()
        for (param in params) {
            val glslType = when (param.type) {
                ParamType.SAMPLER2D -> "sampler2D"
                ParamType.FLOAT -> "float"
                ParamType.BOOL -> "bool"
                ParamType.INT -> "int"
                ParamType.VEC4 -> "vec4"
            }
            uniforms.append("uniform $glslType ${param.name};\n")
        }

        return """
            $fragmentHeader
            ${uniforms.toString()}
            $body
        """.trimIndent()
    }

    private fun compileShader(type: Int, source: String, label: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)

        val compileStatus = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Failed to compile $label shader:\nSource:\n$source\n\nLog:\n$log")
        }

        return shader
    }

    /**
     * Set uniform values on a program. Call after glUseProgram.
     */
    fun setUniforms(program: Int, params: List<Param>, values: Map<String, Any>, pass: Int, resolution: Pair<Float, Float>, escalaDePixel: Float) {
        // Built-in uniforms
        setUniform(program, "acPass", pass)
        setUniform(program, "acResolution", resolution.first, resolution.second)
        setUniform(program, "acEscalaDePixel", escalaDePixel)

        // Parameter uniforms
        for (param in params) {
            val value = values[param.name] ?: param.defaultValue
            if (value != null) {
                setUniform(program, param.name, value, param.type)
            }
        }
    }

    private fun setUniform(program: Int, name: String, value: Any, type: ParamType? = null) {
        val location = GLES30.glGetUniformLocation(program, name)
        if (location < 0) return

        when {
            value is Int -> {
                if (type == ParamType.BOOL) {
                    GLES30.glUniform1i(location, if (value != 0) 1 else 0)
                } else {
                    GLES30.glUniform1i(location, value)
                }
            }
            value is Float -> GLES30.glUniform1f(location, value)
            value is Boolean -> GLES30.glUniform1i(location, if (value) 1 else 0)
            value is Double -> GLES30.glUniform1f(location, value.toFloat())
            value is FloatArray -> when (value.size) {
                2 -> GLES30.glUniform2fv(location, 1, value, 0)
                3 -> GLES30.glUniform3fv(location, 1, value, 0)
                4 -> GLES30.glUniform4fv(location, 1, value, 0)
                else -> Log.w("DynamicShader", "Unsupported FloatArray size for $name: ${value.size}")
            }
            value is IntArray -> when (value.size) {
                2 -> GLES30.glUniform2iv(location, 1, value, 0)
                3 -> GLES30.glUniform3iv(location, 1, value, 0)
                4 -> GLES30.glUniform4iv(location, 1, value, 0)
                else -> Log.w("DynamicShader", "Unsupported IntArray size for $name: ${value.size}")
            }
            else -> Log.w("DynamicShader", "Unsupported uniform type for $name: ${value::class.simpleName}")
        }
    }

    private fun setUniform(program: Int, name: String, x: Float, y: Float) {
        val location = GLES30.glGetUniformLocation(program, name)
        if (location >= 0) {
            GLES30.glUniform2f(location, x, y)
        }
    }

    /**
     * Release all cached programs.
     */
    fun release() {
        for (program in programCache.values) {
            GLES30.glDeleteProgram(program)
        }
        programCache.clear()
    }

    companion object {
        private const val TAG = "DynamicShader"
    }
}
