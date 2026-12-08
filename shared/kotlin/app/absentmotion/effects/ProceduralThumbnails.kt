package app.absentmotion.effects

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

private const val THUMB_SIZE = 160

private val proceduralThumbCache = object : android.util.LruCache<String, BitmapDrawable>(64) {
    override fun sizeOf(key: String, value: BitmapDrawable): Int = 1
}

private val KNOWN_CATEGORIES = listOf("color", "blur", "distort", "stylize", "glitch", "3d", "procedural", "glow", "repeat", "time")

internal fun resolveVisualCategory(category: String?, name: String? = null, key: String? = null, seed: Long = 0L): String {
    if (category in KNOWN_CATEGORIES) return category!!
    val blob = "${name.orEmpty()} ${key.orEmpty()}".lowercase()
    return when {
        listOf("glitch", "vhs", "crt", "scanline", "rgb", "chromatic").any { it in blob } -> "glitch"
        listOf("blur", "bokeh", "defocus", "tilt", "focus", "smear").any { it in blob } -> "blur"
        listOf("glow", "bloom", "neon", "flare", "edge", "outline", "shine", "halo", "light").any { it in blob } -> "glow"
        listOf("distort", "warp", "ripple", "wave", "bulge", "pinch", "swirl", "displace", "liquify", "glass", "lens").any { it in blob } -> "distort"
        listOf("3d", "sphere", "cube", "cylinder", "torus", "flip", "perspective", "tunnel", "pyramid", "extrude").any { it in blob } -> "3d"
        listOf("repeat", "tile", "grid", "mirror", "kaleid", "checker", "hex").any { it in blob } -> "repeat"
        listOf("time", "motion", "shake", "echo", "trail", "pulse", "blink", "flicker", "strobe").any { it in blob } -> "time"
        listOf("procedural", "fractal", "noise", "gradient", "rain", "snow", "star", "cloud", "smoke", "fire", "plasma").any { it in blob } -> "procedural"
        listOf("color", "hue", "saturation", "brightness", "contrast", "exposure", "levels", "curves", "tint", "tritone", "duotone", "luma", "chroma", "lut", "vignette", "invert", "posterize", "threshold", "matte", "solid").any { it in blob } -> "color"
        else -> KNOWN_CATEGORIES[((seed.toInt() and 0x7FFFFFFF) % KNOWN_CATEGORIES.size)]
    }
}

internal fun novaCategoryColors(category: String?): Pair<Int, Int> = when (category) {
    "color" -> 0xFFFF6B6B.toInt() to 0xFFFFD166.toInt()
    "blur" -> 0xFF4CC9F0.toInt() to 0xFF7B8CDE.toInt()
    "distort" -> 0xFF00E5FF.toInt() to 0xFF7C4DFF.toInt()
    "stylize" -> 0xFFFF4D8D.toInt() to 0xFFFF9E44.toInt()
    "glitch" -> 0xFF00F5D4.toInt() to 0xFFFF2A85.toInt()
    "3d" -> 0xFF56CFE1.toInt() to 0xFF5E60CE.toInt()
    "procedural" -> 0xFF9B5DE5.toInt() to 0xFF00BBF9.toInt()
    "glow" -> 0xFFFFB703.toInt() to 0xFFFB5607.toInt()
    "repeat" -> 0xFF38B000.toInt() to 0xFF00E5FF.toInt()
    "time" -> 0xFF4EA8DE.toInt() to 0xFFF72585.toInt()
    else -> 0xFF6C8CFF.toInt() to 0xFF00D8FF.toInt()
}

fun proceduralEffectThumbnail(path: String?): BitmapDrawable? =
    proceduralEffectThumbnail(path, category = null, suite = null, name = null)

fun proceduralEffectThumbnail(
    path: String?,
    category: String?,
    suite: String?,
    name: String?,
): BitmapDrawable? {
    val key = path?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return null
    val cacheKey = "$key|${category.orEmpty()}|${suite.orEmpty()}|${name.orEmpty()}"
    proceduralThumbCache.get(cacheKey)?.let { return it }

    val seed = (key.hashCode() * 31 + (suite ?: "").hashCode()).toLong() and 0xFFFFFFFFL
    val phase = ((seed % 360L) / 360f) * (2f * PI.toFloat())
    val resolvedCat = resolveVisualCategory(category, name, key, seed)
    val (accentA, accentB) = novaCategoryColors(resolvedCat)
    val pixels = IntArray(THUMB_SIZE * THUMB_SIZE)

    when (resolvedCat) {
        "color" -> renderColorCard(pixels, accentA, accentB, phase)
        "blur" -> renderBlurCard(pixels, accentA, accentB, phase)
        "distort" -> renderDistortCard(pixels, accentA, accentB, phase)
        "stylize" -> renderStylizeCard(pixels, accentA, accentB, phase)
        "glitch" -> renderGlitchCard(pixels, accentA, accentB, phase)
        "3d" -> renderThreeDCard(pixels, accentA, accentB, phase)
        "procedural" -> renderProceduralCard(pixels, accentA, accentB, phase)
        "glow" -> renderGlowCard(pixels, accentA, accentB, phase)
        "repeat" -> renderRepeatCard(pixels, accentA, accentB, phase)
        "time" -> renderTimeCard(pixels, accentA, accentB, phase)
        else -> renderColorCard(pixels, accentA, accentB, phase)
    }
    applyCardFrame(pixels, accentA)

    val bitmap = Bitmap.createBitmap(THUMB_SIZE, THUMB_SIZE, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, THUMB_SIZE, 0, 0, THUMB_SIZE, THUMB_SIZE)
    val drawable = BitmapDrawable(null, bitmap)
    proceduralThumbCache.put(cacheKey, drawable)
    return drawable
}

private fun idx(x: Int, y: Int): Int = y * THUMB_SIZE + x

private fun mix(a: Int, b: Int, t: Float): Int {
    val tf = t.coerceIn(0f, 1f)
    val ar = (a shr 16) and 0xFF
    val ag = (a shr 8) and 0xFF
    val ab = a and 0xFF
    val br = (b shr 16) and 0xFF
    val bg = (b shr 8) and 0xFF
    val bb = b and 0xFF
    val r = (ar + (br - ar) * tf).toInt()
    val g = (ag + (bg - ag) * tf).toInt()
    val bl = (ab + (bb - ab) * tf).toInt()
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
}

private fun cardBase(fx: Float, fy: Float): Int =
    mix(0xFF0B0E17.toInt(), 0xFF171C2B.toInt(), (fx * 0.35f + fy * 0.65f))

private fun applyCardFrame(pixels: IntArray, accent: Int) {
    val frame = mix(0xFF262D42.toInt(), accent, 0.28f)
    for (i in 0 until THUMB_SIZE) {
        pixels[idx(i, 0)] = frame
        pixels[idx(i, THUMB_SIZE - 1)] = frame
        pixels[idx(0, i)] = frame
        pixels[idx(THUMB_SIZE - 1, i)] = frame
    }
}

private fun renderColorCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    val cx = 0.5f + 0.08f * cos(phase)
    val cy = 0.5f + 0.08f * sin(phase)
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val base = cardBase(fx, fy)
        val dx = fx - cx
        val dy = fy - cy
        val d = sqrt(dx * dx + dy * dy)
        val orb = exp(-d * d * 10f)
        val ang = (atan2(dy, dx) + phase) * 0.5f
        val tone = mix(accentA, accentB, (0.5f + 0.5f * sin(ang)))
        val ring = exp(-abs(d - 0.28f) * 32f) * 0.7f
        val c1 = mix(base, tone, orb * 0.85f)
        pixels[idx(x, y)] = mix(c1, 0xFFFFFFFF.toInt(), ring * 0.45f)
    }
}

private fun renderBlurCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    val ox = 0.38f + 0.06f * cos(phase)
    val oy = 0.42f + 0.06f * sin(phase)
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val d1 = sqrt((fx - ox) * (fx - ox) + (fy - oy) * (fy - oy))
        val d2 = sqrt((fx - (1f - ox)) * (fx - (1f - ox)) + (fy - (1f - oy)) * (fy - (1f - oy)))
        val b1 = exp(-d1 * d1 * 9f)
        val b2 = exp(-d2 * d2 * 11f)
        val base = cardBase(fx, fy)
        val c1 = mix(base, accentA, b1 * 0.85f)
        pixels[idx(x, y)] = mix(c1, accentB, b2 * 0.75f)
    }
}

private fun renderDistortCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - 0.5f
        val dy = fy - 0.5f
        val r = sqrt(dx * dx + dy * dy)
        val warp = exp(-r * 3.8f) * 0.14f
        val wx = fx + warp * sin(fy * 12f + phase)
        val wy = fy + warp * cos(fx * 12f + phase)
        val gx = abs((wx * 6f) - floor(wx * 6f) - 0.5f)
        val gy = abs((wy * 6f) - floor(wy * 6f) - 0.5f)
        val line = max(1f - (gx / 0.08f).coerceIn(0f, 1f), 1f - (gy / 0.08f).coerceIn(0f, 1f))
        val col = mix(accentA, accentB, fx)
        pixels[idx(x, y)] = mix(cardBase(fx, fy), col, line * 0.8f)
    }
}

private fun renderStylizeCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    val step = 16f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val cx = (floor(x / step) + 0.5f) * step
        val cy = (floor(y / step) + 0.5f) * step
        val dist = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
        val tone = (0.5f + 0.5f * sin(fx * 4f + fy * 4f + phase)).coerceIn(0.15f, 0.95f)
        val dot = (1f - ((dist - tone * step * 0.36f) / 1.8f).coerceIn(0f, 1f))
        val col = mix(accentA, accentB, fx * 0.6f + fy * 0.4f)
        pixels[idx(x, y)] = mix(cardBase(fx, fy), col, dot * 0.88f)
    }
}

private fun renderGlitchCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val band = ((y / 14) + floor(phase * 2f).toInt()) % 4
        val shift = if (band == 1) 0.08f else if (band == 3) -0.06f else 0f
        val scan = if (y % 4 == 0) 0.78f else 1f
        val bar = abs((fx + shift) - 0.5f)
        val core = (1f - ((bar - 0.14f) / 0.04f).coerceIn(0f, 1f))
        val cShift = mix(accentA, accentB, if (shift >= 0f) 0.2f else 0.85f)
        val col = mix(cardBase(fx, fy), cShift, core * 0.9f)
        pixels[idx(x, y)] = mix(0xFF070910.toInt(), col, scan)
    }
}

private fun renderThreeDCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    val tilt = 0.25f * sin(phase)
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - 0.5f
        val dy = fy - 0.5f
        val rx = dx * cos(tilt) - dy * sin(tilt)
        val ry = dx * sin(tilt) + dy * cos(tilt)
        val box = max(abs(rx), abs(ry))
        val outer = exp(-abs(box - 0.28f) * 38f)
        val inner = exp(-abs(box - 0.16f) * 38f) * 0.7f
        val diag = exp(-abs(abs(rx) - abs(ry)) * 45f) * (if (box in 0.16f..0.28f) 0.85f else 0f)
        val edge = (outer + inner + diag).coerceIn(0f, 1f)
        val col = mix(accentA, accentB, fy)
        pixels[idx(x, y)] = mix(cardBase(fx, fy), col, edge)
    }
}

private fun renderProceduralCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val v = sin(fx * 7f + phase + cos(fy * 5f)) + cos(fy * 6f - sin(fx * 5f + phase))
        val t = ((v + 2f) * 0.25f).coerceIn(0f, 1f)
        val grad = mix(accentA, accentB, t)
        pixels[idx(x, y)] = mix(cardBase(fx, fy), grad, 0.35f + 0.55f * t)
    }
}

private fun renderGlowCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    val rRing = 0.24f + 0.03f * sin(phase)
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val d = sqrt((fx - 0.5f) * (fx - 0.5f) + (fy - 0.5f) * (fy - 0.5f))
        val ringDist = abs(d - rRing)
        val halo = exp(-ringDist * 14f) * 0.9f
        val core = exp(-ringDist * 55f)
        val c1 = mix(cardBase(fx, fy), mix(accentA, accentB, fy), halo)
        pixels[idx(x, y)] = mix(c1, 0xFFFFFFFF.toInt(), core * 0.9f)
    }
}

private fun renderRepeatCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val tx = (fx * 3f) % 1f - 0.5f
        val ty = (fy * 3f) % 1f - 0.5f
        val box = max(abs(tx), abs(ty))
        val tile = (1f - ((box - 0.28f) / 0.05f).coerceIn(0f, 1f))
        val col = mix(accentA, accentB, ((fx + fy) * 0.5f + 0.1f * sin(phase)).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(cardBase(fx, fy), col, tile * 0.85f)
    }
}

private fun renderTimeCard(pixels: IntArray, accentA: Int, accentB: Int, phase: Float) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - 0.5f
        val dy = fy - 0.5f
        val d = sqrt(dx * dx + dy * dy)
        val ang = atan2(dy, dx) + phase
        val arc1 = exp(-abs(d - 0.28f) * 40f) * (0.4f + 0.6f * (0.5f + 0.5f * cos(ang * 2f)))
        val arc2 = exp(-abs(d - 0.17f) * 42f) * (0.4f + 0.6f * (0.5f + 0.5f * sin(ang * 3f)))
        val dot = exp(-d * 18f) * 0.8f
        val col = mix(accentA, accentB, (0.5f + 0.5f * sin(ang)))
        pixels[idx(x, y)] = mix(cardBase(fx, fy), col, (arc1 + arc2 + dot).coerceIn(0f, 1f))
    }
}
