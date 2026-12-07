package tv.smartchannel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.FaceDetector
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * The Santa-hat effect (Santa mode, the third programmable button): Android's built-in face finder
 * (android.media.FaceDetector: no download, frontal faces only) looks at small snapshots of the picture, and HatView
 * draws a cartoon Santa hat on each face found.
 *
 * Two kinds of look run side by side:
 *  - scans: the whole snapshot searched for faces (about a fifth of a second each on the box), two at a time, so
 *    new faces get their hats several times a second;
 *  - follow-ups ([Follower]): for faces already wearing hats, just a small square around each one searched again,
 *    many times quicker, so a hat keeps up as its face moves; these also work out how far the head is tilted.
 * Every look also checks whether the shot has changed, and if it has, every hat goes at once.
 *
 * The video has to play into a TextureView for its picture to be readable, so PlayerActivity switches to one only
 * while Santa mode is on. The snow and the rest of Santa mode are drawn on a layer above it, so the finder never sees them.
 */
class SantaHats(private val texture: TextureView, private val hats: HatView) {
    @Volatile private var running = false
    private val main = Handler(Looper.getMainLooper())

    private val looksTaken = AtomicLong()                  // numbers every snapshot, so an older look never undoes a newer one
    private var lastShot: IntArray? = null; private var lastShotNo = 0L
    // how quick it is on this box, noted once in the log
    private val scans = AtomicInteger(); private val scanMs = AtomicLong()
    private val follows = AtomicInteger(); private val followMs = AtomicLong()
    @Volatile private var noted = false

    fun start() {
        running = true
        repeat(SCANNERS) { i ->
            thread(name = "santa-scan$i", isDaemon = true) {
                Thread.sleep(i * 120L)                        // staggered, so their looks interleave
                guarded { scanLoop() }
            }
        }
        thread(name = "santa-follow", isDaemon = true) { guarded { followLoop() } }
    }

    fun stop() { running = false; main.post { hats.clear() } }

    private fun guarded(work: () -> Unit) { runCatching(work).onFailure { Engine.note("santa hats stopped: ${it.message}") } }

    /** Searches the whole picture for faces, over and over. */
    private fun scanLoop() {
        val snap = Snapper()
        val detector = FaceDetector(W, H, MAX_FACES)
        val faces = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
        val rgb = Bitmap.createBitmap(W, H, Bitmap.Config.RGB_565)    // the kind of picture the face finder needs
        val rgbCanvas = Canvas(rgb)
        val mid = PointF()
        while (running) {
            val t0 = SystemClock.uptimeMillis()
            val look = snap.take()
            if (look == null) { Thread.sleep(100); continue }
            rgbCanvas.drawBitmap(snap.frame, 0f, 0f, null)
            val n = detector.findFaces(rgb, faces)
            val found = (0 until n).mapNotNull { faces[it] }.filter { it.confidence() >= MIN_CONFIDENCE }.map { f ->
                f.getMidPoint(mid)
                HatView.Face(mid.x / W, mid.y / H, f.eyesDistance() / W)       // as fractions of the picture
            }
            main.post { hats.scanned(found, look.no, look.cut) }
            scanMs.addAndGet(SystemClock.uptimeMillis() - t0); scans.incrementAndGet()
            report()
            val wait = SCAN_GAP_MS - (SystemClock.uptimeMillis() - t0)
            if (wait > 0) Thread.sleep(wait)
        }
    }

    /** Looks again, quickly, just around the faces that already have hats, so the hats keep up with them. */
    private fun followLoop() {
        val snap = Snapper()
        val follower = Follower()
        while (running) {
            val targets = hats.targets
            if (targets.isEmpty()) { Thread.sleep(40); continue }
            val t0 = SystemClock.uptimeMillis()
            val look = snap.take()
            if (look == null) { Thread.sleep(100); continue }
            if (look.cut) { main.post { hats.scanned(emptyList(), look.no, true) }; continue }
            val seen = targets.map { it.id to follower.follow(snap.frame, it) }
            main.post { hats.followed(seen, look.no) }
            followMs.addAndGet(SystemClock.uptimeMillis() - t0); follows.incrementAndGet()
            val wait = FOLLOW_GAP_MS - (SystemClock.uptimeMillis() - t0)
            if (wait > 0) Thread.sleep(wait)
        }
    }

    /** One snapshot's number, and whether the shot changed since the one before. */
    private class Look(val no: Long, val cut: Boolean)

    /** Takes snapshots for one thread, reusing the same pictures each time. */
    private inner class Snapper {
        val frame: Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        private val small = Bitmap.createBitmap(TW, TH, Bitmap.Config.ARGB_8888)
        private val smallCanvas = Canvas(small)
        private val smallRect = Rect(0, 0, TW, TH)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        fun take(): Look? {
            if (!grab(frame)) return null
            val no = looksTaken.incrementAndGet()
            // a tiny greyscale copy, to tell when the shot changes
            smallCanvas.drawBitmap(frame, null, smallRect, paint)
            val shot = IntArray(TW * TH)
            small.getPixels(shot, 0, TW, 0, 0, TW, TH)
            for (i in shot.indices) { val c = shot[i]; shot[i] = ((c shr 16 and 0xff) * 3 + (c shr 8 and 0xff) * 6 + (c and 0xff)) / 10 }
            val cut = synchronized(this@SantaHats) {
                val before = lastShot
                if (no > lastShotNo) { lastShot = shot; lastShotNo = no }
                before != null && changed(before, shot)
            }
            return Look(no, cut)
        }
    }

    /** True when the picture has changed so much since the last look that it must be a new shot. */
    private fun changed(a: IntArray, b: IntArray): Boolean {
        var sum = 0L
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum / a.size > CUT_LEVEL
    }

    /** Copies what's on screen into [into]; TextureView only hands its picture over on the main thread. */
    private fun grab(into: Bitmap): Boolean {
        var ok = false
        val done = CountDownLatch(1)
        main.post {
            ok = texture.isAvailable && runCatching { texture.getBitmap(into) }.isSuccess
            done.countDown()
        }
        return done.await(600, TimeUnit.MILLISECONDS) && ok
    }

    private fun report() {
        if (noted || scans.get() < 60) return
        noted = true
        val f = follows.get()
        val follow = if (f > 0) { val ms = followMs.get() / f; ", follow-up look $ms ms (about ${1000 / maxOf(ms, FOLLOW_GAP_MS)} a second)" } else ""
        Engine.note("santa hats: whole-picture look ${scanMs.get() / scans.get()} ms ($SCANNERS at a time)$follow")
    }

    companion object {
        const val W = 480                         // the snapshot size: small enough to be quick, big enough for faces
        const val H = 270
        const val MIN_CONFIDENCE = 0.42f          // a little above Android's own suggested 0.4: fewer faces seen in wallpaper
        private const val MAX_FACES = 4
        private const val SCANNERS = 2
        private const val SCAN_GAP_MS = 80L
        private const val FOLLOW_GAP_MS = 33L     // follow-ups at most about 30 times a second
        private const val TW = 32                 // the shot-change thumbnail
        private const val TH = 18
        private const val CUT_LEVEL = 30          // average change in brightness (0-255) that counts as a new shot
    }
}

/**
 * A quick second look around one face that already has a hat: a small square is cut out around it, turned upright by
 * the head's last known tilt, and searched for a face (much quicker than the whole picture). The slope of the eyes in
 * that square then says how much further the head is tilted. The built-in face finder doesn't report tilt itself.
 */
internal class Follower {
    private val detector = FaceDetector(C, C, 1)
    private val faces = arrayOfNulls<FaceDetector.Face>(1)
    private val crop = Bitmap.createBitmap(C, C, Bitmap.Config.RGB_565)
    private val canvas = Canvas(crop)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val px = IntArray(C * C)
    private val mid = PointF()

    /**
     * Where the face near [t] is now in [frame], and its tilt (null when the eyes are too unclear to judge); null if
     * not found. If it isn't found upright at its last tilt, it's tried turned a bit, one way this time and the other
     * way next time (a head tilting quickly; the face finder only copes with a little tilt). One extra try at most, to
     * keep follow-ups quick.
     */
    fun follow(frame: Bitmap, t: HatView.Target): HatView.Seen? {
        followAt(frame, t, t.tilt)?.let { return it }
        if (nextTurn.size > 64) nextTurn.clear()
        val turn = nextTurn[t.id] ?: TURN
        nextTurn[t.id] = -turn
        return followAt(frame, t, t.tilt + turn)
    }

    private val nextTurn = HashMap<Int, Float>()

    private fun followAt(frame: Bitmap, t: HatView.Target, tilt: Float): HatView.Seen? {
        val w = frame.width.toFloat(); val h = frame.height.toFloat()
        val e = t.eyes * w
        val side = (e * 5.5f).coerceIn(C / 2f, h)
        val rad = tilt * PI.toFloat() / 180f
        val sinT = sin(rad); val cosT = cos(rad)
        // the middle of the face: a little below the eyes ("below" as the head is tilted)
        val cx = t.x * w - sinT * e * 0.5f
        val cy = t.y * h + cosT * e * 0.5f
        val k = side / C
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.translate(C / 2f, C / 2f); canvas.scale(1 / k, 1 / k); canvas.rotate(-tilt); canvas.translate(-cx, -cy)
        canvas.drawBitmap(frame, 0f, 0f, paint)
        canvas.restore()
        if (detector.findFaces(crop, faces) < 1) return null
        val f = faces[0]?.takeIf { it.confidence() >= SantaHats.MIN_CONFIDENCE } ?: return null
        f.getMidPoint(mid)
        val ec = f.eyesDistance()
        // back to the snapshot: undo the scaling and the turn
        val ux = (mid.x - C / 2f) * k; val uy = (mid.y - C / 2f) * k
        val x = cx + ux * cosT - uy * sinT
        val y = cy + ux * sinT + uy * cosT
        val more = eyeSlope(mid.x, mid.y, ec)
        // the eyes' slope on top of the turn it was found at (no reading unless the eyes are clear: a face found only
        // by turning, without clear eyes, can be a misreading at the wrong angle)
        val tiltNow = if (more != null) tilt + more else null
        return HatView.Seen(x / w, y / h, ec * k / w, tiltNow, eyes = more != null)
    }

    /**
     * How much the eyes slope in the upright square, in degrees (clockwise is +): for each eye, the darkest band across
     * it (the eye itself, preferred over the eyebrow above it). Null when either eye isn't clear enough to judge.
     */
    private fun eyeSlope(mx: Float, my: Float, ec: Float): Float? {
        crop.getPixels(px, 0, C, 0, 0, C, C)
        val ys = FloatArray(2)
        for ((i, s) in intArrayOf(-1, 1).withIndex()) {
            val ex = mx + s * ec / 2
            val x0 = (ex - 0.22f * ec).toInt().coerceIn(0, C - 1); val x1 = (ex + 0.22f * ec).toInt().coerceIn(0, C - 1)
            val y0 = (my - 0.45f * ec).toInt().coerceIn(0, C - 1); val y1 = (my + 0.45f * ec).toInt().coerceIn(0, C - 1)
            if (x1 - x0 < 2 || y1 - y0 < 4) return null
            val n = y1 - y0 + 1
            val rows = FloatArray(n)
            var all = 0f
            for (y in y0..y1) {
                var sum = 0f
                for (x in x0..x1) sum += lum(px[y * C + x])
                rows[y - y0] = sum / (x1 - x0 + 1); all += rows[y - y0]
            }
            val mean = all / n
            var best = 0; var bestScore = Float.MAX_VALUE
            for (r in 0 until n) {
                val d = (y0 + r - my) / (0.45f * ec)
                val score = rows[r] + 25f * d * d
                if (score < bestScore) { bestScore = score; best = r }
            }
            if (mean - rows[best] < 10f) return null              // no clear dark band
            var off = 0f                                         // a little finer than a whole pixel
            if (best in 1 until n - 1) {
                val a = rows[best - 1]; val b = rows[best]; val c = rows[best + 1]
                val den = a - 2 * b + c
                if (den > 0.01f) off = (0.5f * (a - c) / den).coerceIn(-1f, 1f)
            }
            ys[i] = y0 + best + off
        }
        val deg = (atan2((ys[1] - ys[0]).toDouble(), ec.toDouble()) * 180 / PI).toFloat()
        return deg.takeIf { abs(it) <= 20f }                    // more than that in one go is a misreading
    }

    private fun lum(c: Int) = ((c shr 16 and 0xff) * 3 + (c shr 8 and 0xff) * 6 + (c and 0xff)) / 10f

    companion object {
        const val C = 128                         // the follow-up square, searched around one face
        private const val TURN = 12f              // degrees to try turning a face that wasn't found upright
    }
}

/**
 * Draws a Santa hat on each face. Each hat keeps its identity while its face is around (no popping out and back in),
 * glides smoothly (calm while the head is still, quick when it moves), changes size only gradually, tilts with the
 * head, and fades gently when the face goes.
 */
class HatView(ctx: Context) : View(ctx) {
    /** A face: the point between the eyes and the distance between them, as fractions of the picture's width/height. */
    data class Face(val x: Float, val y: Float, val eyes: Float)

    /** A follow-up look's finding: where the face is, its tilt in degrees (null if unknown), and whether both eyes showed clearly. */
    class Seen(val x: Float, val y: Float, val size: Float, val tilt: Float?, val eyes: Boolean)

    /** Where a hat's face was last seen, for the follow-up looks (read on their thread, written on the main one). */
    class Target(val id: Int, val x: Float, val y: Float, val eyes: Float, val tilt: Float)

    private class Track(val id: Int, f: Face, val bornNo: Long, now: Long) {
        var tx = f.x; var ty = f.y; var tt = 0f           // where the face was last seen, and its tilt
        private val sizes = FloatArray(5) { f.eyes }; private var sizeN = 0
        var te = f.eyes                                   // its size: the middle one of the last five whole-picture measurements
        var lastNo = bornNo
        var lastScan = now; var lastFollow = 0L; var lastEyes = 0L
        var lost = 0; var followable = false
        // A new hat only appears once its face is confirmed: found by two whole-picture looks and with clear eyes in
        // a follow-up, or by three whole-picture looks. One-off sightings (a pattern that looks like a face for a
        // moment) never get a hat.
        var hits = 1; var eyesOnce = false; var confirmed = false
        fun confirm() { if (!confirmed && hits >= 2 && (eyesOnce || hits >= 3)) confirmed = true }
        var alpha = 0f
        val sx = Smooth(1.5f, 10f); val sy = Smooth(1.5f, 10f); val se = Smooth(0.6f, 2f); val st = Smooth(1f, 0.02f)
        var x = f.x; var y = f.y; var e = f.eyes; var tilt = 0f

        fun addSize(v: Float) { sizes[sizeN++ % sizes.size] = v; te = sizes.sorted()[sizes.size / 2] }

        // Mostly the whole-picture looks keep a hat up: a follow-up can mistake a bit of background for a face. While
        // follow-ups still find it, a hat stays up to a second after the last whole-picture sighting (a face turning a
        // little), and up to four while they can also see both eyes clearly (a tilted head, which the whole-picture
        // look can't find); otherwise under half a second.
        fun shown(now: Long) = confirmed && (now - lastScan < 450 ||
            (followable && now - lastFollow < 200 && (now - lastScan < 1000 || (now - lastEyes < 300 && now - lastScan < 4000))))
        fun lastSeen() = max(lastScan, lastFollow)
    }

    /** Smooths a wobbly reading: steady when it's barely moving, keeping up when it moves fast (a "one-euro" filter). */
    private class Smooth(private val minCutoff: Float, private val beta: Float) {
        private var v = Float.NaN; private var speed = 0f
        fun step(target: Float, dt: Float): Float {
            if (v.isNaN()) { v = target; return v }
            speed += alpha(1f, dt) * ((target - v) / dt - speed)
            v += alpha(minCutoff + beta * abs(speed), dt) * (target - v)
            return v
        }
        private fun alpha(cutoff: Float, dt: Float) = 1f / (1f + 1f / (2f * PI.toFloat() * cutoff * dt))
    }

    private val tracks = mutableListOf<Track>()
    private var nextId = 1
    private var clearedNo = 0L                  // looks taken before the last shot change are out of date
    private var lastDraw = 0L
    @Volatile var targets: List<Target> = emptyList(); private set

    private val red = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 60, 0, 10) }
    private val fur = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()

    fun clear() { tracks.clear(); publish(SystemClock.uptimeMillis()); invalidate() }

    /** The whole picture was searched: [found] are all the faces in look [no]; [cut] = the shot changed, so the old hats go. */
    fun scanned(found: List<Face>, no: Long, cut: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (cut && no > clearedNo) { tracks.clear(); clearedNo = no }
        if (no < clearedNo) return                                   // taken before the shot changed
        // each face goes with the nearest hat that's close enough for its size, closest pairs first; the rest get new hats
        val pairs = mutableListOf<Triple<Int, Track, Float>>()
        for ((i, f) in found.withIndex()) for (t in tracks) {
            val d = hypot(t.tx - f.x, (t.ty - f.y) * ASPECT)
            if (d < max(0.06f, 1.8f * max(t.te, f.eyes))) pairs += Triple(i, t, d / max(t.te, f.eyes))
        }
        pairs.sortBy { it.third }
        val faceUsed = BooleanArray(found.size); val hatUsed = HashSet<Int>()
        for ((i, t, _) in pairs) {
            if (faceUsed[i] || t.id in hatUsed) continue
            faceUsed[i] = true; hatUsed += t.id
            val f = found[i]
            // while follow-ups are finding it, they alone place the hat (the two kinds of look differ by a pixel or two,
            // and taking turns would make it wobble); the whole-picture look still decides its size and that it stays
            val following = t.followable && now - t.lastFollow < 250
            if (no > t.lastNo && !following) { t.tx = f.x; t.ty = f.y; t.lastNo = no }
            t.addSize(f.eyes); t.lastScan = now; t.lost = 0
            t.hits++; t.confirm()
        }
        for ((i, f) in found.withIndex()) if (!faceUsed[i]) tracks += Track(nextId++, f, no, now)
        publish(now); postInvalidateOnAnimation()
    }

    /** Small squares around the hats' faces were searched again: where each face is now, or null where it wasn't found. */
    fun followed(seen: List<Pair<Int, Seen?>>, no: Long) {
        if (no < clearedNo) return
        val now = SystemClock.uptimeMillis()
        for ((id, s) in seen) {
            val t = tracks.firstOrNull { it.id == id } ?: continue
            if (no <= t.lastNo) continue
            if (s != null) {
                t.tx = s.x; t.ty = s.y; t.lastNo = no; t.lastFollow = now; t.lost = 0; t.followable = true
                if (s.eyes) { t.lastEyes = now; t.eyesOnce = true; t.confirm() }
                s.tilt?.let { t.tt = (t.tt + 0.7f * (it - t.tt)).coerceIn(-35f, 35f) }
            } else {
                t.lost++
                if (t.lost >= 3) t.tt *= 0.6f                      // lost it: maybe the tilt guess is off, so ease it back
            }
        }
        publish(now); postInvalidateOnAnimation()
    }

    private fun publish(now: Long) {
        // follow-ups skip a hat they keep failing to find, unless the whole-picture look has just seen its face
        targets = tracks.filter { now - it.lastSeen() < 700 && (it.lost < 6 || now - it.lastScan < 300) }
            .map { Target(it.id, it.tx, it.ty, it.te, it.tt) }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastDraw == 0L) 0.016f else ((now - lastDraw) / 1000f).coerceIn(0.001f, 0.1f)
        lastDraw = now
        val it = tracks.iterator()
        while (it.hasNext()) {
            val t = it.next()
            t.x = t.sx.step(t.tx, dt); t.y = t.sy.step(t.ty, dt); t.e = t.se.step(t.te, dt); t.tilt = t.st.step(t.tt, dt)
            val shown = t.shown(now)
            t.alpha = (t.alpha + if (shown) dt / 0.12f else -dt / 0.3f).coerceIn(0f, 1f)    // in quickly, out gently
            if (!shown && t.alpha <= 0f && now - t.lastSeen() > (if (t.confirmed) 1000 else 600)) { it.remove(); continue }
            if (t.alpha > 0f) drawHat(c, t.x * width, t.y * height, t.e * width, t.tilt, t.alpha)
        }
        if (tracks.isNotEmpty()) postInvalidateOnAnimation() else lastDraw = 0L
    }

    /** A cartoon Santa hat sitting on the head above eyes at (cx, cy), e = the distance between the eyes in pixels. */
    private fun drawHat(c: Canvas, cx: Float, cy: Float, e: Float, tilt: Float, alpha: Float) {
        val a = (alpha * 255).toInt()
        c.save()
        c.rotate(tilt, cx, cy)                           // tilted with the head
        val by = cy - 1.25f * e                          // the white band, across the forehead
        val top = by - 0.25f * e
        val l = cx - 1.3f * e; val r = cx + 1.3f * e
        val tipX = cx + 1.6f * e; val tipY = top - 1.35f * e
        // the red body, flopping over to one side
        path.reset()
        path.moveTo(l, top)
        path.cubicTo(l + 0.15f * e, top - 1.5f * e, cx + 0.1f * e, top - 2.25f * e, tipX - 0.1f * e, tipY - 0.15f * e)
        path.cubicTo(cx + 0.95f * e, top - 1.45f * e, r - 0.15f * e, top - 0.85f * e, r, top)
        path.close()
        red.shader = LinearGradient(l, top - 2f * e, r, top, Color.rgb(232, 44, 60), Color.rgb(160, 14, 34), Shader.TileMode.CLAMP)
        red.alpha = a
        c.drawPath(path, red)
        shade.alpha = (70 * alpha).toInt()
        c.drawCircle(cx + 0.55f * e, top - 0.2f * e, 0.55f * e, shade)
        // the furry band and the bobble
        fur.shader = LinearGradient(0f, by - 0.35f * e, 0f, by + 0.35f * e, Color.WHITE, Color.rgb(226, 222, 214), Shader.TileMode.CLAMP)
        fur.alpha = a
        box.set(cx - 1.42f * e, by - 0.33f * e, cx + 1.42f * e, by + 0.33f * e)
        c.drawRoundRect(box, 0.33f * e, 0.33f * e, fur)
        var x = box.left + 0.25f * e
        while (x < box.right - 0.2f * e) { c.drawCircle(x, box.top + 0.06f * e, 0.14f * e, fur); c.drawCircle(x + 0.12f * e, box.bottom - 0.05f * e, 0.13f * e, fur); x += 0.32f * e }
        fur.shader = RadialGradient(tipX - 0.1f * e, tipY - 0.25f * e, 0.42f * e, Color.WHITE, Color.rgb(220, 216, 208), Shader.TileMode.CLAMP)
        fur.alpha = a
        c.drawCircle(tipX, tipY, 0.34f * e, fur)
        c.restore()
    }

    private companion object {
        const val ASPECT = 9f / 16f               // picture height / width, so distances count the same both ways
    }
}
