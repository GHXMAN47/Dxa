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
    "uniwobblewarp", "unichromdisplace", "unilcdpixels", "unistipple", "uniedgeglow", "mblooks2strip",
    "mblooksmojoii", "mblookswarmcool", "mblooksautoshoulder", "mblooksnegbleach", "mblooksspotexposure", "mblooksrangedsat", "tcshine", "tcstarglow",
    "bccfastfilmglow", "bccdamagedtv", "bccchromafan", "bcclightleaks",
    "aefractalnoise", "aeliquify",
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
        "uniwobblewarp" -> renderUniWobbleWarp(pixels)
        "unichromdisplace" -> renderUniChromDisplace(pixels)
        "unilcdpixels" -> renderUniLcdPixels(pixels)
        "unistipple" -> renderUniStipple(pixels)
        "uniedgeglow" -> renderUniEdgeGlow(pixels)
        "mblooks2strip" -> renderMbLooks2Strip(pixels)
        "mblooksmojoii" -> renderMbLooksMojoII(pixels)
        "mblookswarmcool" -> renderMbLooksWarmCool(pixels)
        "mblooksautoshoulder" -> renderMbLooksAutoShoulder(pixels)
        "mblooksnegbleach" -> renderMbLooksNegBleach(pixels)
        "mblooksspotexposure" -> renderMbLooksSpotExposure(pixels)
        "mblooksrangedsat" -> renderMbLooksRangedSat(pixels)
        "tcshine" -> renderTcShine(pixels)
        "tcstarglow" -> renderTcStarglow(pixels)
        "bccfastfilmglow" -> renderBccFastFilmGlow(pixels)
        "bccdamagedtv" -> renderBccDamagedTv(pixels)
        "bccchromafan" -> renderBccChromaFan(pixels)
        "bcclightleaks" -> renderBccLightLeaks(pixels)
        "aefractalnoise" -> renderAeFractalNoise(pixels)
        "aeliquify" -> renderAeLiquify(pixels)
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

private fun renderUniWobbleWarp(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val wx = fx + 0.08f * sin(fy * 12f) + 0.03f * sin(fy * 25f)
        val wy = fy + 0.08f * cos(fx * 12f) + 0.03f * cos(fx * 22f)
        val gx = (floor(wx * 6f).toInt() and 1)
        val gy = (floor(wy * 6f).toInt() and 1)
        val check = (gx xor gy) == 0
        val bg = mix(0xFF14182E.toInt(), 0xFF1F2B4D.toInt(), fy)
        val fg = mix(0xFF5CE1E6.toInt(), 0xFF7C6CFF.toInt(), fx)
        pixels[idx(x, y)] = if (check) fg else bg
    }
}

private fun renderUniChromDisplace(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f) - 0.5f
        val fy = y / (THUMB_SIZE - 1f) - 0.5f
        val rDist = sqrt((fx - 0.06f) * (fx - 0.06f) + fy * fy)
        val gDist = sqrt(fx * fx + fy * fy)
        val bDist = sqrt((fx + 0.06f) * (fx + 0.06f) + fy * fy)
        val r = (1f - ((rDist - 0.22f) / 0.06f).coerceIn(0f, 1f))
        val g = (1f - ((gDist - 0.22f) / 0.06f).coerceIn(0f, 1f))
        val b = (1f - ((bDist - 0.22f) / 0.06f).coerceIn(0f, 1f))
        val ri = (18 + (r * 237f)).toInt().coerceIn(0, 255)
        val gi = (20 + (g * 235f)).toInt().coerceIn(0, 255)
        val bi = (34 + (b * 221f)).toInt().coerceIn(0, 255)
        pixels[idx(x, y)] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }
}

private fun renderUniLcdPixels(pixels: IntArray) {
    val cell = 12
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val cx = (x / cell) * cell + cell / 2f
        val cy = (y / cell) * cell + cell / 2f
        val fx = cx / THUMB_SIZE
        val fy = cy / THUMB_SIZE
        val sub = (x % cell) / (cell / 3)
        val rowGap = if (y % cell == 0 || y % cell == cell - 1) 0.25f else 1f
        val colGap = if ((x % (cell / 3)) == 0) 0.45f else 1f
        val gain = rowGap * colGap
        val baseR = (0.25f + 0.75f * fx) * gain
        val baseG = (0.35f + 0.65f * (1f - fy)) * gain
        val baseB = (0.4f + 0.6f * fy) * gain
        val r = if (sub == 0) (baseR * 255f).toInt().coerceIn(0, 255) else 12
        val g = if (sub == 1) (baseG * 255f).toInt().coerceIn(0, 255) else 12
        val b = if (sub == 2) (baseB * 255f).toInt().coerceIn(0, 255) else 12
        pixels[idx(x, y)] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

private fun renderUniStipple(pixels: IntArray) {
    val step = 12
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val gx = x / step
        val gy = y / step
        val jx = sin(gx * 12.9898f + gy * 78.233f) * 2.4f
        val jy = cos(gx * 39.346f + gy * 11.135f) * 2.4f
        val cx = gx * step + step * 0.5f + jx
        val cy = gy * step + step * 0.5f + jy
        val luma = (x / (THUMB_SIZE - 1f)) * 0.65f + (y / (THUMB_SIZE - 1f)) * 0.35f
        val radius = sqrt((1f - luma).coerceIn(0f, 1f)) * step * 0.48f
        val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) - radius
        val ink = (1f - (d / 1.5f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(0xFFF3EFE6.toInt(), 0xFF17171B.toInt(), ink)
    }
}

private fun renderUniEdgeGlow(pixels: IntArray) {
    val cx = (THUMB_SIZE - 1) * 0.5f
    val cy = (THUMB_SIZE - 1) * 0.5f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = abs(x - cx) / 42f
        val dy = abs(y - cy) / 42f
        val box = max(dx, dy)
        val edge = abs(box - 1f)
        val glow = exp(-edge * edge * 28f)
        val core = if (edge < 0.06f) 1f else 0f
        val bg = mix(0xFF0A0B12.toInt(), 0xFF16131E.toInt(), y / (THUMB_SIZE - 1f))
        val amber = 0xFFFFB400.toInt()
        val hot = 0xFFFFF2B2.toInt()
        val c1 = mix(bg, amber, glow)
        pixels[idx(x, y)] = mix(c1, hot, core * 0.85f)
    }
}

private fun renderMbLooks2Strip(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val split = fx - fy * 0.35f
        val redSide = 0xFFE63946.toInt()
        val cyanSide = 0xFF2EC4B6.toInt()
        val t = ((split - 0.15f) / 0.35f).coerceIn(0f, 1f)
        val base = mix(redSide, cyanSide, t)
        val shade = 0.55f + 0.45f * sin(fy * 3.14159f)
        pixels[idx(x, y)] = mix(0xFF121619.toInt(), base, shade)
    }
}

private fun renderMbLooksMojoII(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - 0.5f
        val dy = fy - 0.5f
        val d = sqrt(dx * dx + dy * dy)
        val warm = (1f - (d / 0.45f).coerceIn(0f, 1f))
        val coolShadow = mix(0xFF0C1E2E.toInt(), 0xFF1A425E.toInt(), fy)
        val warmMid = mix(0xFFDF8B4C.toInt(), 0xFFF7C588.toInt(), fx)
        pixels[idx(x, y)] = mix(coolShadow, warmMid, warm * 0.9f)
    }
}

private fun renderMbLooksWarmCool(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val warm = mix(0xFFFF8C42.toInt(), 0xFFFFD166.toInt(), fy)
        val cool = mix(0xFF1D4E89.toInt(), 0xFF5BC0EB.toInt(), fy)
        val t = ((fx - 0.42f) / 0.16f).coerceIn(0f, 1f)
        pixels[idx(x, y)] = mix(warm, cool, t)
    }
}

private fun renderMbLooksAutoShoulder(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = 1f - y / (THUMB_SIZE - 1f)
        val curve = (1f - exp(-fx * 3.2f)) / (1f - exp(-3.2f))
        val dist = abs(fy - curve)
        val line = (1f - (dist / 0.035f).coerceIn(0f, 1f))
        val bg = mix(0xFF10131C.toInt(), 0xFF1D2230.toInt(), fx)
        pixels[idx(x, y)] = mix(bg, 0xFFFFD275.toInt(), line)
    }
}

private fun renderMbLooksNegBleach(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val lum = 0.5f + 0.5f * sin(fx * 5f + fy * 3f)
        val highContrast = ((lum - 0.5f) * 2.2f + 0.5f).coerceIn(0f, 1f)
        val silver = mix(0xFF0E1014.toInt(), 0xFFD9DEE6.toInt(), highContrast)
        val mutedTint = mix(0xFF2B2D35.toInt(), 0xFFC2B8A3.toInt(), highContrast)
        pixels[idx(x, y)] = mix(silver, mutedTint, 0.35f)
    }
}

private fun renderMbLooksSpotExposure(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x / (THUMB_SIZE - 1f) - 0.5f
        val dy = y / (THUMB_SIZE - 1f) - 0.5f
        val d = sqrt(dx * dx * 0.8f + dy * dy * 1.2f)
        val spot = (1f - ((d - 0.12f) / 0.34f).coerceIn(0f, 1f))
        pixels[idx(x, y)] = mix(0xFF0E1118.toInt(), 0xFFFFE5B4.toInt(), spot * spot)
    }
}

private fun renderMbLooksRangedSat(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val band = when {
            fy < 0.33f -> mix(0xFF141824.toInt(), 0xFF2D7DD2.toInt(), fx)
            fy < 0.66f -> mix(0xFF555B66.toInt(), 0xFF9EA5B0.toInt(), fx)
            else -> mix(0xFFD9A441.toInt(), 0xFFFF595E.toInt(), fx)
        }
        pixels[idx(x, y)] = band
    }
}

private fun renderTcShine(pixels: IntArray) {
    val sx = 0.38f
    val sy = 0.35f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val dx = fx - sx
        val dy = fy - sy
        val dist = sqrt(dx * dx + dy * dy)
        val ang = atan2(dy, dx)
        val ray = (0.5f + 0.5f * sin(ang * 14f)) * (0.55f + 0.45f * cos(ang * 7f))
        val falloff = exp(-dist * 2.4f)
        val glow = (ray * falloff * 1.25f + exp(-dist * 7f)).coerceIn(0f, 1f)
        val bg = 0xFF0A0D18.toInt()
        val gold = 0xFFFFAE38.toInt()
        val white = 0xFFFFF8E8.toInt()
        val c1 = mix(bg, gold, glow)
        pixels[idx(x, y)] = mix(c1, white, (glow - 0.55f).coerceIn(0f, 1f) * 2.2f)
    }
}

private fun renderTcStarglow(pixels: IntArray) {
    val cx = 0.5f
    val cy = 0.5f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x / (THUMB_SIZE - 1f) - cx
        val dy = y / (THUMB_SIZE - 1f) - cy
        val d = sqrt(dx * dx + dy * dy)
        val axis = exp(-abs(dx) * 28f) * exp(-abs(dy) * 3f) + exp(-abs(dy) * 28f) * exp(-abs(dx) * 3f)
        val d1 = (dx + dy) * 0.7071f
        val d2 = (dx - dy) * 0.7071f
        val diag = exp(-abs(d1) * 32f) * exp(-abs(d2) * 4f) + exp(-abs(d2) * 32f) * exp(-abs(d1) * 4f)
        val core = exp(-d * 10f)
        val star = (axis + diag * 0.8f + core).coerceIn(0f, 1f)
        val bg = 0xFF090A14.toInt()
        val cyan = 0xFF4CC9F0.toInt()
        val warm = 0xFFFFD166.toInt()
        val c1 = mix(bg, mix(cyan, warm, core), star)
        pixels[idx(x, y)] = mix(c1, 0xFFFFFFFF.toInt(), (star - 0.65f).coerceIn(0f, 1f) * 2.5f)
    }
}

private fun renderBccFastFilmGlow(pixels: IntArray) {
    val cx = 0.5f
    val cy = 0.45f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x / (THUMB_SIZE - 1f) - cx
        val dy = y / (THUMB_SIZE - 1f) - cy
        val d = sqrt(dx * dx + dy * dy)
        val bloom = exp(-d * d * 12f)
        val core = exp(-d * d * 55f)
        val bg = mix(0xFF0E0B12.toInt(), 0xFF231820.toInt(), y / (THUMB_SIZE - 1f))
        val warm = 0xFFFF9E44.toInt()
        val hot = 0xFFFFF1D0.toInt()
        val c1 = mix(bg, warm, bloom)
        pixels[idx(x, y)] = mix(c1, hot, core)
    }
}

private fun renderBccDamagedTv(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val band = if ((y / 14) % 5 == 2) 0.12f else 0f
        val scan = if (y % 4 < 2) 0.7f else 1f
        val barX = (fx + band - 0.5f)
        val r = if (abs(barX - 0.04f) < 0.18f) 230 else 30
        val g = if (abs(barX) < 0.18f) 225 else 35
        val b = if (abs(barX + 0.04f) < 0.18f) 245 else 48
        val staticNoise = (((sin(x * 12.9898f + y * 78.233f) * 43758.5f) % 1f) * 25f).toInt()
        val ri = ((r * scan).toInt() + staticNoise).coerceIn(0, 255)
        val gi = ((g * scan).toInt() + staticNoise).coerceIn(0, 255)
        val bi = ((b * scan).toInt() + staticNoise).coerceIn(0, 255)
        pixels[idx(x, y)] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }
}

private fun renderBccChromaFan(pixels: IntArray) {
    val cx = 0.65f
    val cy = 0.35f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x / (THUMB_SIZE - 1f) - cx
        val dy = y / (THUMB_SIZE - 1f) - cy
        val r = sqrt(dx * dx + dy * dy)
        val ang = atan2(dy, dx)
        val fan = ((0.5f + 0.5f * cos(ang * 10f)) * exp(-abs(r - 0.28f) * 14f)).coerceIn(0f, 1f)
        val hoop = exp(-abs(r - 0.42f) * 28f)
        val bg = 0xFF0A0914.toInt()
        val c1 = mix(bg, 0xFFDF4FB7.toInt(), fan)
        pixels[idx(x, y)] = mix(c1, 0xFF4CC9F0.toInt(), hoop * 0.85f)
    }
}

private fun renderBccLightLeaks(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f)
        val fy = y / (THUMB_SIZE - 1f)
        val d1 = sqrt((fx - 0.2f) * (fx - 0.2f) + (fy - 0.4f) * (fy - 0.4f))
        val d2 = sqrt((fx - 0.75f) * (fx - 0.75f) + (fy - 0.65f) * (fy - 0.65f))
        val w1 = exp(-d1 * d1 * 6f)
        val w2 = exp(-d2 * d2 * 8f)
        val bg = 0xFF120C14.toInt()
        val c1 = mix(bg, 0xFFFF6B2B.toInt(), w1)
        pixels[idx(x, y)] = mix(c1, 0xFFFFD166.toInt(), w2 * 0.85f)
    }
}

private fun renderAeFractalNoise(pixels: IntArray) {
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val fx = x / (THUMB_SIZE - 1f) * 6f
        val fy = y / (THUMB_SIZE - 1f) * 6f
        val v1 = sin(fx + cos(fy * 1.3f)) * 0.5f + 0.5f
        val v2 = sin(fx * 2.1f - sin(fy * 2.4f)) * 0.5f + 0.5f
        val v = (v1 * 0.65f + v2 * 0.35f).coerceIn(0f, 1f)
        pixels[idx(x, y)] = mix(0xFF10141C.toInt(), 0xFFE6ECF5.toInt(), v)
    }
}

private fun renderAeLiquify(pixels: IntArray) {
    val cx = 0.5f
    val cy = 0.5f
    for (y in 0 until THUMB_SIZE) for (x in 0 until THUMB_SIZE) {
        val dx = x / (THUMB_SIZE - 1f) - cx
        val dy = y / (THUMB_SIZE - 1f) - cy
        val r = sqrt(dx * dx + dy * dy)
        val ang = atan2(dy, dx) + exp(-r * 4.5f) * 2.8f
        val sx = cos(ang) * r
        val sy = sin(ang) * r
        val gx = floor((sx + 0.5f) * 6f).toInt() and 1
        val gy = floor((sy + 0.5f) * 6f).toInt() and 1
        val bg = 0xFF15192B.toInt()
        val fg = 0xFF64DFDF.toInt()
        pixels[idx(x, y)] = if ((gx xor gy) == 0) fg else bg
    }
}
