package app.absentmotion.effects

import android.graphics.Bitmap
import kotlin.math.*

private const val THUMB_SIZE = 160

private val proceduralThumbCache = object : android.util.LruCache<String, android.graphics.drawable.BitmapDrawable>(32) {
    override fun sizeOf(key: String, value: android.graphics.drawable.BitmapDrawable): Int = 1
}

private val proceduralKeys = setOf(
    "custom", "textexplosion", "huesaturationae",
    "ae4colorgradient", "aebevelalpha", "aefill", "aeinvert", "aelevels", "aeopticscompensation", "aetint", "aetritone",
    "bccbrightnesscontrast", "bcccolorcorrection", "bcccrossglitch", "bccfilmgrain", "bcchalftone", "bccprism", "bcctritone",
    "aeanglecontrol", "aeapplycolorlut", "aeaudiospectrum", "aeaudiowaveform", "aecheckboxcontrol", "aecolorcontrol",
    "aedirectionalblur", "aedisplacementmap", "aedropshadow", "aeelement", "aelinearwipe", "aelumetri", "aemeshwarp",
    "aeopticalflares", "aepointcontrol", "aeradialblur", "aeslidercontrol", "aetwirl", "aevibrance", "aewarp", "aewavewarp",
    "yyramp", "bcc3dimageshatter", "bccdirectionalblur", "bccdisplacementmap", "bccdropshadow", "bcclensblur",
    "bcclightwrap", "bccmagicsharp", "bccraysring", "bccraystextured", "bccrippledissolve", "bccripple", "bccrain",
    "bleed", "blobtrackerv2", "pedg", "deepglowpro", "colorista", "mblookscolorista", "edgesoftness", "mblooksedgesoftness", "hazeflare", "mblookshazeflare", "mblookshuesaturation",
    "sblurmocurves", "sdropshadow", "sglow", "sshake", "ssharpen", "stextureflux", "stextureplasma", "unichromab", "unsharpmaskae", "saberae1", "texttransformpro", "ransomnote",
)

fun proceduralEffectThumbnail(path: String?): android.graphics.drawable.BitmapDrawable? {
    val key = path?.substringAfterLast('/')?.substringBeforeLast('.') ?: return null
    if (key !in proceduralKeys) return null
    val cacheKey = path
    proceduralThumbCache.get(cacheKey)?.let { return it }
    val pixels = IntArray(THUMB_SIZE * THUMB_SIZE)
    when (key) {
        "textexplosion" -> renderTextExplosion(pixels)
        "huesaturationae" -> renderHueSaturationAe(pixels)
        "stextureflux" -> renderTextureFlux(pixels)
        "stextureplasma" -> renderTexturePlasma(pixels)
        "colorista", "mblookscolorista" -> renderLooksColorista(pixels)
        "mblookshuesaturation" -> renderLooksHueSaturation(pixels)
        "unichromab" -> renderLooksChromaticAberration(pixels)
        "hazeflare", "mblookshazeflare" -> renderLooksHazeFlare(pixels)
        "edgesoftness", "mblooksedgesoftness" -> renderLooksEdgeSoftness(pixels)
        "ssharpen" -> renderSSharpen(pixels)
        "unsharpmaskae" -> renderBccUnsharpMask(pixels)
        "sglow" -> renderSGlow(pixels)
        "sblurmocurves" -> renderSBlurMoCurves(pixels)
        "saberae1" -> renderSaberAe1(pixels)
        "texttransformpro" -> renderTextTransformPro(pixels)
        "ransomnote" -> renderRansomNote(pixels)
        "aelumetri" -> renderMagicBulletLooks(pixels)
        "bccraysring", "bccraystextured" -> renderTextureLoops(pixels)
        "bccripple", "bccrippledissolve" -> renderTextureCells(pixels)
        else -> renderCustom(pixels)
    }
    val bitmap = Bitmap.createBitmap(THUMB_SIZE, THUMB_SIZE, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, THUMB_SIZE, 0, 0, THUMB_SIZE, THUMB_SIZE)
    val drawable = android.graphics.drawable.BitmapDrawable(null, bitmap)
    proceduralThumbCache.put(cacheKey, drawable)
    return drawable
}

private fun idx(x: Int, y: Int) = y * THUMB_SIZE + x

private fun put(pixels: IntArray, x: Int, y: Int, color: Int) {
    if (x in 0 until THUMB_SIZE && y in 0 until THUMB_SIZE) pixels[idx(x, y)] = color
}

private fun mix(a: Int, b: Int, t: Float): Int {
    val tf = t.coerceIn(0f, 1f)
    val ar = (a shr 16) and 0xFF; val ag = (a shr 8) and 0xFF; val ab = a and 0xFF
    val br = (b shr 16) and 0xFF; val bg = (b shr 8) and 0xFF; val bb = b and 0xFF
    val r = (ar + (br - ar) * tf).toInt()
    val g = (ag + (bg - ag) * tf).toInt()
    val bl = (ab + (bb - ab) * tf).toInt()
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
}

private fun renderCustom(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        val grad = mix(0xFF0B0F1A.toInt(), 0xFF1A1F2E.toInt(), fy)
        // subtle glowing geometric accent: diamond
        val cx = 0.5f; val cy = 0.5f
        val d = abs(fx - cx) + abs(fy - cy)
        val glow = (1f - (d / 0.45f).coerceIn(0f, 1f)) * 0.35f
        pixels[idx(x, y)] = if (glow > 0f) mix(grad, 0xFF6C8CFF.toInt(), glow) else grad
    }
}

private fun renderTextureCells(pixels: IntArray) {
    // fixed seeds
    val seeds = arrayOf(
        0.12f to 0.18f, 0.35f to 0.28f, 0.62f to 0.15f, 0.82f to 0.32f,
        0.22f to 0.55f, 0.50f to 0.48f, 0.78f to 0.60f, 0.08f to 0.82f,
        0.40f to 0.78f, 0.68f to 0.88f
    )
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        var min1 = Float.MAX_VALUE; var min2 = Float.MAX_VALUE; var si = 0
        for ((i, s) in seeds.withIndex()) {
            val dx = fx - s.first; val dy = fy - s.second
            val d = dx * dx + dy * dy
            if (d < min1) { min2 = min1; min1 = d; si = i } else if (d < min2) min2 = d
        }
        val edge = (sqrt(min2) - sqrt(min1)).coerceIn(0f, 0.25f)
        val cellGlow = (1f - (sqrt(min1) / 0.4f).coerceIn(0f, 1f)) * 0.4f
        val base = mix(0xFF061229.toInt(), 0xFF0A2A4A.toInt(), (si % 5) / 4f)
        val cyan = 0xFF00E5FF.toInt()
        val glowStrength = (edge * 4f).coerceIn(0f, 1f) * 0.9f + cellGlow
        pixels[idx(x, y)] = mix(base, cyan, glowStrength)
    }
}

private fun renderTextureFlux(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f) * 6f; val fy = y / (THUMB_SIZE - 1f) * 6f
        val v = sin(fx + sin(fy)) + cos(fy + cos(fx * 0.7f))
        val t = ((v + 2f) / 4f).coerceIn(0f, 1f)
        val purple = 0xFF7C4DFF.toInt(); val cyan = 0xFF00E5FF.toInt()
        pixels[idx(x, y)] = mix(purple, cyan, t)
    }
}

private fun renderTextureLoops(pixels: IntArray) {
    val cx = (THUMB_SIZE - 1) / 2f; val cy = (THUMB_SIZE - 1) / 2f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x - cx; val dy = y - cy
        val dist = sqrt(dx * dx + dy * dy)
        val wave = sin(dist * 0.35f)
        val contour = (abs(wave) < 0.12f)
        val base = mix(0xFF050816.toInt(), 0xFF0A1A2E.toInt(), (dist / 90f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = if (contour) 0xFF00FFC6.toInt() else base
    }
}

private fun renderTexturePlasma(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f) * 8f; val fy = y / (THUMB_SIZE - 1f) * 8f
        val v = sin(fx + fy) + sin(fx - fy) + sin(sqrt(fx * fx + fy * fy))
        val t = ((v + 3f) / 6f).coerceIn(0f, 1f)
        // magenta -> orange -> blue
        val c1 = 0xFFFF2D95.toInt(); val c2 = 0xFFFF8A00.toInt(); val c3 = 0xFF2D7BFF.toInt()
        val color = if (t < 0.5f) mix(c1, c2, t * 2f) else mix(c2, c3, (t - 0.5f) * 2f)
        pixels[idx(x, y)] = color
    }
}

private val glyphs = mapOf(
    'A' to listOf("01110","10001","10001","11111","10001","10001","10001"),
    'B' to listOf("11110","10001","10001","11110","10001","10001","11110"),
    'C' to listOf("01111","10000","10000","10000","10000","10000","01111")
)

private fun renderTextExplosion(pixels: IntArray) {
    for (i in pixels.indices) pixels[i] = 0xFF0A0A12.toInt()
    val scale = 6
    val positions = listOf('A' to (18 to 30), 'B' to (60 to 78), 'C' to (108 to 42))
    // glow pass
    for ((ch, pos) in positions) {
        val (ox, oy) = pos
        val g = glyphs[ch] ?: continue
        for (gy in g.indices) for (gx in g[gy].indices) {
            if (g[gy][gx] == '1') {
                for (sy in 0 until scale) for (sx in 0 until scale) {
                    val px = ox + gx * scale + sx
                    val py = oy + gy * scale + sy
                    put(pixels, px, py, 0xFFFFFFFF.toInt())
                }
            }
        }
    }
    // halo
    val bright = pixels.copyOf()
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        if (bright[idx(x, y)] == 0xFFFFFFFF.toInt()) continue
        var minD = Float.MAX_VALUE
        for (yy in 0 until THUMB_SIZE) for (xx in 0 until THUMB_SIZE) {
            if (bright[idx(xx, yy)] == 0xFFFFFFFF.toInt()) {
                val d = (x - xx) * (x - xx) + (y - yy) * (y - yy)
                if (d < minD) minD = d.toFloat()
            }
        }
        if (minD < 400f) {
            val t = (1f - (sqrt(minD) / 20f).coerceIn(0f, 1f)) * 0.6f
            pixels[idx(x, y)] = mix(pixels[idx(x, y)], 0xFF88CCFF.toInt(), t)
        }
    }
}
private fun renderMagicBulletLooks(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fy = y / (THUMB_SIZE - 1f)
        val grad = mix(0xFF1A1208.toInt(), 0xFF3A2A12.toInt(), fy)
        pixels[idx(x, y)] = grad
    }
}

private fun renderLooksColorista(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        pixels[idx(x, y)] = mix(0xFF12081A.toInt(), 0xFF2A123A.toInt(), (fx + fy) * 0.5f)
    }
}

private fun renderLooksHueSaturation(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val hue = (fx * 6f).toInt() % 6
        pixels[idx(x, y)] = when (hue) {
            0 -> 0xFFFF4444.toInt()
            1 -> 0xFFAAAA44.toInt()
            2 -> 0xFF44FF44.toInt()
            3 -> 0xFF44AAAA.toInt()
            4 -> 0xFF4444FF.toInt()
            else -> 0xFFAA44AA.toInt()
        }
    }
}

private fun renderLooksChromaticAberration(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        val r = (fx * 255).toInt().coerceIn(0, 255)
        val g = (fy * 255).toInt().coerceIn(0, 255)
        val b = ((1f - fx) * 255).toInt().coerceIn(0, 255)
        pixels[idx(x, y)] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

private fun renderLooksHazeFlare(pixels: IntArray) {
    val cx = (THUMB_SIZE - 1) / 2f; val cy = (THUMB_SIZE - 1) / 2f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x - cx; val dy = y - cy
        val dist = kotlin.math.sqrt(dx * dx + dy * dy)
        val glow = (1f - (dist / 90f).coerceIn(0f, 1f)) * 0.8f
        pixels[idx(x, y)] = mix(0xFF0A0A12.toInt(), 0xFFFFCEB2.toInt(), glow)
    }
}

private fun renderLooksEdgeSoftness(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        val v = kotlin.math.sin(fx * 12f) * kotlin.math.cos(fy * 12f)
        val t = ((v + 1f) * 0.5f).coerceIn(0f, 1f)
        pixels[idx(x, y)] = mix(0xFF0B0F1A.toInt(), 0xFF6C8CFF.toInt(), t * 0.6f)
    }
}

private fun renderHueSaturationAe(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        val t = (fx * 0.6f + fy * 0.4f).coerceIn(0f, 1f)
        pixels[idx(x, y)] = mix(0xFF102030.toInt(), 0xFF306090.toInt(), t)
    }
}

private fun renderSSharpen(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val edge = if ((x + y) % 7 == 0) 1f else 0f
        pixels[idx(x, y)] = mix(0xFF0A0A0A.toInt(), 0xFFFFFFFF.toInt(), edge)
    }
}

private fun renderBccUnsharpMask(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f); val fy = y / (THUMB_SIZE - 1f)
        val r = kotlin.math.sqrt((fx - 0.5f) * (fx - 0.5f) + (fy - 0.5f) * (fy - 0.5f))
        val t = (1f - (r / 0.7f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(0xFF050505.toInt(), 0xFF808080.toInt(), t)
    }
}

private fun renderSGlow(pixels: IntArray) {
    val cx = (THUMB_SIZE - 1) / 2f; val cy = (THUMB_SIZE - 1) / 2f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x - cx; val dy = y - cy
        val dist = kotlin.math.sqrt(dx * dx + dy * dy)
        val glow = (1f - (dist / 70f).coerceIn(0f, 1f)) * 0.9f
        pixels[idx(x, y)] = mix(0xFF0A0A12.toInt(), 0xFFFFCEB2.toInt(), glow)
    }
}

private fun renderSBlurMoCurves(pixels: IntArray) {
    val cx = (THUMB_SIZE - 1) / 2f
    val cy = (THUMB_SIZE - 1) / 2f
    val maxR = THUMB_SIZE * 0.52f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x - cx
        val dy = y - cy
        val r = sqrt(dx * dx + dy * dy) / maxR
        val baseAngle = atan2(dy, dx)
        var acc = 0f
        val samples = 8
        for (i in 0 until samples) {
            val t = i / (samples - 1f) - 0.5f
            val sr = (r * (1f + t * 0.32f)).coerceAtLeast(0.001f)
            val sa = baseAngle + t * 0.42f
            val sx = sr * cos(sa)
            val sy = sr * sin(sa)
            val checker = ((floor(sx * 4f + 4f).toInt() + floor(sy * 4f + 4f).toInt()) and 1)
            val ring = exp(-abs(sr - 0.52f) * 9f)
            acc += checker * 0.45f + ring * 0.75f
        }
        val v = (acc / samples).coerceIn(0f, 1f)
        val bg = mix(0xFF080C18.toInt(), 0xFF1A2848.toInt(), (1f - r).coerceIn(0f, 1f))
        val streak = mix(0xFF3A7BFF.toInt(), 0xFFFFB86C.toInt(), (r * 0.85f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(bg, streak, v)
    }
}

private fun renderSaberAe1(pixels: IntArray) {
    val cx = (THUMB_SIZE - 1) / 2f
    val cy = (THUMB_SIZE - 1) / 2f
    val ringRadius = THUMB_SIZE * 0.28f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x - cx
        val dy = y - cy
        val dist = sqrt(dx * dx + dy * dy)
        val ringDist = abs(dist - ringRadius)
        val halo = exp(-ringDist / 16f) * 0.95f
        val core = exp(-ringDist / 2.6f)
        val bg = 0xFF070B14.toInt()
        val withHalo = mix(bg, 0xFF00D8FF.toInt(), halo)
        pixels[idx(x, y)] = mix(withHalo, 0xFFFFFFFF.toInt(), core)
    }
}

private fun renderTextTransformPro(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val bg = mix(0xFF0B1020.toInt(), 0xFF1B1438.toInt(), fy)
        val bar1 = if (fy in 0.28f..0.44f && fx in 0.16f..0.48f) 1f else 0f
        val bar2 = if (fy in 0.48f..0.64f && fx in 0.30f..0.72f) 1f else 0f
        val bar3 = if (fy in 0.68f..0.84f && fx in 0.44f..0.86f) 1f else 0f
        val c1 = mix(bg, 0xFF56C2FF.toInt(), bar1 * (1f - fx * 0.25f))
        val c2 = mix(c1, 0xFFFFB454.toInt(), bar2 * 0.9f)
        pixels[idx(x, y)] = mix(c2, 0xFFFFFFFF.toInt(), bar3 * 0.95f)
    }
}

private fun renderRansomNote(pixels: IntArray) {
    val bmp = Bitmap.createBitmap(THUMB_SIZE, THUMB_SIZE, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    canvas.drawColor(0xFF141218.toInt())

    data class TileSpec(val ch: String, val cx: Float, val cy: Float, val angle: Float, val bg: Int, val fg: Int)
    val specs = listOf(
        TileSpec("R", 42f, 84f, -12f, 0xFFF3EAD3.toInt(), 0xFF191716.toInt()),
        TileSpec("A", 82f, 74f, 8f, 0xFFE63946.toInt(), 0xFFFFFFFF.toInt()),
        TileSpec("N", 120f, 88f, -6f, 0xFFF4C430.toInt(), 0xFF181818.toInt()),
    )
    val shadowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88000000.toInt()
    }
    val tilePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 36f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = android.graphics.Paint.Align.CENTER
    }
    val w = 22f
    val h = 27f
    for ((index, spec) in specs.withIndex()) {
        val path = android.graphics.Path().apply {
            moveTo(-w, -h)
            lineTo(-w * 0.35f, -h - 2f + (index % 2) * 3f)
            lineTo(w * 0.35f, -h + 2f)
            lineTo(w, -h)
            lineTo(w + 2f, -h * 0.25f)
            lineTo(w - 1.5f, h * 0.35f)
            lineTo(w, h)
            lineTo(w * 0.3f, h + 2f)
            lineTo(-w * 0.35f, h - 1.5f)
            lineTo(-w, h)
            lineTo(-w - 2f, h * 0.2f)
            lineTo(-w + 1.5f, -h * 0.35f)
            close()
        }
        canvas.save()
        canvas.translate(spec.cx, spec.cy)
        canvas.rotate(spec.angle)
        canvas.save()
        canvas.translate(4f, 6f)
        canvas.drawPath(path, shadowPaint)
        canvas.restore()
        tilePaint.color = spec.bg
        canvas.drawPath(path, tilePaint)
        textPaint.color = spec.fg
        canvas.drawText(spec.ch, 0f, 13f, textPaint)
        canvas.restore()
    }
    bmp.getPixels(pixels, 0, THUMB_SIZE, 0, 0, THUMB_SIZE, THUMB_SIZE)
    bmp.recycle()
}
