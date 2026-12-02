package app.absentmotion.audio

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

enum class SfxCategory(val title: String) {
    Phonk("Phonk Edits"),
    Shake("Shake & Transitions"),
    Transitions("Transitions & Whooshes"),
    Impacts("Bass Drops & Hard Impacts"),
    Risers("Risers, Glitches & Tape FX"),
    Meme("Pop, Camera & Viral Meme SFX"),
}

enum class Sfx(val category: SfxCategory, val displayName: String) {
    FAST_WHOOSH(SfxCategory.Transitions, "Fast Whoosh"),
    DEEP_CINEMATIC_WHOOSH(SfxCategory.Transitions, "Deep Cinematic Whoosh"),
    WHIP_PAN_SWISH(SfxCategory.Transitions, "Whip Pan / Swish"),
    REVERSE_WHOOSH_SUCTION(SfxCategory.Transitions, "Reverse Whoosh / Suction"),
    AIR_SWEEP_WIND_RUSH(SfxCategory.Transitions, "Air Sweep / Wind Rush"),

    VINE_BOOM(SfxCategory.Impacts, "Vine Boom"),
    SUB_BASS_DROP_808(SfxCategory.Impacts, "808 Sub Bass Drop"),
    CINEMATIC_BRAAAM(SfxCategory.Impacts, "Cinematic Braaam"),
    HARD_PUNCH_HIT(SfxCategory.Impacts, "Hard Punch Hit"),
    ANIME_SWORD_SLASH(SfxCategory.Impacts, "Anime Sword Slash"),

    TENSION_RISER(SfxCategory.Risers, "Tension Riser"),
    REVERSE_CYMBAL(SfxCategory.Risers, "Reverse Cymbal"),
    TAPE_STOP_VINYL_SLOWDOWN(SfxCategory.Risers, "Tape Stop / Vinyl Slowdown"),
    DIGITAL_GLITCH_BURST(SfxCategory.Risers, "Digital Glitch Burst"),
    ELECTRIC_ZAP(SfxCategory.Risers, "Electric Zap"),
    HEARTBEAT_THUMP(SfxCategory.Risers, "Heartbeat Thump"),

    BUBBLE_POP(SfxCategory.Meme, "Bubble Pop"),
    CRISP_UI_CLICK(SfxCategory.Meme, "Crisp UI Click"),
    CAMERA_SHUTTER_FLASH(SfxCategory.Meme, "Camera Shutter Flash"),
    DING_BELL(SfxCategory.Meme, "Ding / Bell"),
    CASH_REGISTER(SfxCategory.Meme, "Cash Register"),
    RECORD_SCRATCH(SfxCategory.Meme, "Record Scratch"),

    PHONK_808_COWBELL(SfxCategory.Phonk, "Phonk 808 Cowbell"),
    DISTORTED_808_HARD_HIT(SfxCategory.Phonk, "Distorted 808 Hard Hit"),
    GUN_COCK_RELOAD(SfxCategory.Phonk, "Gun Cock & Reload"),
    GUNSHOT_PUNCH(SfxCategory.Phonk, "Gunshot Punch"),
    KATANA_SLASH(SfxCategory.Phonk, "Katana Slash"),
    TIRE_DRIFT_SCREECH(SfxCategory.Phonk, "Tire Drift Screech"),
    DEEP_SUB_DROP(SfxCategory.Phonk, "Deep Sub Drop"),

    HEAVY_BEAT_IMPACT(SfxCategory.Shake, "Heavy Beat Impact"),
    REVERSE_RISER(SfxCategory.Shake, "Reverse Riser"),
    WHIP_SWISH(SfxCategory.Shake, "Whip Swish"),
    HARD_GLITCH_STUTTER(SfxCategory.Shake, "Hard Glitch Stutter"),
    FLASH_SNAP_HIT(SfxCategory.Shake, "Flash Snap Hit"),
}

object BuiltInSfxLibrary {
    const val SAMPLE_RATE = 44100
    const val CACHE_DIR = "sfx_cache"

    fun cacheDir(context: Context): File = File(context.filesDir, CACHE_DIR).apply { mkdirs() }

    fun file(context: Context, sfx: Sfx): File {
        val dir = cacheDir(context)
        val safe = sfx.name.lowercase()
        val out = File(dir, "$safe.wav")
        if (!out.exists() || out.length() < 44) synthesize(sfx, out)
        return out
    }

    fun all(): List<Sfx> = Sfx.entries

    fun byCategory(category: SfxCategory): List<Sfx> = Sfx.entries.filter { it.category == category }

    private fun synthesize(sfx: Sfx, out: File) {
        val samples = generate(sfx)
        writeWav(out, samples, SAMPLE_RATE)
    }

    private fun generate(sfx: Sfx): ShortArray = when (sfx) {
        Sfx.FAST_WHOOSH -> whoosh(0.35f, 1800f, 220f, 0.7f)
        Sfx.DEEP_CINEMATIC_WHOOSH -> whoosh(0.9f, 900f, 80f, 0.9f)
        Sfx.WHIP_PAN_SWISH -> whoosh(0.28f, 2600f, 400f, 0.6f)
        Sfx.REVERSE_WHOOSH_SUCTION -> whooshReverse(0.6f, 220f, 2000f, 0.8f)
        Sfx.AIR_SWEEP_WIND_RUSH -> wind(0.8f, 0.5f)

        Sfx.VINE_BOOM -> boom(55f, 0.9f, 0.7f)
        Sfx.SUB_BASS_DROP_808 -> boom(45f, 1.1f, 0.9f)
        Sfx.CINEMATIC_BRAAAM -> braaam(1.2f)
        Sfx.HARD_PUNCH_HIT -> impact(0.18f, 120f)
        Sfx.ANIME_SWORD_SLASH -> slash(0.4f)

        Sfx.TENSION_RISER -> riser(2.0f, 120f, 1800f)
        Sfx.REVERSE_CYMBAL -> reverseCymbal(0.9f)
        Sfx.TAPE_STOP_VINYL_SLOWDOWN -> tapeStop(1.0f)
        Sfx.DIGITAL_GLITCH_BURST -> glitch(0.35f)
        Sfx.ELECTRIC_ZAP -> zap(0.3f)
        Sfx.HEARTBEAT_THUMP -> heartbeat(1.0f)

        Sfx.BUBBLE_POP -> pop(0.12f, 880f)
        Sfx.CRISP_UI_CLICK -> click(0.06f)
        Sfx.CAMERA_SHUTTER_FLASH -> shutter(0.25f)
        Sfx.DING_BELL -> bell(0.6f, 1046f)
        Sfx.CASH_REGISTER -> cash(0.4f)
        Sfx.RECORD_SCRATCH -> scratch(0.5f)

        Sfx.PHONK_808_COWBELL -> phonkCowbell(0.32f)
        Sfx.DISTORTED_808_HARD_HIT -> distorted808(0.65f)
        Sfx.GUN_COCK_RELOAD -> gunCock(0.42f)
        Sfx.GUNSHOT_PUNCH -> gunshotPunch(0.38f)
        Sfx.KATANA_SLASH -> katanaSlash(0.36f)
        Sfx.TIRE_DRIFT_SCREECH -> tireDrift(0.75f)
        Sfx.DEEP_SUB_DROP -> deepSubDrop(1.1f)

        Sfx.HEAVY_BEAT_IMPACT -> heavyBeatImpact(0.45f)
        Sfx.REVERSE_RISER -> whooshReverse(0.85f, 160f, 2200f, 0.85f)
        Sfx.WHIP_SWISH -> whoosh(0.22f, 3200f, 280f, 0.8f)
        Sfx.HARD_GLITCH_STUTTER -> glitchStutter(0.36f)
        Sfx.FLASH_SNAP_HIT -> flashSnapHit(0.24f)
    }

    // ---- synthesis helpers ----

    private fun whoosh(dur: Float, startHz: Float, endHz: Float, amp: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (sin(PI * t)).toFloat().coerceAtLeast(0f) * amp
            val hz = startHz + (endHz - startHz) * t
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val noise = (Math.random() * 2 - 1).toFloat() * 0.35f
            val tone = sin(phase).toFloat() * 0.65f
            out[i] = ( (tone + noise) * env * 32767f ).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun whooshReverse(dur: Float, startHz: Float, endHz: Float, amp: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (sin(PI * t)).toFloat().coerceAtLeast(0f) * amp
            val hz = startHz + (endHz - startHz) * (1f - t)
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val noise = (Math.random() * 2 - 1).toFloat() * 0.3f
            out[i] = ( (sin(phase).toFloat() * 0.7f + noise) * env * 32767f ).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun wind(dur: Float, amp: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var lp = 0f
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (sin(PI * t)).toFloat().coerceAtLeast(0f) * amp
            val noise = (Math.random() * 2 - 1).toFloat()
            lp += (noise - lp) * 0.05f
            out[i] = (lp * env * 32767f * 1.5f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun boom(hz: Float, dur: Float, amp: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-4.0 * t).toFloat() * amp
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val sub = sin(phase).toFloat()
            val click = if (i < SAMPLE_RATE * 0.01) (Math.random() * 2 - 1).toFloat() * 0.4f else 0f
            out[i] = ((sub + click) * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun braaam(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var p1 = 0.0; var p2 = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (if (t < 0.1f) t / 0.1f else exp(-1.5 * (t - 0.1))).toFloat() * 0.9f
            val hz = 55f + 5f * t
            p1 += 2.0 * PI * hz / SAMPLE_RATE
            p2 += 2.0 * PI * (hz * 2) / SAMPLE_RATE
            val v = (sin(p1) * 0.6f + sin(p2) * 0.3f + (Math.random() * 2 - 1).toFloat() * 0.1f)
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun impact(dur: Float, hz: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-18.0 * t).toFloat() * 0.9f
            phase += 2.0 * PI * (hz + 200f * t) / SAMPLE_RATE
            val v = sin(phase).toFloat() + (Math.random() * 2 - 1).toFloat() * 0.25f
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun slash(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-8.0 * t).toFloat() * 0.8f
            val noise = (Math.random() * 2 - 1).toFloat()
            out[i] = (noise * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun riser(dur: Float, startHz: Float, endHz: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (0.2f + 0.8f * t) * 0.7f
            val hz = startHz + (endHz - startHz) * t * t
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val v = sin(phase).toFloat() * 0.5f + (Math.random() * 2 - 1).toFloat() * 0.15f
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun reverseCymbal(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var lp = 0f
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = t * 0.8f
            val noise = (Math.random() * 2 - 1).toFloat()
            lp += (noise - lp) * 0.15f
            out[i] = (lp * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun tapeStop(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        var hz = 440f
        for (i in 0 until n) {
            val t = i / n.toFloat()
            hz *= 0.9996f
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val env = (1f - t * 0.3f) * 0.7f
            out[i] = (sin(phase).toFloat() * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun glitch(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var i = 0
        while (i < n) {
            val burst = min( (Math.random() * 0.02 * SAMPLE_RATE).toInt() + 100, n - i)
            for (j in 0 until burst) {
                out[i + j] = ((Math.random() * 2 - 1) * 32767 * 0.9).toInt().toShort()
            }
            i += burst + (Math.random() * 0.03 * SAMPLE_RATE).toInt() + 200
        }
        return out
    }

    private fun zap(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-12.0 * t).toFloat() * 0.9f
            val hz = 1800f - 1500f * t
            phase += 2.0 * PI * hz / SAMPLE_RATE
            out[i] = (sin(phase).toFloat() * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun heartbeat(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        val thumps = listOf(0.0f, 0.25f)
        for (th in thumps) {
            val start = (th * SAMPLE_RATE).toInt()
            val len = (0.12 * SAMPLE_RATE).toInt()
            for (k in 0 until len) {
                val idx = start + k
                if (idx >= n) break
                val t = k / len.toFloat()
                val env = exp(-10.0 * t).toFloat() * 0.9f
                val phase = 2.0 * PI * 60.0 * (start + k) / SAMPLE_RATE
                out[idx] = ((out[idx] / 32767f + sin(phase).toFloat() * env) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return out
    }

    private fun pop(dur: Float, hz: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-20.0 * t).toFloat() * 0.8f
            val h = hz * (1f - 0.5f * t)
            phase += 2.0 * PI * h / SAMPLE_RATE
            out[i] = (sin(phase).toFloat() * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun click(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-40.0 * t).toFloat() * 0.7f
            out[i] = ((Math.random() * 2 - 1).toFloat() * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun shutter(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (if (t < 0.05f) t / 0.05f else exp(-15.0 * (t - 0.05))).toFloat() * 0.8f
            val noise = (Math.random() * 2 - 1).toFloat()
            out[i] = (noise * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun bell(dur: Float, hz: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var p1 = 0.0; var p2 = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-3.0 * t).toFloat() * 0.8f
            p1 += 2.0 * PI * hz / SAMPLE_RATE
            p2 += 2.0 * PI * (hz * 2.76) / SAMPLE_RATE
            val v = (sin(p1) * 0.7f + sin(p2) * 0.3f)
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun cash(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        val notes = listOf(1318f, 1568f, 2093f)
        var idx = 0
        for (note in notes) {
            val start = idx
            val len = n / notes.size
            var phase = 0.0
            for (k in 0 until len) {
                val i = start + k
                if (i >= n) break
                val t = k / len.toFloat()
                val env = exp(-6.0 * t).toFloat() * 0.6f
                phase += 2.0 * PI * note / SAMPLE_RATE
                out[i] = (sin(phase).toFloat() * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
            idx += len
        }
        return out
    }

    private fun scratch(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var pos = 0f
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (if (t < 0.1f) t / 0.1f else 1f - (t - 0.1f) / 0.9f).coerceIn(0f, 1f) * 0.8f
            pos += (0.5f + 8f * t) / SAMPLE_RATE
            val phase = (pos * 2 * PI).toFloat()
            val v = sin(phase) * 0.5f + (Math.random() * 2 - 1).toFloat() * 0.5f
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun phonkCowbell(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var p1 = 0.0
        var p2 = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = exp(-14.0 * t).toFloat() * 0.9f
            p1 += 2.0 * PI * 540.0 / SAMPLE_RATE
            p2 += 2.0 * PI * 800.0 / SAMPLE_RATE
            val sq1 = if (sin(p1) >= 0.0) 1.0 else -1.0
            val sq2 = if (sin(p2) >= 0.0) 1.0 else -1.0
            val v = tanh((sq1 * 0.55 + sq2 * 0.45) * 1.6).toFloat()
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun distorted808(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val hz = 42.0 + 110.0 * exp(-28.0 * t)
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val env = exp(-4.8 * t).toFloat() * 0.95f
            val drive = tanh(sin(phase) * 3.4).toFloat()
            val transient = if (t < 0.012f) (Math.random() * 2 - 1).toFloat() * (1f - t / 0.012f) * 0.5f else 0f
            out[i] = ((drive + transient) * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun gunCock(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        val clicks = listOf(0.0f to 2200.0, 0.14f to 3100.0, 0.25f to 1650.0)
        for ((offset, freq) in clicks) {
            val start = (offset * SAMPLE_RATE).toInt()
            val len = (0.06 * SAMPLE_RATE).toInt()
            var p = 0.0
            for (k in 0 until len) {
                val idx = start + k
                if (idx >= n) break
                val t = k / len.toFloat()
                val env = exp(-28.0 * t).toFloat() * 0.85f
                p += 2.0 * PI * freq / SAMPLE_RATE
                val v = (sin(p).toFloat() * 0.45f + (Math.random() * 2 - 1).toFloat() * 0.55f) * env
                val mixed = (out[idx] / 32767f + v).coerceIn(-1f, 1f)
                out[idx] = (mixed * 32767f).toInt().toShort()
            }
        }
        return out
    }

    private fun gunshotPunch(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val hz = 65.0 + 380.0 * exp(-35.0 * t)
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val body = sin(phase).toFloat() * exp(-12.0 * t).toFloat()
            val crack = (Math.random() * 2 - 1).toFloat() * exp(-22.0 * t).toFloat()
            val v = tanh((body * 0.8 + crack * 1.1) * 1.8).toFloat() * 0.95f
            out[i] = (v * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun katanaSlash(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var p1 = 0.0
        var p2 = 0.0
        var hp = 0f
        var prev = 0f
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = (if (t < 0.03f) t / 0.03f else exp(-10.0 * (t - 0.03))).toFloat() * 0.85f
            val f1 = 2800.0 - 1600.0 * t
            p1 += 2.0 * PI * f1 / SAMPLE_RATE
            p2 += 2.0 * PI * (f1 * 1.49) / SAMPLE_RATE
            val noise = (Math.random() * 2 - 1).toFloat()
            hp = 0.85f * (hp + noise - prev)
            prev = noise
            val ring = (sin(p1) * 0.35 + sin(p2) * 0.25).toFloat()
            out[i] = ((ring + hp * 0.55f) * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun tireDrift(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val env = sin(PI * t).toFloat().coerceAtLeast(0f) * 0.75f
            val hz = 1350.0 + 260.0 * sin(2.0 * PI * 9.0 * t)
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val screech = tanh(sin(phase) * 2.2).toFloat() * 0.65f
            val grit = (Math.random() * 2 - 1).toFloat() * 0.25f
            out[i] = ((screech + grit) * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun deepSubDrop(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val hz = 95.0 * exp(-2.1 * t) + 26.0
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val env = (if (t < 0.015f) t / 0.015f else exp(-2.4 * (t - 0.015))).toFloat() * 0.95f
            out[i] = (sin(phase).toFloat() * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun heavyBeatImpact(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            val hz = 48.0 + 180.0 * exp(-32.0 * t)
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val env = exp(-7.5 * t).toFloat() * 0.95f
            val punch = tanh(sin(phase) * 2.4).toFloat()
            val snap = (Math.random() * 2 - 1).toFloat() * exp(-40.0 * t).toFloat() * 0.45f
            out[i] = ((punch + snap) * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun glitchStutter(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        val sliceLen = (SAMPLE_RATE * 0.032).toInt().coerceAtLeast(1)
        var phase = 0.0
        for (i in 0 until n) {
            val sliceIdx = i / sliceLen
            val gate = if (sliceIdx % 2 == 0) 1f else 0.12f
            val hz = 180.0 + ((sliceIdx * 317) % 900)
            phase += 2.0 * PI * hz / SAMPLE_RATE
            val v = (if (sin(phase) >= 0.0) 0.6f else -0.6f) + (Math.random() * 2 - 1).toFloat() * 0.3f
            out[i] = (v * gate * 0.8f * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun flashSnapHit(dur: Float): ShortArray {
        val n = (SAMPLE_RATE * dur).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i / n.toFloat()
            phase += 2.0 * PI * (1200.0 - 900.0 * t) / SAMPLE_RATE
            val env = exp(-22.0 * t).toFloat() * 0.9f
            val v = sin(phase).toFloat() * 0.45f + (Math.random() * 2 - 1).toFloat() * 0.55f
            out[i] = (v * env * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun writeWav(file: File, samples: ShortArray, rate: Int) {
        FileOutputStream(file).use { fos ->
            val byteRate = rate * 2
            val dataLen = samples.size * 2
            val totalLen = 36 + dataLen
            fos.write("RIFF".toByteArray())
            writeInt(fos, totalLen)
            fos.write("WAVE".toByteArray())
            fos.write("fmt ".toByteArray())
            writeInt(fos, 16)
            writeShort(fos, 1)
            writeShort(fos, 1)
            writeInt(fos, rate)
            writeInt(fos, byteRate)
            writeShort(fos, 2)
            writeShort(fos, 16)
            fos.write("data".toByteArray())
            writeInt(fos, dataLen)
            val buf = ByteArray(2)
            for (s in samples) {
                buf[0] = (s.toInt() and 0xFF).toByte()
                buf[1] = (s.toInt() shr 8 and 0xFF).toByte()
                fos.write(buf)
            }
        }
    }

    private fun writeInt(fos: FileOutputStream, v: Int) {
        fos.write(v and 0xFF)
        fos.write(v shr 8 and 0xFF)
        fos.write(v shr 16 and 0xFF)
        fos.write(v shr 24 and 0xFF)
    }

    private fun writeShort(fos: FileOutputStream, v: Int) {
        fos.write(v and 0xFF)
        fos.write(v shr 8 and 0xFF)
    }
}
