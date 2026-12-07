package tv.smartchannel

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Santa mode's sounds, all made up in code (nothing downloaded or recorded): sleigh bells jingling as the sleigh flies
 * over, moving from one speaker to the other as it crosses; a trumpet fanfare for the angels, with drums, a cymbal and
 * an "aah" choir; and church bells for the golden bells. They play at the TV's media volume, so mute and the
 * volume buttons apply to them too.
 */
class FestiveSound {
    @Volatile private var closed = false

    /** Gets the sounds ready (made once per run of the app, in the background; it takes a moment). */
    fun prepare() {
        if (bellsMade == null || fanfareMade == null) thread(name = "festive-sound", isDaemon = true) { runCatching { make() } }
    }

    /** Sleigh bells for one flyover ([BELLS_SECONDS] long), travelling left to right if [rightwards]. */
    fun bells(rightwards: Boolean) {
        val mono = bellsMade ?: return
        play(2, BELLS_VOLUME) {
            val n = mono.size
            ShortArray(n * 2).also { out ->
                for (i in 0 until n) {
                    // the sleigh is on screen for roughly the middle 70% of the flyover: the sound follows it across
                    val along = ((i.toFloat() / n - 0.12f) / 0.76f).coerceIn(0f, 1f)
                    val pan = 0.15f + 0.7f * (if (rightwards) along else 1f - along)
                    out[2 * i] = toShort(mono[i] * cos(pan * PI.toFloat() / 2) * 1.15f)
                    out[2 * i + 1] = toShort(mono[i] * sin(pan * PI.toFloat() / 2) * 1.15f)
                }
            }
        }
    }

    /** The angels' fanfare. */
    fun fanfare() {
        val mono = fanfareMade ?: return
        play(1, FANFARE_VOLUME) { ShortArray(mono.size) { toShort(mono[it]) } }
    }

    /** The golden bells: four bells, each ringing once, highest first, [CHIME_GAP] s apart. */
    fun chimes() {
        val mono = chimesMade ?: return
        play(1, CHIMES_VOLUME) { ShortArray(mono.size) { toShort(mono[it]) } }
    }

    /** Stops anything playing; nothing more will play. */
    fun close() { closed = true }

    /** Stops whatever is playing now (the next pop-up has started); sounds asked for after this play as usual. */
    fun hush() { turn++ }

    @Volatile private var turn = 0

    private fun play(channels: Int, volume: Float, samples: () -> ShortArray) {
        if (closed) return
        val mine = turn
        thread(name = "festive-play", isDaemon = true) {
            runCatching {
                val data = samples()
                val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                val least = AudioTrack.getMinBufferSize(RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(mask).build())
                    .setBufferSizeInBytes(max(least, RATE / 5 * 2 * channels))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                try {
                    track.setVolume(volume)
                    track.play()
                    var i = 0
                    while (i < data.size && !closed && turn == mine) {
                        val wrote = track.write(data, i, min(4096, data.size - i))
                        if (wrote <= 0) break
                        i += wrote
                    }
                    if (closed || turn != mine) { track.pause(); track.flush() }
                    else { track.stop(); Thread.sleep(400) }          // stop() lets what's queued play out first
                } finally { track.release() }
            }
        }
    }

    companion object {
        const val RATE = 32000
        const val BELLS_SECONDS = 10f             // as long as a flyover
        const val CHIME_START = 0.1f              // the first strike, this far into the peal
        const val CHIME_GAP = 0.6f                // seconds between strikes
        const val CHIME_STRIKES = 4               // each bell rings once
        private const val BELLS_VOLUME = 0.5f
        private const val FANFARE_VOLUME = 0.7f
        private const val CHIMES_VOLUME = 0.55f

        @Volatile private var bellsMade: FloatArray? = null
        @Volatile private var fanfareMade: FloatArray? = null
        @Volatile private var chimesMade: FloatArray? = null

        @Synchronized private fun make() {
            if (bellsMade == null) bellsMade = makeBells(BELLS_SECONDS)
            if (fanfareMade == null) fanfareMade = makeFanfare()
            if (chimesMade == null) chimesMade = makeChimes()
        }

        private fun toShort(v: Float) = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

        // a sine wave looked up from a table (quick), phase in cycles
        private const val TABLE = 4096
        private const val MASK = TABLE - 1
        private val SINE = FloatArray(TABLE) { sin(2.0 * PI * it / TABLE).toFloat() }
        private fun osc(phase: Float): Float = SINE[(phase * TABLE).toInt() and MASK]

        // ---------- sleigh bells ----------

        private val BELL_PARTIALS = floatArrayOf(1f, 1.58f, 2.31f, 3.07f)   // a jingle bell's clangy, out-of-tune overtones

        /** Jingling sleigh bells, [seconds] long, shaken in time, quiet at the ends and loudest in the middle as they pass. */
        fun makeBells(seconds: Float): FloatArray {
            val out = FloatArray((seconds * RATE).toInt())
            val r = Random(11)
            val pitches = FloatArray(9) { 2400f + r.nextFloat() * 2600f }   // a strap of little bells, each its own pitch
            val beat = 60f / 140f
            var t = 0.1f; var k = 0
            while (t < seconds - 0.25f) {
                val accent = when { k % 4 == 0 -> 1f; k % 2 == 0 -> 0.75f; else -> 0.5f }
                val spread = 0.025f + r.nextFloat() * 0.035f               // one shake: several bells in quick succession
                repeat(6 + r.nextInt(6)) { ring(out, t + r.nextFloat() * spread, pitches[r.nextInt(pitches.size)], accent * (0.4f + 0.6f * r.nextFloat()), r) }
                t += beat / 2; k++
            }
            val n = out.size
            for (i in 0 until n) {
                val p = i.toFloat() / n
                val fade = (min(p, 1f - p) / 0.06f).coerceAtMost(1f)
                out[i] *= fade * (0.3f + 0.7f * sin(PI.toFloat() * p))
            }
            normalise(out, 0.85f)
            return out
        }

        private fun ring(out: FloatArray, at: Float, pitch: Float, amp: Float, r: Random) {
            val start = (at * RATE).toInt()
            if (start >= out.size) return
            val len = min((0.18f * RATE).toInt(), out.size - start)
            for ((j, ratio) in BELL_PARTIALS.withIndex()) {
                val f = pitch * ratio
                if (f > RATE * 0.45f) continue
                val inc = f / RATE
                var ph = r.nextFloat()
                val mul = exp(-1f / ((0.06f / (1f + j * 0.8f)) * RATE))   // higher overtones die away faster
                var env = amp / (1f + j * 0.7f)
                for (i in 0 until len) {
                    out[start + i] += env * osc(ph)
                    ph += inc; if (ph >= 1f) ph -= 1f
                    env *= mul
                }
            }
            // the tiny metallic click of the strike
            val click = min((0.003f * RATE).toInt(), out.size - start)
            for (i in 0 until click) out[start + i] += (r.nextFloat() * 2f - 1f) * amp * 0.3f * (1f - i.toFloat() / click)
        }

        // ---------- the golden bells' peal ----------

        // a church bell's tones, as multiples of the note you hear (hum, prime, tierce, quint, nominal, superquint,
        // octave), how loud each is, and how many seconds each takes to ring away
        private val BELL_TONES = floatArrayOf(0.25f, 0.5f, 0.6f, 0.75f, 1f, 1.5f, 2f)
        private val BELL_LOUD = floatArrayOf(0.3f, 0.45f, 0.4f, 0.2f, 0.8f, 0.3f, 0.15f)
        private val BELL_RING = floatArrayOf(2.5f, 2f, 1.5f, 1.2f, 1.1f, 0.6f, 0.4f)

        /** Four bells (G, E, C, low G), each ringing once, in a big echoey hall. */
        fun makeChimes(): FloatArray {
            val out = FloatArray(((CHIME_START + CHIME_GAP * CHIME_STRIKES + 3f) * RATE).toInt())
            val notes = floatArrayOf(783.99f, 659.26f, 523.25f, 392.00f)
            val r = Random(3)
            for (k in 0 until CHIME_STRIKES) bell(out, CHIME_START + k * CHIME_GAP, notes[k % 4], 0.8f, r)
            reverb(out)
            normalise(out, 0.85f)
            return out
        }

        private fun bell(out: FloatArray, at: Float, f: Float, amp: Float, r: Random) {
            val start = (at * RATE).toInt()
            if (start >= out.size) return
            val n = min((3f * RATE).toInt(), out.size - start)
            for (j in BELL_TONES.indices) {
                val fq = f * BELL_TONES[j]
                if (fq > RATE * 0.45f) continue
                val inc = fq / RATE
                var ph = r.nextFloat()
                val mul = exp(-3f / (BELL_RING[j] * RATE))                 // down to about a twentieth over its ring time
                var env = amp * BELL_LOUD[j]
                for (i in 0 until n) {
                    out[start + i] += env * osc(ph)
                    ph += inc; if (ph >= 1f) ph -= 1f
                    env *= mul
                }
            }
            val click = min((0.006f * RATE).toInt(), out.size - start)       // the clapper's clink
            for (i in 0 until click) out[start + i] += (r.nextFloat() * 2f - 1f) * amp * 0.2f * (1f - i.toFloat() / click)
        }

        // ---------- the angels' fanfare ----------

        /** Three trumpets (two players each) in a short made-up fanfare, with drums, cymbal, an "aah" choir and a big hall. */
        fun makeFanfare(): FloatArray {
            val out = FloatArray((5.2f * RATE).toInt())
            val r = Random(5)
            // tun-tun-tun TAAA, ta-ta-ta TAAAAAA, in C
            val parts = arrayOf(
                floatArrayOf(392.00f, 392.00f, 392.00f, 523.25f, 659.26f, 587.33f, 659.26f, 783.99f),   // G4 G4 G4 C5 E5 D5 E5 G5
                floatArrayOf(329.63f, 329.63f, 329.63f, 392.00f, 523.25f, 493.88f, 523.25f, 659.26f),   // E4 E4 E4 G4 C5 B4 C5 E5
                floatArrayOf(261.63f, 261.63f, 261.63f, 329.63f, 392.00f, 392.00f, 392.00f, 523.25f))   // C4 C4 C4 E4 G4 G4 G4 C5
            val starts = floatArrayOf(0f, 0.15f, 0.30f, 0.45f, 1.05f, 1.27f, 1.49f, 1.71f)
            val lengths = floatArrayOf(0.12f, 0.12f, 0.12f, 0.52f, 0.17f, 0.17f, 0.17f, 1.5f)
            for ((v, notes) in parts.withIndex()) for (i in notes.indices) for (d in floatArrayOf(0.997f, 1.003f))
                brass(out, starts[i] + r.nextFloat() * 0.008f, lengths[i], notes[i] * d, if (v == 0) 0.32f else 0.24f)
            // the choir comes in under the long last note
            for (f in floatArrayOf(261.63f, 392.00f, 523.25f, 659.26f)) for (d in floatArrayOf(0.996f, 1.004f)) choir(out, 1.71f, 2.1f, f * d, 0.07f, r)
            // drums: thumps on the big notes, a roll under the last one ending on a big hit, and cymbal crashes
            timpani(out, 0.45f, 98f, 0.6f, r)
            timpani(out, 1.05f, 98f, 0.35f, r)
            var t = 1.71f
            while (t < 3.12f) { timpani(out, t, 65.4f, 0.18f + 0.3f * (t - 1.71f) / 1.4f, r); t += 0.055f }
            timpani(out, 3.21f, 65.4f, 0.9f, r)
            cymbal(out, 1.71f, 0.12f, r)
            cymbal(out, 3.21f, 0.1f, r)
            reverb(out)
            normalise(out, 0.85f)
            return out
        }

        /** One trumpet note: bright and brassy at the start, sliding up into the note, with vibrato on long ones. */
        private fun brass(out: FloatArray, at: Float, dur: Float, f: Float, amp: Float) {
            val start = (at * RATE).toInt()
            val n = min(((dur + 0.07f) * RATE).toInt(), out.size - start)
            val long = dur > 1f
            val top = (RATE * 0.45f / f).toInt().coerceAtMost(14)
            var ph = 0f
            for (i in 0 until n) {
                val t = i.toFloat() / RATE
                val held = if (long) 0.82f + 0.25f * ((t - 0.09f) / (dur - 0.09f)).coerceIn(0f, 1f) else 0.82f   // long notes swell
                val env = when {
                    t < 0.018f -> t / 0.018f
                    t < 0.09f -> 1f - 0.18f * (t - 0.018f) / 0.072f
                    t < dur -> held
                    else -> held * (1f - (t - dur) / 0.07f).coerceAtLeast(0f)
                }
                val bright = 0.62f + 0.22f * exp(-t / 0.05f) + (if (long) 0.1f * min(1f, t / dur) else 0f)
                val vib = if (dur > 0.4f && t > 0.25f) 1f + 0.005f * osc(t * 5.5f) * min(1f, (t - 0.25f) / 0.3f) else 1f
                ph += f * (1f - 0.035f * exp(-t / 0.02f)) * vib / RATE
                if (ph >= 1f) ph -= 1f
                var s = 0f; var a = 1f; var norm = 0f
                for (h in 1..top) { s += a * osc(ph * h); norm += a; a *= bright }
                out[start + i] += amp * env * s / norm
            }
        }

        /** One choir voice singing "aah", fading in and out. */
        private fun choir(out: FloatArray, at: Float, dur: Float, f: Float, amp: Float, r: Random) {
            val start = (at * RATE).toInt()
            val n = min(((dur + 0.6f) * RATE).toInt(), out.size - start)
            val top = (3600f / f).toInt()
            val gain = FloatArray(top + 1) { h -> if (h == 0) 0f else aah(h * f) }
            var ph = r.nextFloat()
            val vibRate = 5f + r.nextFloat()
            for (i in 0 until n) {
                val t = i.toFloat() / RATE
                val env = min(1f, t / 0.35f) * (if (t > dur) max(0f, 1f - (t - dur) / 0.6f) else 1f)
                ph += f * (1f + 0.006f * osc(t * vibRate)) / RATE
                if (ph >= 1f) ph -= 1f
                var s = 0f
                for (h in 1..top) s += gain[h] * osc(ph * h)
                out[start + i] += amp * env * s
            }
        }

        /** How strongly a voice's overtone at [f] Hz comes through when singing "aah" (the vowel's three resonances). */
        private fun aah(f: Float): Float {
            fun peak(centre: Float, width: Float, a: Float) = a / (1f + ((f - centre) / width).pow(2))
            return peak(800f, 90f, 1f) + peak(1150f, 100f, 0.6f) + peak(2900f, 140f, 0.25f) + 0.03f
        }

        /** A kettle drum hit: a deep note that drops slightly in pitch, with a soft thud. */
        private fun timpani(out: FloatArray, at: Float, f: Float, amp: Float, r: Random) {
            val start = (at * RATE).toInt()
            if (start >= out.size) return
            val n = min((0.9f * RATE).toInt(), out.size - start)
            var p1 = 0f; var p2 = 0f; var thud = 0f
            for (i in 0 until n) {
                val t = i.toFloat() / RATE
                val bend = 1f + 0.12f * exp(-t / 0.04f)
                p1 += f * bend / RATE; if (p1 >= 1f) p1 -= 1f
                p2 += f * 1.5f * bend / RATE; if (p2 >= 1f) p2 -= 1f
                thud += ((r.nextFloat() * 2f - 1f) - thud) * 0.08f
                out[start + i] += amp * (exp(-t / 0.35f) * osc(p1) + 0.4f * exp(-t / 0.2f) * osc(p2) + 1.5f * exp(-t / 0.02f) * thud)
            }
        }

        /** A cymbal crash: a burst of hiss that rings away. */
        private fun cymbal(out: FloatArray, at: Float, amp: Float, r: Random) {
            val start = (at * RATE).toInt()
            if (start >= out.size) return
            val n = min((1.8f * RATE).toInt(), out.size - start)
            var prev = 0f
            for (i in 0 until n) {
                val t = i.toFloat() / RATE
                val x = r.nextFloat() * 2f - 1f
                val hiss = x - prev; prev = x                               // keeps the hiss, loses the rumble
                out[start + i] += amp * hiss * (0.8f * exp(-t / 0.4f) + 0.2f * exp(-t / 0.05f))
            }
        }

        /** A big echoey hall (four echoing delays, smeared together), mixed in under the sound. */
        private fun reverb(out: FloatArray) {
            val wet = FloatArray(out.size)
            for (d in intArrayOf(1031, 1123, 1201, 1289)) {
                val buf = FloatArray(d); var idx = 0; var dull = 0f
                for (i in out.indices) {
                    val y = buf[idx]
                    dull = y * 0.75f + dull * 0.25f                          // each echo a little duller
                    buf[idx] = out[i] + dull * 0.8f
                    if (++idx == d) idx = 0
                    wet[i] += y * 0.25f
                }
            }
            for ((d, g) in listOf(347 to 0.6f, 113 to 0.6f)) {
                val buf = FloatArray(d); var idx = 0
                for (i in wet.indices) {
                    val b = buf[idx]
                    val y = -g * wet[i] + b
                    buf[idx] = wet[i] + g * y
                    wet[i] = y
                    if (++idx == d) idx = 0
                }
            }
            for (i in out.indices) out[i] += wet[i] * 0.3f
        }

        private fun normalise(a: FloatArray, peak: Float) {
            var m = 1e-6f
            for (v in a) m = max(m, abs(v))
            val k = peak / m
            for (i in a.indices) a[i] *= k
        }
    }
}
