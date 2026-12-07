package tv.smartchannel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Santa mode's extras (the third programmable button, along with the hats on faces). Snow falls all the time and
 * settles into drifts along the bottom (never deeper than a tenth of the screen) that creep along in the wind.
 * Now and then something pops up, one at a time, most kinds 3 to 7 minutes after their last turn:
 *  - Santa's sleigh and reindeer flying across, bells jingling (the first flyover comes soon after switching on)
 *  - a big red-nosed reindeer, Santa or a snowman peeking in from an edge
 *  - a choir of angels coming down from the top and raising their trumpets to a fanfare
 *  - a gingerbread man running along the snow
 *  - presents popping up out of the snow and bursting open
 *  - a forest of Christmas trees growing out of the snow, getting decorated, then sinking back
 *  - golden bells swinging down from the top, each ringing once
 *  - now and then (4 to 8 minutes) a string of coloured lights running round the edge, framing the picture
 *  - rarely (10 to 20 minutes) a few sprigs of holly drifting down
 * Everything is drawn here, and the sounds are made up in code (FestiveSound); nothing is downloaded. Deliberately tacky.
 */
class FestiveView(ctx: Context) : View(ctx) {
    /** Where the time comes from (a pretend clock when trying the drawings out). */
    var timeSource: () -> Long = { SystemClock.uptimeMillis() }

    private val rnd = Random(SystemClock.uptimeMillis())
    private var sound: FestiveSound? = null
    private var started = false
    private var lastFrame = 0L
    private var clock = 0f                                   // seconds since Santa mode came on
    private val dp = resources.displayMetrics.density
    private val windDir = if (rnd.nextBoolean()) 1f else -1f

    // ---------- snow, and the drifts it settles into ----------
    private class Flake(var x: Float, var y: Float, val r: Float, val speed: Float, val sway: Float, val phase: Float, val star: Boolean)
    private val flakes = mutableListOf<Flake>()
    private val drift = FloatArray(BINS)        // how deep the settled snow is along the bottom, as fractions of the screen height
    private val most = FloatArray(BINS)         // how deep each part may get: rolling drifts, never more than MAX_DRIFT
    private var slide = 0f                      // how far the drifts have crept along in the wind, in slots
    private val glints = IntArray(16)           // where the settled snow sparkles
    private class Puff(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val r: Float)
    private val puffs = mutableListOf<Puff>()

    // ---------- things popping up ----------
    /** Each kind of pop-up: how long it lasts, and how many minutes (at least, at most) until its next turn. */
    private enum class Kind(val key: String, val seconds: Float, val minGap: Int = 3, val maxGap: Int = 7) {
        SLEIGH("sleigh", 10f), RUDOLPH("rudolph", 7f), SANTA("santa", 7.5f), SNOWMAN("snowman", 7f),
        ANGELS("angels", 12f), GINGERBREAD("gingerbread", 8f), PRESENTS("presents", 7f),
        TREES("trees", 11f), BELLS("bells", 5.6f),
        LIGHTS("lights", 12f, 4, 8),
        HOLLY("holly", 11f, 10, 20)
    }
    /** One turn of something: [dir] which way it travels, [side]/[along] where a peek comes from, [a]/[b]/[seed] the rest. */
    private class Event(val kind: Kind, val start: Long, val dir: Int, val side: Int, val along: Float, val a: Float, val b: Float, val seed: Int) {
        var sounded = false
        val popped = BooleanArray(16)
    }
    private var event: Event? = null
    private val due = HashMap<Kind, Long>()      // when each kind is next
    private var quietUntil = 0L
    private var wanted: Kind? = null             // asked for straight away
    private var wantedSide = -1                  // ...from this edge (0 top, 1 right, 2 bottom, 3 left), or -1 for any

    private class Spark(var x: Float, var y: Float, val vx: Float, var vy: Float, var life: Float, val color: Int, val size: Float,
                        val fall: Float = 0f, val confetti: Boolean = false, val spin: Float = 0f)
    private val sparks = mutableListOf<Spark>()
    private class Note(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float, val color: Int, val size: Float, val double: Boolean)
    private val notes = mutableListOf<Note>()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = BUBBLE; textAlign = Paint.Align.CENTER }
    private val driftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var driftShadeFor = 0f
    private val path = Path()
    private val edge = Path()
    private val oval = RectF()

    private val BROWN = Color.rgb(139, 90, 43)
    private val BROWN_DARK = Color.rgb(92, 56, 24)
    private val TAN = Color.rgb(222, 184, 135)
    private val ANTLER = Color.rgb(196, 160, 110)
    private val GOLD = Color.rgb(255, 205, 60)
    private val GOLD_DARK = Color.rgb(205, 150, 30)
    private val SANTA_RED = Color.rgb(214, 24, 40)
    private val SKIN = Color.rgb(255, 214, 186)
    private val HOLLY = Color.rgb(20, 140, 60)
    private val HAIR = Color.rgb(250, 200, 80)
    private val GINGER = Color.rgb(196, 112, 48)
    private val PRESENT_COLOURS = intArrayOf(Color.rgb(220, 30, 50), Color.rgb(30, 150, 70), Color.rgb(40, 110, 230),
        Color.rgb(255, 105, 180), Color.rgb(150, 60, 200), Color.rgb(255, 180, 30))
    private val RIBBONS = intArrayOf(GOLD, Color.WHITE, Color.rgb(230, 30, 50), Color.rgb(40, 200, 120))
    private val CONFETTI = intArrayOf(GOLD, Color.rgb(255, 90, 170), Color.rgb(80, 220, 255), Color.rgb(140, 240, 90), Color.rgb(240, 40, 60), Color.WHITE)
    private val BAUBLES = intArrayOf(Color.rgb(225, 25, 45), GOLD, Color.rgb(40, 120, 240), Color.rgb(250, 250, 255),
        Color.rgb(255, 90, 180), Color.rgb(160, 70, 220), Color.rgb(255, 140, 20))
    private val TREE_LIGHTS = intArrayOf(Color.rgb(255, 60, 60), Color.rgb(255, 220, 80), Color.rgb(80, 180, 255), Color.rgb(120, 255, 120), Color.rgb(255, 120, 230))
    private val FRAME_COLOURS = intArrayOf(Color.rgb(255, 40, 50), Color.rgb(40, 210, 80), Color.rgb(50, 120, 255), Color.rgb(255, 210, 40),
        Color.rgb(255, 80, 200), Color.rgb(255, 140, 30), Color.rgb(60, 230, 255), Color.rgb(170, 90, 255))

    init { makeDrift() }

    /** Shows one of the pop-ups straight away (for trying them out; key names as in [Kind]); "drift" fills up the snow. */
    fun show(key: String, side: Int = -1) {
        if (key == "drift") { for (i in 0 until BINS) drift[i] = most[i] * 0.92f; return }
        Kind.values().firstOrNull { it.key == key }?.let { wanted = it; wantedSide = side }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); sound = FestiveSound().also { it.prepare() } }
    override fun onDetachedFromWindow() { sound?.close(); sound = null; super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val now = timeSource()
        if (!started) start(now)
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceIn(0f, 0.1f)
        lastFrame = now; clock += dt
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) { postInvalidateOnAnimation(); return }
        if (flakes.isEmpty()) makeSnow(w, h)

        schedule(now)
        val e = event
        val t = if (e != null) (now - e.start) / 1000f else 0f
        if (e?.kind == Kind.TREES) drawTrees(c, e, t, w, h)            // behind the falling snow, growing out of the drifts
        drawSnow(c, w, h, dt)
        if (e?.kind == Kind.PRESENTS) drawPresents(c, e, t, w, h)      // they come up out of the snow, so go under it
        drawDrift(c, w, h, dt)
        drawPuffs(c, dt)
        when (e?.kind) {
            Kind.SLEIGH -> drawFlight(c, e, t, w, h)
            Kind.RUDOLPH, Kind.SANTA, Kind.SNOWMAN -> drawPeek(c, e, t, w, h)
            Kind.ANGELS -> drawAngels(c, e, t, w, h)
            Kind.GINGERBREAD -> drawGingerbread(c, e, t, w, h)
            Kind.BELLS -> drawBells(c, e, t, w, h)
            Kind.HOLLY -> drawHolly(c, e, t, w, h)
            Kind.LIGHTS -> drawFrameLights(c, e, t, w, h)
            else -> {}
        }
        drawSparks(c, dt)
        drawNotes(c, dt)
        postInvalidateOnAnimation()
    }

    // ---------- when things happen ----------

    private fun start(now: Long) {
        started = true
        due[Kind.SLEIGH] = now + 15_000                     // the first flyover soon, so it's clear it works
        for (k in Kind.values()) if (k != Kind.SLEIGH)
            due[k] = now + 40_000 + k.minGap * 20_000L + rnd.nextLong(k.maxGap * 60_000L)   // the rare ones tend to come later
    }

    private fun gap(k: Kind): Long = k.minGap * 60_000L + rnd.nextLong((k.maxGap - k.minGap) * 60_000L + 1)

    /** Starts the next thing when its time comes; one at a time, with a few quiet seconds in between. */
    private fun schedule(now: Long) {
        wanted?.let { wanted = null; begin(it, now, wantedSide); return }
        event?.let { e ->
            if (now - e.start < e.kind.seconds * 1000) return
            event = null; quietUntil = now + QUIET_MS
        }
        if (now < quietUntil) return
        val next = due.entries.filter { it.value <= now }.minByOrNull { it.value }?.key ?: return
        begin(next, now)
    }

    private fun begin(k: Kind, now: Long, side: Int = -1) {
        event = Event(k, now, if (rnd.nextBoolean()) 1 else -1, if (side in 0..3) side else rnd.nextInt(4), 0.25f + rnd.nextFloat() * 0.5f, rnd.nextFloat(), rnd.nextFloat(), rnd.nextInt())
        due[k] = now + gap(k)
        sound?.hush()                                       // whatever the last one was playing stops
    }

    // ---------- snow ----------

    private fun makeSnow(w: Float, h: Float) {
        repeat(FLAKES) {
            val star = rnd.nextFloat() < 0.12f
            flakes += Flake(rnd.nextFloat() * w, rnd.nextFloat() * h, (if (star) 4f + rnd.nextFloat() * 4f else 1.4f + rnd.nextFloat() * 2.8f) * dp,
                (28f + rnd.nextFloat() * 70f) * dp, (10f + rnd.nextFloat() * 24f) * dp, rnd.nextFloat() * 6.28f, star)
        }
    }

    private fun drawSnow(c: Canvas, w: Float, h: Float, dt: Float) {
        fill.shader = null
        for (f in flakes) {
            f.y += f.speed * dt
            f.x += (sin(clock * 1.3f + f.phase) * f.sway + windDir * WIND * dp) * dt
            if (f.x < -10) f.x += w + 20 else if (f.x > w + 10) f.x -= w + 20
            // landing on the snow at the bottom: it settles there, and a new flake starts at the top
            if (f.y >= h - depthAt(f.x, w) * h) {
                settle(f.x, w, 0.0012f + 0.0008f * f.r / dp)
                f.y = -10f; f.x = rnd.nextFloat() * w
            }
            if (f.star) {
                val tw = 0.55f + 0.45f * sin(clock * 4f + f.phase)          // twinkle
                line.color = Color.WHITE; line.alpha = (230 * tw).toInt(); line.strokeWidth = f.r * 0.28f
                for (k in 0 until 3) {
                    val a = (k * PI / 3 + clock * 0.6 + f.phase).toFloat()
                    val dx = cos(a) * f.r; val dy = sin(a) * f.r
                    c.drawLine(f.x - dx, f.y - dy, f.x + dx, f.y + dy, line)
                }
            } else {
                fill.color = Color.WHITE; fill.alpha = 200
                c.drawCircle(f.x, f.y, f.r, fill)
            }
        }
    }

    // ---------- the drifts along the bottom ----------

    private fun makeDrift() {
        val p1 = rnd.nextFloat() * 6.28f; val p2 = rnd.nextFloat() * 6.28f; val p3 = rnd.nextFloat() * 6.28f
        // a rolling outline that wraps round seamlessly (it creeps along, and what leaves one side comes in the other)
        val raw = FloatArray(BINS) { i -> val a = (i * 2 * PI / BINS).toFloat(); sin(2 * a + p1) + 0.6f * sin(3 * a + p2) + 0.35f * sin(7 * a + p3) }
        val lo = raw.minOrNull() ?: 0f; val hi = raw.maxOrNull() ?: 1f
        for (i in 0 until BINS) most[i] = MAX_DRIFT * (0.4f + 0.6f * (raw[i] - lo) / (hi - lo))
        for (i in glints.indices) glints[i] = rnd.nextInt(BINS)
    }

    private fun slot(i: Int) = ((i % BINS) + BINS) % BINS

    /** How deep the settled snow is at screen position [x], as a fraction of the screen height. */
    private fun depthAt(x: Float, w: Float): Float {
        val s = x / w * BINS + slide
        val i = floor(s).toInt(); val f = s - i
        return drift[slot(i)] * (1 - f) + drift[slot(i + 1)] * f
    }

    private fun settle(x: Float, w: Float, amount: Float) {
        val i = floor(x / w * BINS + slide).toInt()
        add(i, amount * 0.5f); add(i - 1, amount * 0.25f); add(i + 1, amount * 0.25f)
    }

    private fun add(i: Int, a: Float) { val j = slot(i); drift[j] = min(most[j], drift[j] + a) }

    /** Snow slides off the steep bits, the drifts creep along in the wind, and now and then a puff blows off the top. */
    private fun shiftDrift(w: Float, h: Float, dt: Float) {
        for (i in 0 until BINS) {
            val j = slot(i + 1)
            val d = drift[i] - drift[j]
            if (abs(d) <= STEEP) continue
            val move = (abs(d) - STEEP) * 0.25f
            if (d > 0 && drift[j] + move <= most[j]) { drift[i] -= move; drift[j] += move }
            else if (d < 0 && drift[i] + move <= most[i]) { drift[j] -= move; drift[i] += move }
        }
        slide = (slide + windDir * SLIDE * dt + BINS) % BINS
        if (rnd.nextFloat() < dt * 2.5f) {
            val x = rnd.nextFloat() * w
            val d = depthAt(x, w)
            if (d > 0.025f) repeat(5 + rnd.nextInt(6)) {
                puffs += Puff(x + rnd.nextFloat() * 10 * dp, h - d * h + rnd.nextFloat() * 4 * dp, windDir * (40f + rnd.nextFloat() * 70f) * dp,
                    -(4f + rnd.nextFloat() * 14f) * dp, 0.8f + rnd.nextFloat() * 0.9f, (0.8f + rnd.nextFloat() * 1.6f) * dp)
            }
        }
    }

    private fun drawDrift(c: Canvas, w: Float, h: Float, dt: Float) {
        shiftDrift(w, h, dt)
        val step = w / BINS
        path.reset(); edge.reset()
        var px = 0f; var py = h - depthAt(0f, w) * h
        path.moveTo(0f, h); path.lineTo(0f, py); edge.moveTo(0f, py)
        for (i in 1..BINS) {
            val x = i * step; val y = h - depthAt(x, w) * h
            path.quadTo(px, py, (px + x) / 2, (py + y) / 2); edge.quadTo(px, py, (px + x) / 2, (py + y) / 2)
            px = x; py = y
        }
        path.lineTo(w, py); path.lineTo(w, h); path.close(); edge.lineTo(w, py)
        if (driftShadeFor != h) {
            driftPaint.shader = LinearGradient(0f, h * (1 - MAX_DRIFT), 0f, h, Color.WHITE, Color.rgb(196, 218, 242), Shader.TileMode.CLAMP)
            driftShadeFor = h
        }
        c.drawPath(path, driftPaint)
        // a soft blue lip under the top, and a bright edge
        line.color = Color.argb(55, 110, 150, 205); line.strokeWidth = 5 * dp
        c.save(); c.translate(0f, 4 * dp); c.drawPath(edge, line); c.restore()
        line.color = Color.WHITE; line.strokeWidth = 2 * dp; c.drawPath(edge, line)
        // sparkles in the snow
        fill.shader = null
        for ((k, g) in glints.withIndex()) {
            val x = ((g - slide + BINS) % BINS) * step
            val d = depthAt(x, w)
            val tw = sin(clock * 3f + k * 1.7f)
            if (d < 0.015f || tw < 0.3f) continue
            fill.color = Color.WHITE; fill.alpha = (255 * (tw - 0.3f) / 0.7f).toInt()
            star(c, x, h - d * h * 0.65f, (3f + 2f * tw) * dp)
        }
    }

    private fun drawPuffs(c: Canvas, dt: Float) {
        fill.shader = null
        val it = puffs.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            p.x += p.vx * dt; p.y += p.vy * dt
            fill.color = Color.WHITE; fill.alpha = (200 * min(1f, p.life / 0.6f)).toInt()
            c.drawCircle(p.x, p.y, p.r, fill)
        }
        if (puffs.size > 300) puffs.subList(0, puffs.size - 300).clear()
    }

    // ---------- Santa's sleigh ----------

    private fun drawFlight(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        if (!e.sounded) { e.sounded = true; sound?.bells(e.dir > 0) }
        val p = t / e.kind.seconds
        val right = e.dir > 0
        val u = min(w, h) * 0.038f                                       // the size of one reindeer's body, roughly: big and cheesy
        // it swoops in low, rises to a peak 30-42% of the way down the screen (so Santa and his "Ho! Ho! Ho!" stay in
        // view), and dips out again on the other side
        val peak = 0.30f + e.a * 0.12f; val arc = 0.06f + e.b * 0.06f
        val teamLength = u * 17f
        val x = if (right) -teamLength + p * (w + teamLength * 2) else w + teamLength - p * (w + teamLength * 2)
        val y = (peak + arc) * h - sin(p * PI.toFloat()) * arc * h + sin(clock * 5f) * u * 0.3f
        c.save()
        c.translate(x, y)
        if (!right) c.scale(-1f, 1f)
        // reins
        line.color = GOLD; line.strokeWidth = u * 0.12f
        c.drawLine(u * 1.2f, -u * 0.9f, u * 14.6f, -u * 0.6f, line)
        for (i in 0 until 4) drawReindeer(c, u * (4.3f + i * 3.2f), sin(clock * 4f + i * 0.6f) * u * 0.25f, u, clock * 12f + i * 1.3f, i == 3)
        drawSleigh(c, 0f, 0f, u)
        c.restore()
        // a trail of sparkles from the back of the sleigh
        val tailX = if (right) x - u * 2.2f else x + u * 2.2f
        repeat(3) {
            val col = when (rnd.nextInt(3)) { 0 -> GOLD; 1 -> Color.WHITE; else -> Color.rgb(255, 120, 200) }
            sparks += Spark(tailX + rnd.nextFloat() * u - u / 2, y + rnd.nextFloat() * u * 1.5f - u * 0.5f,
                (rnd.nextFloat() - 0.5f) * u * 2, u * (0.5f + rnd.nextFloat() * 1.5f), 1.2f + rnd.nextFloat() * 0.6f, col, u * (0.25f + rnd.nextFloat() * 0.35f))
        }
        // "Ho! Ho! Ho!" in the middle of the flight
        val talk = ((0.35f - abs(p - 0.5f)) / 0.12f).coerceIn(0f, 1f)
        if (talk > 0f) bubble(c, "Ho! Ho! Ho!", if (right) x - u else x + u, y - u * 4.9f, u * 1.8f, 0f, (255 * talk).toInt())
    }

    /** A galloping reindeer seen from the side, facing right, its body centred on (x, y). */
    private fun drawReindeer(c: Canvas, x: Float, y: Float, u: Float, gallop: Float, redNose: Boolean) {
        val swing = sin(gallop) * 0.6f
        line.color = BROWN_DARK; line.strokeWidth = u * 0.26f
        // legs: front pair and back pair, swinging in turn
        c.drawLine(x + u * 0.8f, y + u * 0.3f, x + u * 0.8f + sin(swing) * u * 1.0f, y + u * 1.2f, line)
        c.drawLine(x + u * 0.55f, y + u * 0.3f, x + u * 0.55f - sin(swing) * u * 0.9f, y + u * 1.15f, line)
        c.drawLine(x - u * 0.8f, y + u * 0.3f, x - u * 0.8f - sin(swing) * u * 1.0f, y + u * 1.2f, line)
        c.drawLine(x - u * 0.55f, y + u * 0.3f, x - u * 0.55f + sin(swing) * u * 0.9f, y + u * 1.15f, line)
        // body, neck, head
        fill.shader = null
        fill.color = BROWN
        oval.set(x - u * 1.25f, y - u * 0.55f, x + u * 1.25f, y + u * 0.55f); c.drawOval(oval, fill)
        line.color = BROWN; line.strokeWidth = u * 0.5f
        c.drawLine(x + u * 0.9f, y - u * 0.2f, x + u * 1.45f, y - u * 0.95f, line)
        c.drawCircle(x + u * 1.6f, y - u * 1.1f, u * 0.45f, fill)
        fill.color = TAN
        oval.set(x + u * 1.75f, y - u * 1.15f, x + u * 2.35f, y - u * 0.75f); c.drawOval(oval, fill)
        fill.color = TAN; c.drawCircle(x - u * 1.25f, y - u * 0.25f, u * 0.22f, fill)        // tail
        fill.color = Color.BLACK; c.drawCircle(x + u * 1.72f, y - u * 1.25f, u * 0.08f, fill)  // eye
        // antlers
        line.color = ANTLER; line.strokeWidth = u * 0.13f
        c.drawLine(x + u * 1.45f, y - u * 1.45f, x + u * 1.05f, y - u * 2.35f, line)
        c.drawLine(x + u * 1.22f, y - u * 1.9f, x + u * 1.6f, y - u * 2.3f, line)
        c.drawLine(x + u * 1.12f, y - u * 2.15f, x + u * 0.75f, y - u * 2.45f, line)
        // nose: a glowing red one for the leader
        if (redNose) {
            val glow = 0.6f + 0.4f * sin(clock * 7f)
            fill.color = Color.WHITE; fill.shader = RadialGradient(x + u * 2.38f, y - u * 0.95f, u * 1.1f,
                intArrayOf(Color.argb((200 * glow).toInt(), 255, 40, 40), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            c.drawCircle(x + u * 2.38f, y - u * 0.95f, u * 1.1f, fill)
            fill.shader = null; fill.color = Color.rgb(255, 30, 30)
            c.drawCircle(x + u * 2.38f, y - u * 0.95f, u * 0.2f, fill)
        } else { fill.color = Color.rgb(40, 24, 10); c.drawCircle(x + u * 2.36f, y - u * 0.95f, u * 0.13f, fill) }
    }

    /** Santa in his sleigh, presents piled up behind him, facing right; the sleigh's base centred on (x, y). */
    private fun drawSleigh(c: Canvas, x: Float, y: Float, u: Float) {
        fill.shader = null
        // the sack of presents
        fill.color = Color.rgb(150, 100, 60); c.drawCircle(x - u * 1.5f, y - u * 1.35f, u * 0.85f, fill)
        for ((i, col) in listOf(Color.rgb(40, 180, 90), Color.rgb(60, 120, 255), Color.rgb(255, 80, 200)).withIndex()) {
            fill.color = col; val gx = x - u * 2.1f + i * u * 0.55f; val gy = y - u * 2.35f - (i % 2) * u * 0.25f
            c.drawRect(gx, gy, gx + u * 0.5f, gy + u * 0.5f, fill)
            fill.color = GOLD; c.drawRect(gx + u * 0.21f, gy, gx + u * 0.29f, gy + u * 0.5f, fill)
        }
        // Santa: body, belt, head, beard, hat, a waving arm
        fill.color = SANTA_RED; c.drawCircle(x - u * 0.3f, y - u * 1.2f, u * 0.8f, fill)
        line.color = SANTA_RED; line.strokeWidth = u * 0.32f
        val wave = sin(clock * 9f) * 0.35f
        c.drawLine(x + u * 0.1f, y - u * 1.6f, x + u * (0.5f + wave), y - u * 2.5f, line)
        fill.color = Color.WHITE; c.drawCircle(x + u * (0.5f + wave), y - u * 2.6f, u * 0.2f, fill)
        fill.color = SKIN; c.drawCircle(x - u * 0.2f, y - u * 2.15f, u * 0.42f, fill)
        fill.color = Color.WHITE; c.drawCircle(x - u * 0.15f, y - u * 1.8f, u * 0.42f, fill)
        path.reset(); path.moveTo(x - u * 0.62f, y - u * 2.35f); path.lineTo(x + u * 0.25f, y - u * 2.35f); path.lineTo(x - u * 0.85f, y - u * 3.3f); path.close()
        fill.color = SANTA_RED; c.drawPath(path, fill)
        fill.color = Color.WHITE; c.drawCircle(x - u * 0.85f, y - u * 3.3f, u * 0.18f, fill)
        oval.set(x - u * 0.7f, y - u * 2.5f, x + u * 0.3f, y - u * 2.25f); c.drawRoundRect(oval, u * 0.12f, u * 0.12f, fill)
        // the sleigh
        path.reset()
        path.moveTo(x - u * 2.3f, y - u * 1.1f)
        path.lineTo(x + u * 0.9f, y - u * 0.7f)
        path.cubicTo(x + u * 1.5f, y - u * 0.8f, x + u * 1.8f, y - u * 1.5f, x + u * 1.5f, y - u * 1.6f)
        path.cubicTo(x + u * 1.95f, y - u * 1.7f, x + u * 2.0f, y + u * 0.2f, x + u * 1.2f, y + u * 0.2f)
        path.lineTo(x - u * 2.1f, y + u * 0.2f)
        path.close()
        fill.color = SANTA_RED; c.drawPath(path, fill)
        line.color = GOLD; line.strokeWidth = u * 0.14f; c.drawPath(path, line)
        line.strokeWidth = u * 0.18f
        path.reset(); path.moveTo(x - u * 2.4f, y + u * 0.75f); path.lineTo(x + u * 1.7f, y + u * 0.75f)
        path.cubicTo(x + u * 2.4f, y + u * 0.75f, x + u * 2.5f, y + u * 0.1f, x + u * 2.05f, y + u * 0.05f)
        c.drawPath(path, line)
        c.drawLine(x - u * 1.5f, y + u * 0.2f, x - u * 1.5f, y + u * 0.75f, line)
        c.drawLine(x + u * 0.8f, y + u * 0.2f, x + u * 0.8f, y + u * 0.75f, line)
    }

    // ---------- peeking in from an edge: the red-nosed reindeer, Santa, a snowman ----------

    private fun drawPeek(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        val p = t / e.kind.seconds
        val size = min(w, h) * 0.45f
        val (ax, ay, turn) = when (e.side) {
            0 -> Triple(e.along * w, 0f, 180f)     // from the top, upside down
            1 -> Triple(w, e.along * h, -90f)      // from the right
            2 -> Triple(e.along * w, h, 0f)        // from the bottom
            else -> Triple(0f, e.along * h, 90f)   // from the left
        }
        // bounce in (overshooting a little), hold, duck out
        val shown = when {
            p < 0.14f -> backOut(p / 0.14f)
            p > 0.84f -> 1f - ((p - 0.84f) / 0.16f).pow(2)
            else -> 1f
        }
        val blink = (p in 0.42f..0.46f) || (p in 0.62f..0.655f)
        val wobble = sin(clock * 3f) * 6f                        // a happy wobble
        c.save()
        c.translate(ax, ay); c.rotate(turn)
        c.translate(0f, (1f - shown) * size * 1.3f)
        c.rotate(wobble, 0f, 0f)
        when (e.kind) {
            Kind.SANTA -> {
                val hos = floatArrayOf(0.22f, 0.34f, 0.46f)
                val laugh = hos.maxOf { val d = p - it; if (d in 0f..0.1f) sin(d / 0.1f * PI.toFloat()) else 0f }
                drawSantaHead(c, size, wink = p in 0.6f..0.68f, laugh = laugh)
                val said = hos.count { p >= it }
                if (said > 0 && p < 0.84f) {
                    // "Ho! Ho! Ho!" just beyond his hat (further into the screen, whichever edge he's at), kept upright
                    bubble(c, List(said) { "Ho!" }.joinToString(" "), 0f, -size * 1.3f, size * 0.12f, -turn - wobble)
                }
            }
            Kind.SNOWMAN -> drawSnowmanHead(c, size, blink)
            else -> drawBigHead(c, size, blink)
        }
        c.restore()
    }

    private fun backOut(t: Float): Float { val s = 1.7f; val x = t - 1f; return x * x * ((s + 1) * x + s) + 1f }
    private fun easeOut(t: Float) = 1f - (1f - t).pow(3)
    private fun easeIn(t: Float) = t.pow(3)
    private fun smooth(t: Float): Float { val x = t.coerceIn(0f, 1f); return x * x * (3 - 2 * x) }

    /** A big cartoon reindeer head with a glowing red nose; the bottom of its neck sits at (0, 0), the head upwards. */
    private fun drawBigHead(c: Canvas, s: Float, blink: Boolean) {
        fill.shader = null
        // neck down to the edge
        fill.color = BROWN; c.drawRect(-s * 0.17f, -s * 0.4f, s * 0.17f, s * 0.05f, fill)
        // antlers, with holly
        line.color = ANTLER; line.strokeWidth = s * 0.05f
        for (side in listOf(-1f, 1f)) {
            c.drawLine(side * s * 0.12f, -s * 0.72f, side * s * 0.34f, -s * 1.12f, line)
            c.drawLine(side * s * 0.22f, -s * 0.9f, side * s * 0.12f, -s * 1.12f, line)
            c.drawLine(side * s * 0.29f, -s * 1.02f, side * s * 0.46f, -s * 1.08f, line)
            c.drawLine(side * s * 0.25f, -s * 0.95f, side * s * 0.43f, -s * 0.92f, line)
        }
        fill.color = HOLLY
        for (a in listOf(-0.5f, 0.6f)) { c.save(); c.rotate(a * 50f, s * 0.24f, -s * 0.98f)
            oval.set(s * 0.16f, -s * 1.02f, s * 0.34f, -s * 0.94f); c.drawOval(oval, fill); c.restore() }
        fill.color = Color.rgb(230, 20, 40)
        c.drawCircle(s * 0.22f, -s * 0.96f, s * 0.028f, fill); c.drawCircle(s * 0.27f, -s * 0.94f, s * 0.028f, fill)
        // ears
        fill.color = BROWN_DARK
        for (side in listOf(-1f, 1f)) { c.save(); c.rotate(side * 35f, side * s * 0.3f, -s * 0.62f)
            oval.set(side * s * 0.3f - s * 0.12f, -s * 0.68f, side * s * 0.3f + s * 0.12f, -s * 0.56f); c.drawOval(oval, fill); c.restore() }
        // head and muzzle
        fill.color = BROWN; oval.set(-s * 0.32f, -s * 0.8f, s * 0.32f, -s * 0.12f); c.drawOval(oval, fill)
        fill.color = TAN; oval.set(-s * 0.21f, -s * 0.36f, s * 0.21f, -s * 0.08f); c.drawOval(oval, fill)
        fill.color = Color.argb(110, 255, 120, 140)
        c.drawCircle(-s * 0.2f, -s * 0.38f, s * 0.05f, fill); c.drawCircle(s * 0.2f, -s * 0.38f, s * 0.05f, fill)
        // eyes (blinking now and then)
        for (side in listOf(-1f, 1f)) {
            val ex = side * s * 0.12f; val ey = -s * 0.54f
            if (blink) { line.color = BROWN_DARK; line.strokeWidth = s * 0.018f; c.drawLine(ex - s * 0.06f, ey, ex + s * 0.06f, ey, line) }
            else {
                fill.color = Color.WHITE; oval.set(ex - s * 0.065f, ey - s * 0.08f, ex + s * 0.065f, ey + s * 0.08f); c.drawOval(oval, fill)
                fill.color = Color.BLACK; c.drawCircle(ex + side * s * 0.01f, ey + s * 0.015f, s * 0.04f, fill)
                fill.color = Color.WHITE; c.drawCircle(ex + side * s * 0.01f + s * 0.015f, ey - s * 0.005f, s * 0.013f, fill)
            }
        }
        // smile
        line.color = BROWN_DARK; line.strokeWidth = s * 0.015f
        oval.set(-s * 0.08f, -s * 0.24f, s * 0.08f, -s * 0.14f); c.drawArc(oval, 20f, 140f, false, line)
        // the nose: big, red, glowing and twinkling
        val glow = 0.6f + 0.4f * sin(clock * 6f)
        fill.color = Color.WHITE; fill.shader = RadialGradient(0f, -s * 0.31f, s * 0.3f, intArrayOf(Color.argb((210 * glow).toInt(), 255, 40, 40), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        c.drawCircle(0f, -s * 0.31f, s * 0.3f, fill)
        fill.color = Color.WHITE; fill.shader = RadialGradient(-s * 0.02f, -s * 0.33f, s * 0.08f, Color.rgb(255, 120, 120), Color.rgb(210, 0, 20), Shader.TileMode.CLAMP)
        c.drawCircle(0f, -s * 0.31f, s * 0.075f, fill)
        fill.shader = null
        for (i in 0 until 4) {
            val a = clock * 1.5f + i * 1.57f
            fill.color = if (i % 2 == 0) GOLD else Color.WHITE
            fill.alpha = (255 * (0.5f + 0.5f * sin(clock * 5f + i))).toInt()
            star(c, cos(a) * s * 0.2f, -s * 0.31f + sin(a) * s * 0.14f, s * 0.035f)
        }
    }

    /** Santa's big jolly face: the bottom of his shoulders at (0, 0), his hat upwards; [laugh] 0..1 opens his mouth. */
    private fun drawSantaHead(c: Canvas, s: Float, wink: Boolean, laugh: Float) {
        fill.shader = null
        // shoulders in his red coat
        fill.color = SANTA_RED; oval.set(-s * 0.48f, -s * 0.2f, s * 0.48f, s * 0.5f); c.drawOval(oval, fill)
        // white tufts of hair at the sides, and the beard: a fluffy white cloud
        fill.color = Color.WHITE
        c.drawCircle(-s * 0.24f, -s * 0.6f, s * 0.07f, fill); c.drawCircle(s * 0.24f, -s * 0.6f, s * 0.07f, fill)
        c.drawCircle(0f, -s * 0.38f, s * 0.24f, fill)
        for (i in 0..8) {
            val a = (PI * (0.05 + 0.9 * i / 8)).toFloat()
            c.drawCircle(cos(a) * s * 0.22f, -s * 0.38f + sin(a) * s * 0.19f, s * 0.085f, fill)
        }
        // face and rosy cheeks
        fill.color = SKIN; oval.set(-s * 0.235f, -s * 0.77f, s * 0.235f, -s * 0.41f); c.drawOval(oval, fill)
        fill.color = Color.argb(140, 255, 110, 120)
        c.drawCircle(-s * 0.14f, -s * 0.5f, s * 0.055f, fill); c.drawCircle(s * 0.14f, -s * 0.5f, s * 0.055f, fill)
        // twinkly eyes, one winking now and then
        for (side in listOf(-1f, 1f)) {
            val ex = side * s * 0.085f; val ey = -s * 0.585f
            if (wink && side > 0) {
                line.color = Color.rgb(60, 30, 20); line.strokeWidth = s * 0.016f
                oval.set(ex - s * 0.045f, ey - s * 0.03f, ex + s * 0.045f, ey + s * 0.03f); c.drawArc(oval, 200f, 140f, false, line)
            } else {
                fill.color = Color.rgb(40, 25, 20); c.drawCircle(ex, ey, s * 0.03f, fill)
                fill.color = Color.WHITE; c.drawCircle(ex + s * 0.01f, ey - s * 0.01f, s * 0.01f, fill)
            }
        }
        // bushy white eyebrows
        fill.color = Color.WHITE
        for (side in listOf(-1f, 1f)) {
            c.save(); c.rotate(side * -12f, side * s * 0.09f, -s * 0.64f)
            oval.set(side * s * 0.09f - s * 0.07f, -s * 0.665f, side * s * 0.09f + s * 0.07f, -s * 0.62f); c.drawOval(oval, fill)
            c.restore()
        }
        // laughing mouth (opening on each "ho"), then the moustache over it, then the nose
        fill.color = Color.rgb(150, 20, 30)
        val open = s * (0.02f + 0.045f * laugh)
        oval.set(-s * 0.06f, -s * 0.425f - open * 0.3f, s * 0.06f, -s * 0.425f + open); c.drawOval(oval, fill)
        // a big curly moustache, with a soft grey shadow so it stands out from the beard
        for (side in listOf(-1f, 1f)) {
            c.save(); c.rotate(side * 14f, 0f, -s * 0.465f)
            oval.set(if (side < 0) -s * 0.2f else 0f, -s * 0.5f, if (side < 0) 0f else s * 0.2f, -s * 0.425f)
            fill.color = Color.argb(70, 120, 120, 150); oval.offset(0f, s * 0.012f); c.drawOval(oval, fill)
            fill.color = Color.WHITE; oval.offset(0f, -s * 0.012f); c.drawOval(oval, fill)
            c.restore()
        }
        fill.color = Color.rgb(240, 130, 120); c.drawCircle(0f, -s * 0.51f, s * 0.045f, fill)
        fill.color = Color.argb(150, 255, 255, 255); c.drawCircle(-s * 0.012f, -s * 0.525f, s * 0.012f, fill)
        // his hat: red, flopping over, with a furry white band and a bobble
        path.reset(); path.moveTo(-s * 0.25f, -s * 0.72f)
        path.cubicTo(-s * 0.22f, -s * 1.02f, s * 0.05f, -s * 1.16f, s * 0.36f, -s * 1.0f)
        path.cubicTo(s * 0.2f, -s * 0.98f, s * 0.24f, -s * 0.86f, s * 0.25f, -s * 0.72f)
        path.close()
        fill.color = Color.WHITE; fill.shader = LinearGradient(-s * 0.25f, -s * 1.1f, s * 0.25f, -s * 0.72f, Color.rgb(235, 40, 55), Color.rgb(165, 10, 30), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null; fill.color = Color.WHITE
        oval.set(-s * 0.29f, -s * 0.79f, s * 0.29f, -s * 0.68f); c.drawRoundRect(oval, s * 0.055f, s * 0.055f, fill)
        var bx = -s * 0.25f
        while (bx < s * 0.26f) { c.drawCircle(bx, -s * 0.785f, s * 0.03f, fill); c.drawCircle(bx + s * 0.035f, -s * 0.685f, s * 0.028f, fill); bx += s * 0.07f }
        c.drawCircle(s * 0.37f, -s * 1.0f, s * 0.075f, fill)
    }

    /** A snowman's head in a top hat and scarf: the bottom of the picture at (0, 0), his hat upwards. */
    private fun drawSnowmanHead(c: Canvas, s: Float, blink: Boolean) {
        // body (mostly below the edge) and head: snowballs, a little blue in the shadows
        fill.color = Color.WHITE; fill.shader = RadialGradient(-s * 0.12f, -s * 0.05f, s * 0.5f, Color.WHITE, Color.rgb(200, 220, 240), Shader.TileMode.CLAMP)
        c.drawCircle(0f, s * 0.2f, s * 0.42f, fill)
        fill.color = Color.WHITE; fill.shader = RadialGradient(-s * 0.1f, -s * 0.6f, s * 0.36f, Color.WHITE, Color.rgb(205, 222, 242), Shader.TileMode.CLAMP)
        c.drawCircle(0f, -s * 0.5f, s * 0.28f, fill)
        fill.shader = null
        // a striped scarf, its end hanging down
        fill.color = Color.rgb(220, 30, 50)
        oval.set(-s * 0.3f, -s * 0.27f, s * 0.3f, -s * 0.15f); c.drawRoundRect(oval, s * 0.05f, s * 0.05f, fill)
        c.drawRect(s * 0.1f, -s * 0.22f, s * 0.21f, s * 0.08f, fill)
        fill.color = HOLLY
        for (x in floatArrayOf(-0.22f, -0.08f, 0.04f)) c.drawRect(s * x, -s * 0.27f, s * (x + 0.05f), -s * 0.15f, fill)
        for (y in floatArrayOf(-0.08f, 0.0f)) c.drawRect(s * 0.1f, s * y, s * 0.21f, s * (y + 0.035f), fill)
        // coal eyes (blinking), a carrot nose, a coal smile, rosy cheeks
        fill.color = Color.rgb(30, 30, 35)
        for (side in listOf(-1f, 1f)) {
            if (blink) { line.color = Color.rgb(30, 30, 35); line.strokeWidth = s * 0.016f; c.drawLine(side * s * 0.09f - s * 0.035f, -s * 0.58f, side * s * 0.09f + s * 0.035f, -s * 0.58f, line) }
            else c.drawCircle(side * s * 0.09f, -s * 0.58f, s * 0.035f, fill)
        }
        for (k in 0..4) {
            val a = (PI * (0.2 + 0.6 * k / 4)).toFloat()
            c.drawCircle(cos(a) * s * 0.12f, -s * 0.47f + sin(a) * s * 0.07f, s * 0.018f, fill)
        }
        path.reset(); path.moveTo(-s * 0.01f, -s * 0.555f); path.lineTo(s * 0.22f, -s * 0.52f); path.lineTo(-s * 0.01f, -s * 0.5f); path.close()
        fill.color = Color.rgb(255, 140, 30); c.drawPath(path, fill)
        line.color = Color.rgb(205, 100, 20); line.strokeWidth = s * 0.008f
        c.drawLine(s * 0.06f, -s * 0.545f, s * 0.07f, -s * 0.51f, line); c.drawLine(s * 0.12f, -s * 0.535f, s * 0.125f, -s * 0.515f, line)
        fill.color = Color.argb(130, 255, 120, 140)
        c.drawCircle(-s * 0.17f, -s * 0.5f, s * 0.045f, fill); c.drawCircle(s * 0.17f, -s * 0.5f, s * 0.045f, fill)
        // a black top hat, tipped jauntily, with a red band and holly
        c.save(); c.rotate(-9f, 0f, -s * 0.75f)
        fill.color = Color.rgb(25, 25, 30)
        oval.set(-s * 0.3f, -s * 0.8f, s * 0.3f, -s * 0.73f); c.drawRoundRect(oval, s * 0.03f, s * 0.03f, fill)
        c.drawRect(-s * 0.19f, -s * 1.12f, s * 0.19f, -s * 0.77f, fill)
        fill.color = Color.rgb(220, 30, 50); c.drawRect(-s * 0.19f, -s * 0.87f, s * 0.19f, -s * 0.81f, fill)
        fill.color = HOLLY
        for (a in listOf(-0.5f, 0.6f)) { c.save(); c.rotate(a * 50f, s * 0.12f, -s * 0.86f)
            oval.set(s * 0.04f, -s * 0.9f, s * 0.2f, -s * 0.82f); c.drawOval(oval, fill); c.restore() }
        fill.color = Color.rgb(230, 20, 40)
        c.drawCircle(s * 0.1f, -s * 0.85f, s * 0.025f, fill); c.drawCircle(s * 0.145f, -s * 0.835f, s * 0.025f, fill)
        c.restore()
    }

    // ---------- the angels ----------

    private fun drawAngels(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        if (!e.sounded && t >= 3.45f) { e.sounded = true; sound?.fanfare() }
        val a = min(w, h) * 0.09f                                        // an angel is about three of these tall
        val playing = t in 3.5f..7.4f
        val light = min(t / 2f, 1f) * (1f - ((t - 9f) / 2.5f).coerceIn(0f, 1f))
        drawRays(c, w, h, light * (if (playing) 1f else 0.6f))
        for (i in 0 until 5) {
            val fx = (i + 1f) / 6f
            val restY = h * (0.36f - 0.08f * (1f - abs(fx - 0.5f) * 2f))  // a gentle arch, the middle one highest
            val lag = abs(i - 2) * 0.2f
            val down = easeOut(((t - lag) / 2.6f).coerceIn(0f, 1f))
            val up = easeIn(((t - 8.6f - lag * 0.5f) / 2.4f).coerceIn(0f, 1f))
            val top = -a * 3.2f
            val y = top + (restY - top) * (down - up) + sin(clock * 2.2f + i) * a * 0.12f
            val raise = smooth((t - 3.0f - i * 0.05f) / 0.45f) - smooth((t - 7.6f) / 0.5f)
            val out = when { i < 2 -> -1; i > 2 -> 1; else -> 0 }      // trumpets point outwards
            val bellAt = drawAngel(c, w * fx, y, a, raise, out, i, playing)
            if (playing && rnd.nextFloat() < 0.09f) {
                val sx = if (out < 0) -1f else 1f
                notes += Note(bellAt.first, bellAt.second, sx * (25f + rnd.nextFloat() * 45f) * dp, -(45f + rnd.nextFloat() * 45f) * dp,
                    1.4f + rnd.nextFloat() * 0.6f, if (rnd.nextBoolean()) GOLD else Color.WHITE, a * (0.28f + rnd.nextFloat() * 0.12f), rnd.nextBoolean())
            }
        }
    }

    /** Golden rays fanning down from above the top of the screen. */
    private fun drawRays(c: Canvas, w: Float, h: Float, strength: Float) {
        if (strength <= 0.01f) return
        val ox = w / 2; val oy = -h * 0.2f
        fill.color = Color.WHITE; fill.shader = LinearGradient(0f, 0f, 0f, h * 0.85f, Color.argb((85 * strength).toInt(), 255, 226, 140), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        path.reset()
        val reach = h * 1.4f
        for (k in 0 until 14) {
            val mid = (PI / 2 + (k - 6.5) * 0.13 + sin(clock * 0.4 + k) * 0.02).toFloat()
            path.moveTo(ox, oy)
            path.lineTo(ox + cos(mid - 0.035f) * reach, oy + sin(mid - 0.035f) * reach)
            path.lineTo(ox + cos(mid + 0.035f) * reach, oy + sin(mid + 0.035f) * reach)
            path.close()
        }
        c.drawPath(path, fill)
        fill.color = Color.WHITE; fill.shader = RadialGradient(ox, 0f, w * 0.5f, Color.argb((90 * strength).toInt(), 255, 236, 180), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawCircle(ox, 0f, w * 0.5f, fill)
        fill.shader = null
    }

    /**
     * An angel with her head at (cx, cy): wings, robe, halo and a trumpet, lowered ([raise] 0) or up and playing (1),
     * pointing to the left ([out] -1), right (1) or up and to the right (0). Gives back where the trumpet's bell is.
     */
    private fun drawAngel(c: Canvas, cx: Float, cy: Float, a: Float, raise: Float, out: Int, i: Int, playing: Boolean): Pair<Float, Float> {
        c.save(); c.translate(cx, cy)
        // a soft glow behind her
        fill.color = Color.WHITE; fill.shader = RadialGradient(0f, a * 0.8f, a * 2.2f, Color.argb(90, 255, 236, 170), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawCircle(0f, a * 0.8f, a * 2.2f, fill)
        fill.shader = null
        // wings, flapping
        val flap = sin(clock * 5f + i * 0.9f) * 12f
        for (side in intArrayOf(-1, 1)) { c.save(); c.rotate(side * (flap - 8f), side * a * 0.2f, a * 0.6f); drawWing(c, side.toFloat(), a); c.restore() }
        // the robe, with a gold hem and sash
        path.reset(); path.moveTo(-a * 0.28f, a * 0.42f); path.lineTo(a * 0.28f, a * 0.42f); path.lineTo(a * 0.72f, a * 2.3f)
        path.quadTo(0f, a * 2.5f, -a * 0.72f, a * 2.3f); path.close()
        fill.color = Color.WHITE; fill.shader = LinearGradient(0f, a * 0.4f, 0f, a * 2.4f, Color.WHITE, Color.rgb(255, 236, 200), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null
        line.color = GOLD; line.strokeWidth = a * 0.09f
        path.reset(); path.moveTo(-a * 0.72f, a * 2.3f); path.quadTo(0f, a * 2.5f, a * 0.72f, a * 2.3f); c.drawPath(path, line)
        c.drawLine(-a * 0.3f, a * 0.95f, a * 0.34f, a * 1.08f, line)
        // golden curls behind, the head, curls on top
        fill.color = HAIR; c.drawCircle(0f, -a * 0.02f, a * 0.42f, fill)
        fill.color = SKIN; c.drawCircle(0f, 0f, a * 0.33f, fill)
        fill.color = HAIR
        for (k in 0..6) { val ang = (PI * (1.08 + 0.84 * k / 6)).toFloat(); c.drawCircle(cos(ang) * a * 0.31f, sin(ang) * a * 0.3f - a * 0.02f, a * 0.12f, fill) }
        // closed, happy eyes; cheeks puffed out while she blows; a little smile until then
        line.color = Color.rgb(90, 50, 30); line.strokeWidth = a * 0.045f
        for (side in intArrayOf(-1, 1)) { oval.set(side * a * 0.12f - a * 0.07f, -a * 0.02f, side * a * 0.12f + a * 0.07f, a * 0.08f); c.drawArc(oval, 200f, 140f, false, line) }
        fill.color = Color.argb(150, 255, 120, 140)
        for (side in intArrayOf(-1, 1)) c.drawCircle(side * a * 0.19f, a * 0.13f, a * (if (playing) 0.1f else 0.06f), fill)
        if (raise < 0.5f) { line.color = Color.rgb(200, 80, 90); line.strokeWidth = a * 0.035f; oval.set(-a * 0.07f, a * 0.1f, a * 0.07f, a * 0.2f); c.drawArc(oval, 20f, 140f, false, line) }
        // the halo
        val haloY = -a * 0.56f
        fill.color = Color.WHITE; fill.shader = RadialGradient(0f, haloY, a * 0.6f, Color.argb(130, 255, 220, 100), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawCircle(0f, haloY, a * 0.6f, fill)
        fill.shader = null
        line.color = GOLD; line.strokeWidth = a * 0.07f
        oval.set(-a * 0.3f, haloY - a * 0.08f, a * 0.3f, haloY + a * 0.08f); c.drawOval(oval, line)
        // the trumpet: hanging from her hand at her side, then raised to her lips and pointing up and away
        val sx = if (out < 0) -1f else 1f
        val lowAng = 95f; val highAng = if (out == 0) -58f else -35f
        val ang = lowAng + (highAng - lowAng) * raise
        val px = a * (0.38f + (0.04f - 0.38f) * raise); val py = a * (0.95f + (0.2f - 0.95f) * raise)
        val len = a * 1.5f
        val rad = ang * PI.toFloat() / 180f
        val hx = px + len * 0.38f * cos(rad); val hy = py + len * 0.38f * sin(rad)
        c.save(); c.scale(sx, 1f)
        line.color = Color.rgb(255, 240, 215); line.strokeWidth = a * 0.17f; c.drawLine(a * 0.22f, a * 0.6f, hx, hy, line)   // her sleeve
        c.save(); c.translate(px, py); c.rotate(ang); drawTrumpet(c, len, a); c.restore()
        fill.color = SKIN; c.drawCircle(hx, hy, a * 0.09f, fill)
        c.restore()
        c.restore()
        return Pair(cx + sx * (px + len * cos(rad)), cy + py + len * sin(rad))
    }

    private fun drawWing(c: Canvas, side: Float, a: Float) {
        val bx = side * a * 0.18f; val by = a * 0.55f                    // where it joins her back
        val tipX = side * a * 1.45f; val tipY = -a * 0.35f
        val endX = side * a * 0.3f; val endY = a * 1.05f
        path.reset(); path.moveTo(bx, by)
        path.cubicTo(side * a * 0.5f, -a * 0.5f, side * a * 1.2f, -a * 0.75f, tipX, tipY)
        // feathery scallops along the lower edge, back to the shoulder
        var x0 = tipX; var y0 = tipY
        for (k in 1..4) {
            val f = k / 4f
            val x1 = tipX + (endX - tipX) * f; val y1 = tipY + (endY - tipY) * f
            path.quadTo((x0 + x1) / 2 + side * a * 0.12f, (y0 + y1) / 2 + a * 0.18f, x1, y1)
            x0 = x1; y0 = y1
        }
        path.close()
        fill.color = Color.WHITE; fill.shader = LinearGradient(bx, by, tipX, tipY, Color.rgb(228, 236, 255), Color.WHITE, Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null
        line.color = Color.argb(150, 190, 200, 230); line.strokeWidth = a * 0.03f
        c.drawPath(path, line)
        line.color = Color.argb(90, 150, 170, 210)
        for (k in 1..3) { val f = k / 4f; c.drawLine(side * a * 0.35f, a * 0.35f, tipX + (endX - tipX) * f, tipY + (endY - tipY) * f + a * 0.05f, line) }
    }

    /** A golden trumpet along the x axis: mouthpiece at (0, 0), bell at ([len], 0). */
    private fun drawTrumpet(c: Canvas, len: Float, a: Float) {
        line.color = GOLD; line.strokeWidth = a * 0.08f
        c.drawLine(0f, 0f, len * 0.8f, 0f, line)
        line.strokeWidth = a * 0.05f
        oval.set(len * 0.28f, -a * 0.02f, len * 0.62f, a * 0.17f); c.drawRoundRect(oval, a * 0.08f, a * 0.08f, line)
        fill.shader = null; fill.color = GOLD_DARK
        for (k in 0..2) c.drawRect(len * (0.38f + k * 0.07f), -a * 0.13f, len * (0.38f + k * 0.07f) + a * 0.05f, 0f, fill)
        path.reset(); path.moveTo(len * 0.72f, -a * 0.04f); path.quadTo(len * 0.92f, -a * 0.05f, len, -a * 0.25f)
        path.lineTo(len, a * 0.25f); path.quadTo(len * 0.92f, a * 0.05f, len * 0.72f, a * 0.04f); path.close()
        fill.color = Color.WHITE; fill.shader = LinearGradient(len * 0.72f, 0f, len, 0f, GOLD, Color.rgb(255, 245, 170), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null
        line.color = Color.rgb(255, 250, 200); line.strokeWidth = a * 0.05f; c.drawLine(len, -a * 0.25f, len, a * 0.25f, line)
        fill.color = Color.WHITE; fill.alpha = (180 * (0.5f + 0.5f * sin(clock * 6f))).toInt()
        star(c, len * 0.95f, -a * 0.15f, a * 0.12f)
    }

    private fun drawNotes(c: Canvas, dt: Float) {
        fill.shader = null
        val it = notes.iterator()
        while (it.hasNext()) {
            val n = it.next()
            n.life -= dt
            if (n.life <= 0f) { it.remove(); continue }
            n.x += n.vx * dt; n.y += n.vy * dt
            val al = (255 * min(1f, n.life / 0.5f)).toInt()
            val s = n.size
            fill.color = n.color; fill.alpha = al
            line.color = n.color; line.alpha = al; line.strokeWidth = s * 0.12f
            c.save(); c.translate(n.x, n.y); c.rotate(-15f + sin(clock * 4f + s) * 10f)
            oval.set(-s * 0.32f, -s * 0.2f, s * 0.32f, s * 0.2f); c.drawOval(oval, fill)          // the note's head
            c.drawLine(s * 0.28f, 0f, s * 0.28f, -s * 1.0f, line)                                // its stem
            if (n.double) {                                                                       // a pair, joined
                oval.offset(s * 0.75f, -s * 0.2f); c.drawOval(oval, fill)
                c.drawLine(s * 1.03f, -s * 0.2f, s * 1.03f, -s * 1.2f, line)
                line.strokeWidth = s * 0.2f; c.drawLine(s * 0.28f, -s * 1.0f, s * 1.03f, -s * 1.2f, line)
            } else c.drawLine(s * 0.28f, -s * 1.0f, s * 0.6f, -s * 0.7f, line)                  // its flag
            c.restore()
        }
        if (notes.size > 120) notes.subList(0, notes.size - 120).clear()
    }

    // ---------- the gingerbread man ----------

    private fun drawGingerbread(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        val p = t / e.kind.seconds
        val g = h * 0.16f
        val right = e.dir > 0
        val x = if (right) -g + p * (w + 2 * g) else w + g - p * (w + 2 * g)
        val ground = h - depthAt(x, w) * h + g * 0.03f                  // running along the top of the snow
        val phase = clock * 13f
        c.save()
        c.translate(x, ground - abs(sin(phase)) * g * 0.09f)
        if (!right) c.scale(-1f, 1f)
        c.rotate(8f)                                                     // leaning into the run
        drawGingerbreadMan(c, g, phase)
        c.restore()
        if (p in 0.3f..0.7f) bubble(c, "Can't catch me!", x, ground - g * 1.35f, g * 0.2f, 0f, (255 * min(1f, min(p - 0.3f, 0.7f - p) / 0.05f)).toInt())
        // a little snow kicked up behind
        if (rnd.nextFloat() < 0.5f) puffs += Puff(x - e.dir * g * 0.15f, ground, -e.dir * (20f + rnd.nextFloat() * 50f) * dp,
            -(20f + rnd.nextFloat() * 40f) * dp, 0.5f + rnd.nextFloat() * 0.4f, (1f + rnd.nextFloat() * 1.5f) * dp)
    }

    /** A running gingerbread man, feet at (0, 0), facing right, [g] tall. */
    private fun drawGingerbreadMan(c: Canvas, g: Float, phase: Float) {
        val swing = sin(phase)
        val feet = listOf(-g * 0.07f + swing * g * 0.2f to -g * 0.03f, g * 0.07f - swing * g * 0.2f to -g * 0.03f)
        val hands = listOf(g * 0.28f to -g * 0.66f - swing * g * 0.18f, -g * 0.28f to -g * 0.66f + swing * g * 0.18f)
        // legs and arms, swinging as he runs
        line.color = GINGER; line.strokeWidth = g * 0.15f
        c.drawLine(-g * 0.07f, -g * 0.36f, feet[0].first, feet[0].second, line)
        c.drawLine(g * 0.07f, -g * 0.36f, feet[1].first, feet[1].second, line)
        for ((hx, hy) in hands) c.drawLine(0f, -g * 0.66f, hx, hy, line)
        // body and head
        fill.shader = null; fill.color = GINGER
        oval.set(-g * 0.17f, -g * 0.78f, g * 0.17f, -g * 0.3f); c.drawRoundRect(oval, g * 0.13f, g * 0.13f, fill)
        c.drawCircle(0f, -g * 0.92f, g * 0.19f, fill)
        // white icing: squiggles at his hands and feet, eyes and a smile
        line.color = Color.WHITE; line.strokeWidth = g * 0.025f
        for ((ex, ey) in feet) zigzag(c, ex, ey - g * 0.05f, g * 0.07f)
        for ((ex, ey) in hands) zigzag(c, ex * 0.85f, ey, g * 0.06f)
        fill.color = Color.WHITE; c.drawCircle(-g * 0.065f, -g * 0.95f, g * 0.032f, fill); c.drawCircle(g * 0.065f, -g * 0.95f, g * 0.032f, fill)
        fill.color = Color.rgb(50, 25, 10); c.drawCircle(-g * 0.058f, -g * 0.947f, g * 0.015f, fill); c.drawCircle(g * 0.072f, -g * 0.947f, g * 0.015f, fill)
        oval.set(-g * 0.08f, -g * 0.93f, g * 0.08f, -g * 0.82f); c.drawArc(oval, 20f, 140f, false, line)
        // pink icing cheeks, gumdrop buttons
        fill.color = Color.argb(160, 255, 140, 170); c.drawCircle(-g * 0.12f, -g * 0.87f, g * 0.03f, fill); c.drawCircle(g * 0.12f, -g * 0.87f, g * 0.03f, fill)
        for ((k, col) in listOf(Color.rgb(230, 30, 50), Color.rgb(30, 170, 80), Color.rgb(230, 30, 50)).withIndex()) {
            fill.color = col; c.drawCircle(0f, -g * (0.67f - k * 0.12f), g * 0.035f, fill)
        }
    }

    /** A little icing squiggle. */
    private fun zigzag(c: Canvas, x: Float, y: Float, half: Float) {
        path.reset(); path.moveTo(x - half, y - half * 0.4f)
        for (k in 1..4) path.lineTo(x - half + k * half / 2, y + if (k % 2 == 1) half * 0.4f else -half * 0.4f)
        c.drawPath(path, line)
    }

    // ---------- presents popping up out of the snow ----------

    private fun drawPresents(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        val r = Random(e.seed)
        for (i in 0 until 4) {
            val x = w * (0.14f + 0.72f * (i + 0.2f + r.nextFloat() * 0.6f) / 4f)
            val b = h * (0.095f + r.nextFloat() * 0.04f)
            val box = PRESENT_COLOURS[r.nextInt(PRESENT_COLOURS.size)]
            val ribbon = RIBBONS[r.nextInt(RIBBONS.size)]
            val lt = t - i * 0.35f
            if (lt < 0f) continue
            val up = when {
                lt < 0.55f -> backOut(lt / 0.55f)
                lt > 4.6f -> 1f - ((lt - 4.6f) / 0.6f).coerceIn(0f, 1f).pow(2)    // sinking back into the snow
                else -> 1f
            }
            if (up <= 0f) continue
            val bottom = h - depthAt(x, w) * h + b * 0.15f + (1f - up) * b * 1.3f
            val wiggle = if (lt in 0.7f..1.45f) sin((lt - 0.7f) * 30f) * 7f * (1.45f - lt) / 0.75f else 0f
            // the lid pops off, spins up, and lands again
            val lu = ((lt - 1.5f) / 0.8f).coerceIn(0f, 1f)
            val lift = 4f * lu * (1f - lu) * b * 1.3f
            if (lt >= 1.5f && !e.popped[i]) { e.popped[i] = true; burst(x, bottom - b * 1.1f, b) }
            c.save(); c.rotate(wiggle, x, bottom)
            drawPresent(c, x, bottom, b, box, ribbon, lift, sin(lu * PI.toFloat()) * 25f * (if (i % 2 == 0) 1f else -1f))
            c.restore()
        }
    }

    private fun drawPresent(c: Canvas, x: Float, bottom: Float, b: Float, box: Int, ribbon: Int, lift: Float, lidTurn: Float) {
        fill.shader = null
        // the box: shaded down one side, polka dots, a ribbon
        fill.color = box; c.drawRect(x - b / 2, bottom - b, x + b / 2, bottom, fill)
        fill.color = Color.argb(110, 255, 255, 255)
        for (row in 0..1) for (col in 0..1) c.drawCircle(x + (if (col == 0) -0.29f else 0.29f) * b, bottom - b * (0.3f + row * 0.4f), b * 0.06f, fill)
        fill.color = Color.argb(50, 0, 0, 0); c.drawRect(x + b * 0.25f, bottom - b, x + b / 2, bottom, fill)
        fill.color = ribbon; c.drawRect(x - b * 0.08f, bottom - b, x + b * 0.08f, bottom, fill)
        // the lid with its bow
        val lidY = bottom - b - lift
        c.save(); c.rotate(lidTurn, x, lidY)
        fill.color = box; c.drawRect(x - b * 0.56f, lidY - b * 0.2f, x + b * 0.56f, lidY, fill)
        fill.color = Color.argb(45, 255, 255, 255); c.drawRect(x - b * 0.56f, lidY - b * 0.2f, x + b * 0.56f, lidY - b * 0.14f, fill)
        fill.color = ribbon; c.drawRect(x - b * 0.08f, lidY - b * 0.2f, x + b * 0.08f, lidY, fill)
        for (side in intArrayOf(-1, 1)) {
            val ox = x + side * b * 0.16f; val oy = lidY - b * 0.3f
            c.save(); c.rotate(-side * 25f, ox, oy)
            oval.set(ox - b * 0.15f, oy - b * 0.09f, ox + b * 0.15f, oy + b * 0.09f); c.drawOval(oval, fill)
            c.restore()
        }
        c.drawCircle(x, lidY - b * 0.24f, b * 0.07f, fill)
        c.restore()
    }

    /** Confetti and stars bursting out of an opened present. */
    private fun burst(x: Float, y: Float, b: Float) {
        repeat(26) {
            val ang = (-PI / 2 + (rnd.nextFloat() - 0.5f) * 2.2f).toFloat(); val sp = (120f + rnd.nextFloat() * 260f) * dp
            sparks += Spark(x, y, cos(ang) * sp, sin(ang) * sp, 1.2f + rnd.nextFloat() * 0.8f, CONFETTI[rnd.nextInt(CONFETTI.size)],
                b * (0.06f + rnd.nextFloat() * 0.05f), fall = 420f * dp, confetti = true, spin = rnd.nextFloat() * 360f)
        }
        repeat(8) {
            val ang = (-PI / 2 + (rnd.nextFloat() - 0.5f) * 1.4f).toFloat(); val sp = (80f + rnd.nextFloat() * 160f) * dp
            sparks += Spark(x, y, cos(ang) * sp, sin(ang) * sp, 1.4f + rnd.nextFloat() * 0.5f, if (rnd.nextBoolean()) GOLD else Color.WHITE,
                b * (0.1f + rnd.nextFloat() * 0.08f), fall = 150f * dp)
        }
    }

    // ---------- a forest of Christmas trees ----------

    private fun drawTrees(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        val r = Random(e.seed)
        val n = 9
        val xs = FloatArray(n) { w * (it + 0.5f + (r.nextFloat() - 0.5f) * 0.6f) / n }
        val hs = FloatArray(n) { h * (if (it % 2 == 1) 0.2f + r.nextFloat() * 0.08f else 0.27f + r.nextFloat() * 0.12f) }
        val delays = FloatArray(n) { r.nextFloat() * 0.7f }
        val seeds = IntArray(n) { r.nextInt() }
        // every other tree stands further back (smaller, darker), and is drawn first
        for (i in (0 until n).sortedBy { if (it % 2 == 1) 0 else 1 }) {
            val d = delays[i]
            val grow = backOut(((t - d) / 1.2f).coerceIn(0f, 1f)) * (1f - smooth((t - 9.2f - d * 0.5f) / 1.1f))
            if (grow <= 0.01f) continue
            val deco = ((t - 2.0f - d * 0.6f) / 2.6f).coerceIn(0f, 1f)          // getting decorated, bit by bit
            val base = h - depthAt(xs[i], w) * h * 0.5f + hs[i] * 0.03f          // its foot buried in the snow
            drawTree(c, xs[i], base, hs[i], grow, i % 2 == 1, deco, seeds[i])
            if (deco >= 0.88f && !e.popped[i]) { e.popped[i] = true; starBurst(xs[i], base - hs[i] * 1.02f, hs[i]) }   // its star lands
        }
    }

    /** A Christmas tree [th] tall standing at (x, base), grown to [scale]; [deco] 0..1 how far it's been decorated. */
    private fun drawTree(c: Canvas, x: Float, base: Float, th: Float, scale: Float, back: Boolean, deco: Float, seed: Int) {
        val r = Random(seed)
        c.save(); c.translate(x, base); c.scale(scale, scale)
        fill.shader = null
        fill.color = Color.rgb(105, 66, 34); c.drawRect(-th * 0.05f, -th * 0.13f, th * 0.05f, th * 0.03f, fill)    // trunk
        val dark = if (back) Color.rgb(20, 92, 48) else Color.rgb(26, 122, 60)
        val light = if (back) Color.rgb(38, 120, 66) else Color.rgb(60, 168, 90)
        val wid = th * 0.66f
        for (tier in 0 until 3) {
            val bottom = -th * (0.1f + tier * 0.25f)
            val top = bottom - th * 0.42f
            val half = wid * (0.5f - tier * 0.12f)
            val sc = 4 - tier                                         // scallops along the bottom of the branches
            val dip = th * 0.035f
            path.reset(); path.moveTo(0f, top); path.lineTo(half, bottom)
            for (k in 1..sc) path.quadTo(half - 2 * half * (k - 0.5f) / sc, bottom + dip * 2, half - 2 * half * k / sc, bottom)
            path.close()
            fill.color = Color.WHITE; fill.shader = LinearGradient(-half, 0f, half, 0f, light, dark, Shader.TileMode.CLAMP)
            c.drawPath(path, fill); fill.shader = null
            // snow on the branch tips
            fill.color = Color.argb(235, 255, 255, 255)
            for (k in 1..sc) {
                val xm = half - 2 * half * (k - 0.5f) / sc
                oval.set(xm - half / sc * 0.7f, bottom + dip * 0.2f, xm + half / sc * 0.7f, bottom + dip * 1.4f); c.drawOval(oval, fill)
            }
            // a tinsel garland swooping across, drawn on as the tree is decorated, with little twinkling lights on it
            val gp = ((deco - tier * 0.15f) / 0.3f).coerceIn(0f, 1f)
            if (gp > 0f) {
                val gy = bottom - (bottom - top) * 0.3f
                val gx0 = -half * 0.78f; val gx1 = half * 0.72f
                fun gyAt(f: Float) = gy - (bottom - top) * 0.18f * f + sin(f * PI.toFloat() * 2) * th * 0.02f
                line.color = if (tier % 2 == 0) GOLD else Color.rgb(230, 230, 245); line.strokeWidth = th * 0.016f
                val steps = 14
                var px = gx0; var py = gyAt(0f)
                for (k in 1..(steps * gp).toInt()) {
                    val f = k / steps.toFloat(); val nx = gx0 + (gx1 - gx0) * f; val ny = gyAt(f)
                    c.drawLine(px, py, nx, ny, line); px = nx; py = ny
                }
                if (deco > 0.6f) for (k in 1 until steps step 2) {
                    val f = k / steps.toFloat()
                    if (f > gp) break
                    val tw = 0.5f + 0.5f * sin(clock * 6f + k * 1.9f + tier)
                    fill.color = TREE_LIGHTS[(k + tier) % TREE_LIGHTS.size]; fill.alpha = (120 + 135 * tw).toInt()
                    c.drawCircle(gx0 + (gx1 - gx0) * f, gyAt(f), th * 0.014f * (0.8f + 0.4f * tw), fill)
                }
            }
            // baubles popping on one by one (low on each tier, where the next tier up doesn't hide them)
            repeat(3) { k ->
                val v = if (tier < 2) 0.62f + r.nextFloat() * 0.3f else 0.4f + r.nextFloat() * 0.5f
                val u = (r.nextFloat() * 1.6f - 0.8f) * v
                val col = BAUBLES[r.nextInt(BAUBLES.size)]
                val pop = backOut(((deco - (0.15f + (tier * 3 + k) / 9f * 0.65f)) / 0.08f).coerceIn(0f, 1f))
                if (pop <= 0f) return@repeat
                val bx = u * half; val by = top + v * (bottom - top); val br = th * 0.034f * pop
                fill.color = col; c.drawCircle(bx, by, br, fill)
                fill.color = Color.argb(170, 255, 255, 255); c.drawCircle(bx - br * 0.35f, by - br * 0.35f, br * 0.3f, fill)
                fill.color = GOLD_DARK; c.drawRect(bx - br * 0.25f, by - br * 1.15f, bx + br * 0.25f, by - br * 0.85f, fill)
            }
        }
        // the star on top, glowing
        val sp = backOut(((deco - 0.85f) / 0.12f).coerceIn(0f, 1f))
        if (sp > 0f) {
            val sy = -th * 1.02f; val sr = th * 0.075f * sp
            fill.color = Color.WHITE
            fill.shader = RadialGradient(0f, sy, sr * 2.4f, Color.argb(150, 255, 230, 120), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(0f, sy, sr * 2.4f, fill); fill.shader = null
            fill.color = GOLD; star5(c, 0f, sy, sr, sr * 0.45f, sin(clock * 2f) * 8f)
        }
        c.restore()
    }

    /** A five-pointed star. */
    private fun star5(c: Canvas, x: Float, y: Float, outer: Float, inner: Float, turn: Float) {
        path.reset()
        for (k in 0 until 10) {
            val a = ((-90f + turn + k * 36f) * PI / 180).toFloat(); val rr = if (k % 2 == 0) outer else inner
            if (k == 0) path.moveTo(x + cos(a) * rr, y + sin(a) * rr) else path.lineTo(x + cos(a) * rr, y + sin(a) * rr)
        }
        path.close(); c.drawPath(path, fill)
    }

    private fun starBurst(x: Float, y: Float, size: Float) {
        repeat(14) {
            val a = rnd.nextFloat() * 6.28f; val sp = (60f + rnd.nextFloat() * 140f) * dp
            sparks += Spark(x, y, cos(a) * sp, sin(a) * sp, 0.8f + rnd.nextFloat() * 0.6f, if (rnd.nextBoolean()) GOLD else Color.WHITE,
                size * (0.03f + rnd.nextFloat() * 0.03f), fall = 60f * dp)
        }
    }

    // ---------- golden bells swinging down from the top ----------

    private fun drawBells(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        if (!e.sounded && t >= BELL_START - FestiveSound.CHIME_START) { e.sounded = true; sound?.chimes() }
        // down they come, each rings once (highest first), they settle, and back up they go
        val lastStrike = BELL_START + (FestiveSound.CHIME_STRIKES - 1) * FestiveSound.CHIME_GAP
        val drop = easeOut((t / 1.1f).coerceIn(0f, 1f)) * (1f - easeIn(((t - (lastStrike + 1.4f)) / 1.1f).coerceIn(0f, 1f)))
        val ringing = ((t - 0.8f) / 0.4f).coerceIn(0f, 1f) * (1f - ((t - (lastStrike + 0.3f)) / 0.8f).coerceIn(0f, 1f))
        val b = min(w, h) * 0.11f
        for (i in 0 until 4) {
            val x = w * (0.2f + 0.2f * i)
            val rope = h * (0.08f + 0.07f * ((i * 5) % 3))                    // ribbons of different lengths
            val ay = -(rope + b * 1.6f) * (1f - drop)                          // the whole thing slides down from above
            // each bell swings so it's at the top of its swing as it strikes (the bells take turns, highest first)
            val phase = 2f * PI.toFloat() * (t - (BELL_START + i * FestiveSound.CHIME_GAP)) / (4 * FestiveSound.CHIME_GAP)
            val angle = 22f * ringing * cos(phase) + 3f * sin(clock * 1.7f + i)
            c.save(); c.translate(x, ay); c.rotate(angle)
            line.color = Color.rgb(200, 20, 40); line.strokeWidth = b * 0.12f
            c.drawLine(0f, 0f, 0f, rope, line)
            c.translate(0f, rope)
            drawBell(c, b, angle)
            drawBow(c, b)
            c.restore()
            // each time it strikes: rings of sound and a few sparkles
            val rad = angle * PI.toFloat() / 180f
            val bx = x - sin(rad) * (rope + b * 0.6f); val by = ay + cos(rad) * (rope + b * 0.6f)
            for (k in 0 until FestiveSound.CHIME_STRIKES) {
                if (k % 4 != i) continue
                val since = t - (BELL_START + k * FestiveSound.CHIME_GAP)
                if (since < 0f || since > 0.45f) continue
                if (!e.popped[k]) { e.popped[k] = true; starBurst(bx, by + b * 0.5f, b * 3f) }
                line.color = GOLD; line.alpha = (255 * (1f - since / 0.45f)).toInt(); line.strokeWidth = b * 0.06f
                for (ring in 0..1) {
                    val rr = b * (0.9f + since * 2.2f + ring * 0.35f)
                    oval.set(bx - rr, by - rr, bx + rr, by + rr)
                    c.drawArc(oval, -35f, 70f, false, line); c.drawArc(oval, 145f, 70f, false, line)
                }
            }
        }
    }

    /** A golden bell hanging from (0, 0), [b] across; its clapper swings the other way to [swing] degrees. */
    private fun drawBell(c: Canvas, b: Float, swing: Float) {
        fill.shader = null; fill.color = Color.rgb(150, 100, 20)
        c.drawCircle(-sin(swing * PI.toFloat() / 180f) * b * 0.35f, b * 1.12f, b * 0.11f, fill)
        path.reset()
        path.moveTo(-b * 0.2f, b * 0.08f)
        path.cubicTo(-b * 0.52f, b * 0.12f, -b * 0.44f, b * 0.78f, -b * 0.64f, b * 1.02f)
        path.quadTo(0f, b * 1.16f, b * 0.64f, b * 1.02f)
        path.cubicTo(b * 0.44f, b * 0.78f, b * 0.52f, b * 0.12f, b * 0.2f, b * 0.08f)
        path.quadTo(0f, -b * 0.04f, -b * 0.2f, b * 0.08f)
        path.close()
        fill.color = Color.WHITE
        fill.shader = LinearGradient(-b * 0.6f, 0f, b * 0.6f, 0f, intArrayOf(Color.rgb(255, 236, 150), Color.rgb(245, 190, 50), Color.rgb(190, 125, 20)), null, Shader.TileMode.CLAMP)
        c.drawPath(path, fill); fill.shader = null
        fill.color = Color.rgb(215, 150, 30); oval.set(-b * 0.66f, b * 0.97f, b * 0.66f, b * 1.1f); c.drawOval(oval, fill)
        fill.color = Color.argb(140, 255, 255, 255); oval.set(-b * 0.36f, b * 0.2f, -b * 0.24f, b * 0.8f); c.drawOval(oval, fill)
    }

    /** A red bow with holly leaves and berries, at (0, 0). */
    private fun drawBow(c: Canvas, b: Float) {
        hollyLeaf(c, 0f, 0f, b * 0.55f, -18f); hollyLeaf(c, 0f, 0f, b * 0.55f, -162f)
        fill.shader = null; fill.color = Color.rgb(220, 25, 45)
        for (s in intArrayOf(-1, 1)) {
            c.save(); c.rotate(-s * 20f, s * b * 0.2f, -b * 0.02f)
            oval.set(s * b * 0.2f - b * 0.18f, -b * 0.13f, s * b * 0.2f + b * 0.18f, b * 0.09f); c.drawOval(oval, fill)
            c.restore()
        }
        c.drawCircle(0f, 0f, b * 0.09f, fill)
        for ((bx, by) in listOf(-b * 0.06f to b * 0.13f, b * 0.06f to b * 0.14f)) {
            fill.color = Color.rgb(235, 20, 40); c.drawCircle(bx, by, b * 0.055f, fill)
            fill.color = Color.argb(170, 255, 255, 255); c.drawCircle(bx - b * 0.015f, by - b * 0.015f, b * 0.015f, fill)
        }
    }

    // ---------- holly drifting down ----------

    private fun drawHolly(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        val r = Random(e.seed)
        repeat(7) { i ->
            val start = r.nextFloat() * 3f
            val fall = 6f + r.nextFloat() * 2f
            val x0 = w * (0.08f + r.nextFloat() * 0.84f)
            val s = h * (0.05f + r.nextFloat() * 0.04f)
            val spin = (r.nextFloat() - 0.5f) * 140f
            val p = (t - start) / fall
            if (p < 0f || p > 1f) return@repeat
            val y = -s * 2 + p * (h + s * 4)
            val x = x0 + sin(t * 1.3f + i * 1.7f) * w * 0.03f                     // swaying as it falls
            drawHollySprig(c, x, y, s, sin(t * 1.1f + i * 2f) * 25f + spin * p)
        }
    }

    /** A sprig of holly: three spiky leaves and three red berries, about [s] across. */
    private fun drawHollySprig(c: Canvas, x: Float, y: Float, s: Float, turn: Float) {
        c.save(); c.translate(x, y); c.rotate(turn)
        hollyLeaf(c, 0f, 0f, s, -30f); hollyLeaf(c, 0f, 0f, s, -150f); hollyLeaf(c, 0f, 0f, s * 0.85f, 85f)
        for ((bx, by) in listOf(-s * 0.1f to -s * 0.05f, s * 0.1f to -s * 0.06f, 0f to s * 0.1f)) {
            fill.shader = null; fill.color = Color.rgb(210, 15, 35); c.drawCircle(bx, by, s * 0.13f, fill)
            fill.color = Color.argb(180, 255, 255, 255); c.drawCircle(bx - s * 0.04f, by - s * 0.04f, s * 0.035f, fill)
        }
        c.restore()
    }

    /** One spiky holly leaf from (x, y), [len] long, pointing [angle] degrees round from the right. */
    private fun hollyLeaf(c: Canvas, x: Float, y: Float, len: Float, angle: Float) {
        val wd = len * 0.32f
        c.save(); c.translate(x, y); c.rotate(angle)
        path.reset(); path.moveTo(0f, 0f)
        val at = floatArrayOf(0.18f, 0.32f, 0.5f, 0.66f, 0.82f)                    // spikes and dips along each edge
        for ((k, f) in at.withIndex()) path.lineTo(len * f, if (k % 2 == 0) -wd else -wd * 0.55f)
        path.lineTo(len, 0f)
        for ((k, f) in at.reversed().withIndex()) path.lineTo(len * f, if (k % 2 == 0) wd else wd * 0.55f)
        path.close()
        fill.color = Color.WHITE
        fill.shader = LinearGradient(0f, -wd, 0f, wd, Color.rgb(40, 150, 70), Color.rgb(15, 95, 45), Shader.TileMode.CLAMP)
        c.drawPath(path, fill); fill.shader = null
        line.color = Color.argb(140, 150, 220, 160); line.strokeWidth = len * 0.04f
        c.drawLine(len * 0.05f, 0f, len * 0.9f, 0f, line)
        c.restore()
    }

    // ---------- a string of lights framing the picture ----------

    private fun drawFrameLights(c: Canvas, e: Event, t: Float, w: Float, h: Float) {
        val dur = e.kind.seconds
        val inset = min(w, h) * 0.03f
        val spacing = min(w, h) * 0.06f
        val ew = w - 2 * inset; val eh = h - 2 * inset
        val count = ((2 * ew + 2 * eh) / spacing).toInt()
        val head = (t / 1.6f).coerceIn(0f, 1f)                         // the string runs round from the top left...
        val tail = ((t - (dur - 1.6f)) / 1.6f).coerceIn(0f, 1f)        // ...and off again the same way at the end
        if (head <= tail) return
        val pattern = (t / 2.6f).toInt() % 3
        // the wire
        line.color = Color.rgb(20, 70, 30); line.strokeWidth = 2.5f * dp
        var px = Float.NaN; var py = 0f
        val steps = count * 3
        for (k in 0..steps) {
            val s = k / steps.toFloat()
            if (s < tail || s > head) { px = Float.NaN; continue }
            val p = framePoint(s, inset, ew, eh, spacing)
            if (!px.isNaN()) c.drawLine(px, py, p[0], p[1], line)
            px = p[0]; py = p[1]
        }
        // the bulbs, in all colours, chasing / twinkling / flashing in turn
        for (j in 0 until count) {
            val s = (j + 0.5f) / count
            if (s < tail || s > head) continue
            val p = framePoint(s, inset, ew, eh, spacing)
            val bright = when (pattern) {
                0 -> if ((j + (t * 7).toInt()) % 3 == 0) 1f else 0.35f
                1 -> 0.45f + 0.55f * (0.5f + 0.5f * sin(clock * 5f + j * 2.3f))
                else -> if ((j + (t * 2.5f).toInt()) % 2 == 0) 1f else 0.3f
            }
            val bx = p[0]; val by = p[1]; val nx = p[2]; val ny = p[3]
            drawBulb(c, bx, by, nx, ny, spacing * 0.4f, FRAME_COLOURS[j % FRAME_COLOURS.size], bright)
            if (bright > 0.9f && rnd.nextFloat() < 0.004f) sparks += Spark(bx + nx * spacing * 0.35f, by + ny * spacing * 0.35f, 0f, 0f, 0.5f, Color.WHITE, spacing * 0.3f)
        }
    }

    private val fp = FloatArray(4)
    private val glows = HashMap<Int, RadialGradient>()
    private val glowAt = Matrix()

    /** A soft coloured glow, brightest in the middle and fading out (one gradient per colour, moved into place). */
    private fun glow(c: Canvas, x: Float, y: Float, r: Float, col: Int, alpha: Int) {
        val shade = glows.getOrPut(col) {
            RadialGradient(0f, 0f, 1f, intArrayOf(col, Color.argb(90, Color.red(col), Color.green(col), Color.blue(col)), Color.argb(0, Color.red(col), Color.green(col), Color.blue(col))),
                floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        }
        glowAt.setScale(r, r); glowAt.postTranslate(x, y); shade.setLocalMatrix(glowAt)
        fill.color = Color.WHITE; fill.alpha = alpha.coerceIn(0, 255); fill.shader = shade
        c.drawCircle(x, y, r, fill)
        fill.shader = null
    }

    /** The point [s] (0..1) round the frame clockwise from the top left, and which way is inwards; the top edge swags. */
    private fun framePoint(s: Float, inset: Float, ew: Float, eh: Float, spacing: Float): FloatArray {
        var d = s * (2 * ew + 2 * eh)
        when {
            d < ew -> { fp[0] = inset + d; fp[1] = inset + abs(sin(d / (spacing * 3) * PI.toFloat())) * spacing * 0.45f; fp[2] = 0f; fp[3] = 1f }
            d < ew + eh -> { d -= ew; fp[0] = inset + ew; fp[1] = inset + d; fp[2] = -1f; fp[3] = 0f }
            d < 2 * ew + eh -> { d -= ew + eh; fp[0] = inset + ew - d; fp[1] = inset + eh; fp[2] = 0f; fp[3] = -1f }
            else -> { d -= 2 * ew + eh; fp[0] = inset; fp[1] = inset + eh - d; fp[2] = 1f; fp[3] = 0f }
        }
        return fp
    }

    /** A Christmas light bulb on the wire at (x, y), pointing inwards (nx, ny), glowing [bright] 0..1. */
    private fun drawBulb(c: Canvas, x: Float, y: Float, nx: Float, ny: Float, r: Float, col: Int, bright: Float) {
        fill.shader = null
        glow(c, x + nx * r * 1.05f, y + ny * r * 1.05f, r * 2.2f, col, (230 * bright * bright).toInt())
        c.save(); c.translate(x, y); c.rotate((atan2(-nx, ny) * 180 / PI).toFloat())
        fill.color = Color.rgb(25, 60, 30); c.drawRect(-r * 0.32f, -r * 0.1f, r * 0.32f, r * 0.45f, fill)    // socket
        val k = 0.35f + 0.65f * bright
        fill.color = Color.rgb((Color.red(col) * k).toInt(), (Color.green(col) * k).toInt(), (Color.blue(col) * k).toInt())
        oval.set(-r * 0.5f, r * 0.35f, r * 0.5f, r * 1.75f); c.drawOval(oval, fill)
        fill.color = Color.argb((160 * bright).toInt(), 255, 255, 255); oval.set(-r * 0.18f, r * 0.6f, r * 0.05f, r * 1.2f); c.drawOval(oval, fill)
        c.restore()
    }

    // ---------- bits and pieces ----------

    private fun drawSparks(c: Canvas, dt: Float) {
        fill.shader = null
        val it = sparks.iterator()
        while (it.hasNext()) {
            val s = it.next()
            s.life -= dt
            if (s.life <= 0f) { it.remove(); continue }
            s.vy += s.fall * dt
            s.x += s.vx * dt; s.y += s.vy * dt
            fill.color = s.color; fill.alpha = (255 * (s.life / 1.8f).coerceIn(0f, 1f)).toInt()
            if (s.confetti) {
                c.save(); c.rotate(s.spin + clock * 400f, s.x, s.y)
                c.drawRect(s.x - s.size, s.y - s.size * 0.5f, s.x + s.size, s.y + s.size * 0.5f, fill)
                c.restore()
            } else star(c, s.x, s.y, s.size * (0.7f + 0.3f * sin(clock * 10f + s.x)))
        }
        if (sparks.size > 500) sparks.subList(0, sparks.size - 500).clear()
    }

    /** Words in a cartoon font, white with a red outline, kept at [angle] (to undo any turning of the canvas). */
    private fun bubble(c: Canvas, words: String, x: Float, y: Float, size: Float, angle: Float, alpha: Int = 255) {
        c.save(); c.translate(x, y); c.rotate(angle)
        text.textSize = size
        text.style = Paint.Style.STROKE; text.strokeWidth = size * 0.2f; text.color = SANTA_RED; text.alpha = alpha
        c.drawText(words, 0f, size * 0.35f, text)
        text.style = Paint.Style.FILL; text.color = Color.WHITE; text.alpha = alpha
        c.drawText(words, 0f, size * 0.35f, text)
        c.restore()
    }

    /** A four-pointed twinkle. */
    private fun star(c: Canvas, x: Float, y: Float, r: Float) {
        val t = r * 0.25f
        path.reset()
        path.moveTo(x, y - r); path.quadTo(x + t, y - t, x + r, y); path.quadTo(x + t, y + t, x, y + r)
        path.quadTo(x - t, y + t, x - r, y); path.quadTo(x - t, y - t, x, y - r); path.close()
        c.drawPath(path, fill)
    }

    private companion object {
        const val FLAKES = 160
        const val BINS = 120               // the drifts along the bottom, in this many slots
        const val MAX_DRIFT = 0.10f        // the settled snow never gets deeper than a tenth of the screen
        const val STEEP = 0.006f           // the steepest the drifts get from one slot to the next before snow slides off
        const val SLIDE = 0.35f            // how fast the drifts creep along in the wind, in slots a second
        const val WIND = 9f                // how fast the falling snow is blown sideways, in dp a second
        const val QUIET_MS = 8_000L        // a breather between one thing and the next
        const val BELL_START = 1.2f        // seconds into the bells when the first one strikes (once they've come down)
    }
}
