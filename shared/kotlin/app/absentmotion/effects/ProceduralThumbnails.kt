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
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val THUMB_SIZE = 160

private val proceduralThumbCache = object : android.util.LruCache<String, BitmapDrawable>(128) {
    override fun sizeOf(key: String, value: BitmapDrawable): Int = 1
}

private val KNOWN_CATEGORIES = listOf(
    "color", "blur", "distort", "stylize", "keying", "procedural", "repeat",
    "3d", "text", "mbl", "time", "transform", "drawing", "opacity",
    "transition", "capcut", "generate", "glow", "glitch",
)

private val PALETTES: List<Pair<Int, Int>> = listOf(
    0xFFFF6B6B.toInt() to 0xFFFFD166.toInt(),
    0xFF4CC9F0.toInt() to 0xFF7B8CDE.toInt(),
    0xFF00E5FF.toInt() to 0xFF7C4DFF.toInt(),
    0xFFFF4D8D.toInt() to 0xFFFF9E44.toInt(),
    0xFF00F5D4.toInt() to 0xFFFF2A85.toInt(),
    0xFF56CFE1.toInt() to 0xFF5E60CE.toInt(),
    0xFF9B5DE5.toInt() to 0xFF00BBF9.toInt(),
    0xFFFFB703.toInt() to 0xFFFB5607.toInt(),
    0xFF38B000.toInt() to 0xFF00E5FF.toInt(),
    0xFF4EA8DE.toInt() to 0xFFF72585.toInt(),
    0xFF80FFDB.toInt() to 0xFF5390D9.toInt(),
    0xFFFF758F.toInt() to 0xFFC77DFF.toInt(),
    0xFFFEE440.toInt() to 0xFF00F5D4.toInt(),
    0xFFFF595E.toInt() to 0xFF1982C4.toInt(),
    0xFF6FFFE9.toInt() to 0xFF5BC0BE.toInt(),
    0xFFFF9F1C.toInt() to 0xFFE71D36.toInt(),
)

private data class ThumbStyle(
    val accentA: Int,
    val accentB: Int,
    val bgA: Int,
    val bgB: Int,
    val gradCos: Float,
    val gradSin: Float,
    val phase: Float,
    val scale: Float,
    val motif: Int,
    val cx: Float,
    val cy: Float,
)

private fun mixHash(x: Long): Long {
    var z = (x + (-7046029254386353131L))
    z = (z xor (z ushr 30)) * -0x40A7B892E31B1A47L
    z = (z xor (z ushr 27)) * -0x6B2FB644ECACEE11L
    return z xor (z ushr 31)
}

internal fun resolveVisualCategory(category: String?, name: String? = null, key: String? = null, seed: Long = 0L): String {
    if (category in KNOWN_CATEGORIES) return category!!
    val blob = "${name.orEmpty()} ${key.orEmpty()}".lowercase()
    return when {
        listOf("glitch", "vhs", "crt", "scanline", "rgb", "chromatic").any { it in blob } -> "glitch"
        listOf("blur", "bokeh", "defocus", "tilt", "focus", "smear", "sharpen").any { it in blob } -> "blur"
        listOf("glow", "bloom", "neon", "flare", "edge", "outline", "shine", "halo", "light", "saber").any { it in blob } -> "glow"
        listOf("distort", "warp", "ripple", "wave", "bulge", "pinch", "swirl", "displace", "liquify", "glass", "lens").any { it in blob } -> "distort"
        listOf("3d", "sphere", "cube", "cylinder", "torus", "flip", "perspective", "tunnel", "pyramid", "extrude").any { it in blob } -> "3d"
        listOf("repeat", "tile", "grid", "mirror", "kaleid", "checker", "hex").any { it in blob } -> "repeat"
        listOf("time", "motion", "shake", "echo", "trail", "pulse", "blink", "flicker", "strobe").any { it in blob } -> "time"
        listOf("procedural", "fractal", "noise", "gradient", "rain", "snow", "star", "cloud", "smoke", "fire", "plasma", "bonfire").any { it in blob } -> "procedural"
        listOf("color", "hue", "hsl", "saturation", "brightness", "contrast", "exposure", "levels", "curves", "tint", "tritone", "duotone", "luma", "chroma", "lut", "vignette", "invert", "posterize", "threshold", "matte", "solid").any { it in blob } -> "color"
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
    proceduralEffectThumbnail(path, category = null, suite = null, name = null, effectId = null)

fun proceduralEffectThumbnail(
    path: String?,
    category: String?,
    suite: String?,
    name: String?,
    effectId: String? = null,
): BitmapDrawable? {
    val key = path?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return null
    val cacheKey = "${effectId.orEmpty()}|$key|${category.orEmpty()}|${suite.orEmpty()}|${name.orEmpty()}"
    proceduralThumbCache.get(cacheKey)?.let { return it }

    val idHash = (effectId ?: key).hashCode().toLong()
    val nameHash = (name ?: key).hashCode().toLong()
    val seedA = mixHash((idHash shl 32) xor (nameHash and 0xFFFFFFFFL))
    val seedB = mixHash(seedA xor (suite.orEmpty().hashCode().toLong()))

    val resolvedCat = resolveVisualCategory(category, name, key, seedA)
    val style = buildStyle(resolvedCat, seedA, seedB)
    val pixels = IntArray(THUMB_SIZE * THUMB_SIZE)

    when (style.motif) {
        0 -> renderOrbRingsMotif(pixels, style)
        1 -> renderWaveRibbonsMotif(pixels, style)
        2 -> renderPrismDiamondMotif(pixels, style)
        3 -> renderMatrixDotsMotif(pixels, style)
        4 -> renderStarburstBeamsMotif(pixels, style)
        5 -> renderScanBarsMotif(pixels, style)
        else -> renderTileLatticeMotif(pixels, style)
    }
    applyCardFrame(pixels, style.accentA)

    val bitmap = Bitmap.createBitmap(THUMB_SIZE, THUMB_SIZE, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, THUMB_SIZE, 0, 0, THUMB_SIZE, THUMB_SIZE)
    val drawable = BitmapDrawable(null, bitmap)
    proceduralThumbCache.put(cacheKey, drawable)
    return drawable
}

private fun buildStyle(resolvedCat: String, seedA: Long, seedB: Long): ThumbStyle {
    val (catA, catB) = novaCategoryColors(resolvedCat)
    val palIdx = ((seedA ushr 4).toInt() and 0x7FFFFFFF) % PALETTES.size
    val (palA, palB) = PALETTES[palIdx]
    val blendFactor = 0.35f + (((seedA ushr 12) and 0xFFL) / 255f) * 0.45f
    val swapColors = ((seedA ushr 20) and 1L) == 1L
    val accentA = mix(catA, if (swapColors) palB else palA, blendFactor)
    val accentB = mix(catB, if (swapColors) palA else palB, blendFactor)

    val bgA = mix(0xFF0A0D16.toInt(), accentA, 0.08f + (((seedB ushr 2) and 0x1FL) / 31f) * 0.12f)
    val bgB = mix(0xFF151B2C.toInt(), accentB, 0.10f + (((seedB ushr 8) and 0x1FL) / 31f) * 0.14f)

    val gradAngle = (((seedA ushr 24) and 0xFFL) / 255f) * (2f * PI.toFloat())
    val phase = (((seedB ushr 14) and 0xFFL) / 255f) * (2f * PI.toFloat())
    val scale = 0.65f + (((seedB ushr 22) and 0xFFL) / 255f) * 0.90f
    val cx = 0.32f + (((seedA ushr 32) and 0xFFL) / 255f) * 0.36f
    val cy = 0.32f + (((seedB ushr 32) and 0xFFL) / 255f) * 0.36f

    val preferredMotifs = when (resolvedCat) {
        "color" -> intArrayOf(0, 4, 2, 1)
        "blur" -> intArrayOf(0, 1, 3, 4)
        "distort" -> intArrayOf(1, 4, 0, 6)
        "stylize" -> intArrayOf(3, 2, 5, 1)
        "glitch" -> intArrayOf(5, 1, 6, 3)
        "3d" -> intArrayOf(2, 6, 0, 4)
        "procedural" -> intArrayOf(1, 3, 4, 0)
        "glow" -> intArrayOf(4, 0, 2, 1)
        "repeat" -> intArrayOf(6, 3, 2, 5)
        "time" -> intArrayOf(0, 4, 5, 1)
        else -> intArrayOf(0, 1, 2, 3, 4, 5, 6)
    }
    val motifIdx = ((seedB ushr 40).toInt() and 0x7FFFFFFF) % preferredMotifs.size

    return ThumbStyle(
        accentA = accentA,
        accentB = accentB,
        bgA = bgA,
        bgB = bgB,
        gradCos = cos(gradAngle),
        gradSin = sin(gradAngle),
        phase = phase,
        scale = scale,
        motif = preferredMotifs[motifIdx],
        cx = cx,
        cy = cy,
    )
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

private fun cardBase(fx: Float, fy: Float, s: ThumbStyle): Int {
    val proj = ((fx - 0.5f) * s.gradCos + (fy - 0.5f) * s.gradSin + 0.5f).coerceIn(0f, 1f)
    return mix(s.bgA, s.bgB, proj)
}

private fun applyCardFrame(pixels: IntArray, accent: Int) {
    val frame = mix(0xFF262D42.toInt(), accent, 0.30f)
    for (i in 0 until THUMB_SIZE) {
        pixels[idx(i, 0)] = frame
        pixels[idx(i, THUMB_SIZE - 1)] = frame
        pixels[idx(0, i)] = frame
        pixels[idx(THUMB_SIZE - 1, i)] = frame
    }
}

private fun renderOrbRingsMotif(pixels: IntArray, s: ThumbStyle) {
    val ox = 1f - s.cx
    val oy = 1f - s.cy
    val rRing = 0.20f + 0.10f * s.scale
    val orbSharp = 7f + 5f * s.scale
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val base = cardBase(fx, fy, s)
        val d1 = sqrt((fx - s.cx) * (fx - s.cx) + (fy - s.cy) * (fy - s.cy))
        val d2 = sqrt((fx - ox) * (fx - ox) + (fy - oy) * (fy - oy))
        val b1 = exp(-d1 * d1 * orbSharp)
        val b2 = exp(-d2 * d2 * (orbSharp + 2f))
        val ang = atan2(fy - s.cy, fx - s.cx) + s.phase
        val ring = exp(-abs(d1 - rRing) * (32f / s.scale)) * (0.45f + 0.55f * (0.5f + 0.5f * cos(ang * 2f)))
        val c1 = mix(base, s.accentA, b1 * 0.85f)
        val c2 = mix(c1, s.accentB, b2 * 0.72f)
        pixels[idx(x, y)] = mix(c2, 0xFFFFFFFF.toInt(), ring * 0.55f)
    }
}

private fun renderWaveRibbonsMotif(pixels: IntArray, s: ThumbStyle) {
    val freq = 4.5f + 5.5f * s.scale
    val bandCount = 3.5f + 3.0f * s.scale
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val rx = (fx - 0.5f) * s.gradCos - (fy - 0.5f) * s.gradSin
        val ry = (fx - 0.5f) * s.gradSin + (fy - 0.5f) * s.gradCos
        val wave = ry + 0.14f * sin(rx * freq + s.phase) + 0.06f * cos(rx * freq * 1.7f - s.phase)
        val stripe = abs((wave * bandCount) - floor(wave * bandCount) - 0.5f)
        val line = (1f - (stripe / 0.14f).coerceIn(0f, 1f))
        val glow = exp(-abs(ry) * (3.5f / s.scale)) * 0.45f
        val col = mix(s.accentA, s.accentB, (rx + 0.5f).coerceIn(0f, 1f))
        val c1 = mix(cardBase(fx, fy, s), col, glow)
        pixels[idx(x, y)] = mix(c1, col, line * 0.82f)
    }
}

private fun renderPrismDiamondMotif(pixels: IntArray, s: ThumbStyle) {
    val outerR = 0.24f + 0.10f * s.scale
    val innerR = outerR * 0.55f
    val rot = s.phase
    val cr = cos(rot)
    val sr = sin(rot)
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - s.cx
        val dy = fy - s.cy
        val rx = dx * cr - dy * sr
        val ry = dx * sr + dy * cr
        val box = max(abs(rx), abs(ry))
        val diamond = (abs(rx) + abs(ry)) * 0.707f
        val shape = mixScalar(box, diamond, 0.5f + 0.5f * sin(s.phase * 2f))
        val outer = exp(-abs(shape - outerR) * 38f)
        val inner = exp(-abs(shape - innerR) * 42f) * 0.78f
        val spokes = exp(-abs(abs(rx) - abs(ry)) * 45f) * (if (shape in innerR..outerR) 0.75f else 0f)
        val fill = exp(-shape * 6f) * 0.28f
        val edge = (outer + inner + spokes + fill).coerceIn(0f, 1f)
        val col = mix(s.accentA, s.accentB, (fx * s.gradCos + fy * s.gradSin + 0.5f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(cardBase(fx, fy, s), col, edge)
    }
}

private fun renderMatrixDotsMotif(pixels: IntArray, s: ThumbStyle) {
    val step = (10f + 10f * s.scale)
    val freq = 3f + 4f * s.scale
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val rx = x * s.gradCos - y * s.gradSin
        val ry = x * s.gradSin + y * s.gradCos
        val cx = (floor(rx / step) + 0.5f) * step
        val cy = (floor(ry / step) + 0.5f) * step
        val dist = sqrt((rx - cx) * (rx - cx) + (ry - cy) * (ry - cy))
        val wave = 0.5f + 0.5f * sin(fx * freq + fy * freq + s.phase)
        val radius = (0.18f + 0.24f * wave) * step
        val dot = (1f - ((dist - radius) / 1.8f).coerceIn(0f, 1f))
        val col = mix(s.accentA, s.accentB, ((fx - s.cx) * s.gradCos + (fy - s.cy) * s.gradSin + 0.5f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(cardBase(fx, fy, s), col, dot * 0.90f)
    }
}

private fun renderStarburstBeamsMotif(pixels: IntArray, s: ThumbStyle) {
    val rayCount = (4 + ((s.scale * 4f).toInt())).toFloat()
    val ringR = 0.16f + 0.12f * s.scale
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - s.cx
        val dy = fy - s.cy
        val d = sqrt(dx * dx + dy * dy)
        val ang = atan2(dy, dx) + s.phase
        val rays = ((0.5f + 0.5f * cos(ang * rayCount)) * exp(-d * 3.0f)).coerceIn(0f, 1f)
        val core = exp(-d * d * 24f)
        val ring = exp(-abs(d - ringR) * 44f) * 0.7f
        val col = mix(s.accentA, s.accentB, (0.5f + 0.5f * sin(ang)))
        val c1 = mix(cardBase(fx, fy, s), col, (rays * 0.78f + ring).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(c1, 0xFFFFFFFF.toInt(), core * 0.75f)
    }
}

private fun renderScanBarsMotif(pixels: IntArray, s: ThumbStyle) {
    val bandH = (8 + (s.scale * 10f).toInt()).coerceIn(8, 22)
    val barHalfW = 0.12f + 0.14f * s.scale
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val band = ((y / bandH) + floor(s.phase * 3f).toInt()) and 3
        val shift = when (band) {
            1 -> 0.09f * s.scale
            3 -> -0.08f * s.scale
            else -> 0.02f * sin(s.phase + y * 0.05f)
        }
        val scan = if (y % 3 == 0) 0.76f else 1f
        val dist = abs((fx + shift) - s.cx)
        val core = (1f - ((dist - barHalfW) / 0.045f).coerceIn(0f, 1f))
        val accentPos = ((band / 3f) * 0.7f + 0.15f + 0.15f * s.gradCos).coerceIn(0f, 1f)
        val cShift = mix(s.accentA, s.accentB, accentPos)
        val col = mix(cardBase(fx, fy, s), cShift, core * 0.90f)
        pixels[idx(x, y)] = mix(0xFF070910.toInt(), col, scan)
    }
}

private fun renderTileLatticeMotif(pixels: IntArray, s: ThumbStyle) {
    val cells = 2.4f + 2.2f * s.scale
    val boxSize = 0.24f + 0.08f * min(s.scale, 1.3f)
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val rx = (fx - 0.5f) * s.gradCos - (fy - 0.5f) * s.gradSin + 0.5f
        val ry = (fx - 0.5f) * s.gradSin + (fy - 0.5f) * s.gradCos + 0.5f
        val tx = ((rx * cells) - floor(rx * cells)) - 0.5f
        val ty = ((ry * cells) - floor(ry * cells)) - 0.5f
        val box = max(abs(tx), abs(ty))
        val tile = (1f - ((box - boxSize) / 0.05f).coerceIn(0f, 1f))
        val col = mix(s.accentA, s.accentB, ((fx + fy) * 0.5f + 0.15f * sin(s.phase)).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(cardBase(fx, fy, s), col, tile * 0.85f)
    }
}

private fun mixScalar(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)
