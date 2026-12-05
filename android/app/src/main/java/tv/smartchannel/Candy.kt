package tv.smartchannel

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator
import android.widget.TextView
import kotlin.random.Random

// The Freakshake look's pieces for the TV screen. Pearlescent pinks, clouds, whipped-cream drips, sprinkles, bubblegum
// lettering and candy stripes: deliberately far, far too much.

private fun rgb(r: Int, g: Int, b: Int) = Color.rgb(r, g, b)
val CANDY_PINK = rgb(255, 63, 164)
val CANDY_LILAC = rgb(162, 77, 255)
val CANDY_SKY = rgb(47, 183, 255)
val CANDY_RASPBERRY = rgb(110, 22, 84)
/** Android's own "casual" handwriting font, in bold: the closest thing on a TV box to bubble writing. */
val BUBBLE: Typeface = Typeface.create("casual", Typeface.BOLD)
// the pearl's colours, ending where they start so the drifting pattern repeats without a seam
private val PEARL = intArrayOf(rgb(255, 207, 234), rgb(234, 212, 255), rgb(204, 242, 255), rgb(255, 243, 204), rgb(255, 207, 234))
private val SPRINKLES = intArrayOf(CANDY_PINK, rgb(110, 205, 255), rgb(255, 205, 50), rgb(120, 225, 175), rgb(185, 130, 255), Color.WHITE)

/**
 * A pearly card that shimmers slowly, with clouds puffed along its top edge, cream dripping down from them, sprinkles
 * all over and a piped-icing border. [cloudsDp] is how much of the top the clouds take (keep that much padding).
 */
class PearlDrawable(private val dp: Float, private val radiusDp: Float, private val cloudsDp: Float = 18f) : Drawable(), Animatable {
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeCap = Paint.Cap.ROUND }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(150, 255, 80, 170) }
    private val sprinkle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val cloud = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(250, 255, 255, 255) }
    private val cloudShade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 160, 210) }
    private val path = Path()
    private val box = RectF()
    private val m = Matrix()
    private var phase = 0f
    private var lastFrame = 0L
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 12000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            val now = System.nanoTime()
            if (now - lastFrame > 40_000_000L) { lastFrame = now; invalidateSelf() }     // ~25 frames a second is plenty
        }
    }

    // where the sprinkles and drips go, the same every time
    private val bits = Random(7).let { r -> List(64) { floatArrayOf(r.nextFloat(), r.nextFloat(), r.nextFloat() * 180f, r.nextInt(SPRINKLES.size).toFloat()) } }
    private val drips = Random(11).let { r -> List(9) { floatArrayOf(0.05f + r.nextFloat() * 0.9f, 10f + r.nextFloat() * 22f) } }
    // glitter: little four-pointed stars that twinkle in turn
    private val glitter = Random(23).let { r -> List(14) { floatArrayOf(r.nextFloat(), r.nextFloat(), 4f + r.nextFloat() * 5f, r.nextFloat() * 6.28f) } }
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val starPath = Path()

    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        c.save(); c.translate(bounds.left.toFloat(), bounds.top.toFloat())
        val band = cloudsDp * dp
        val top = band * 0.55f
        val r = radiusDp * dp
        box.set(0f, top, w, h)

        // the pearl: pastel colours that drift across, and a white sheen that sweeps over now and then. The colours move
        // exactly one whole repeat per loop (along the gradient), so the end of the loop is the same as its start.
        val gx = w * 0.9f; val gy = h
        body.shader = LinearGradient(0f, 0f, gx, gy, PEARL, null, Shader.TileMode.REPEAT).also {
            m.setTranslate(phase * gx, phase * gy); it.setLocalMatrix(m) }
        body.alpha = 238
        c.drawRoundRect(box, r, r, body)
        path.reset(); path.addRoundRect(box, r, r, Path.Direction.CW)
        c.save(); c.clipPath(path)
        val sweep = (phase * 2.6f - 0.8f) * w
        shine.shader = LinearGradient(sweep, 0f, sweep + w * 0.35f, h * 0.6f,
            intArrayOf(Color.TRANSPARENT, Color.argb(120, 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        c.drawRect(box, shine)
        // sprinkles
        sprinkle.strokeWidth = 3.2f * dp
        val len = 7f * dp
        for (b in bits) {
            val x = b[0] * w; val y = top + b[1] * (h - top)
            sprinkle.color = SPRINKLES[b[3].toInt()]; sprinkle.alpha = 165
            val a = Math.toRadians(b[2].toDouble())
            val dx = (Math.cos(a) * len / 2).toFloat(); val dy = (Math.sin(a) * len / 2).toFloat()
            c.drawLine(x - dx, y - dy, x + dx, y + dy, sprinkle)
        }
        for (g in glitter) {
            val tw = (Math.sin(phase * 6.283 * 4 + g[3]) * 0.5 + 0.5).toFloat()
            if (tw < 0.35f) continue
            val x = g[0] * w; val y = top + g[1] * (h - top); val sz = g[2] * dp * tw; val thin = sz * 0.22f
            starPath.reset()
            starPath.moveTo(x, y - sz); starPath.quadTo(x + thin, y - thin, x + sz, y); starPath.quadTo(x + thin, y + thin, x, y + sz)
            starPath.quadTo(x - thin, y + thin, x - sz, y); starPath.quadTo(x - thin, y - thin, x, y - sz); starPath.close()
            star.alpha = (tw * 240).toInt()
            c.drawPath(starPath, star)
        }
        c.restore()

        // piped icing round the edge
        rim.strokeWidth = 1.6f * dp
        c.drawRoundRect(box, r, r, rim)
        icing.strokeWidth = 2.6f * dp
        icing.pathEffect = DashPathEffect(floatArrayOf(7f * dp, 6f * dp), phase * 26f * dp)
        val inset = 4f * dp
        c.drawRoundRect(RectF(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset), r - inset, r - inset, icing)

        if (band > 0f) {
            // cream dripping down from the clouds
            for (d in drips) {
                val x = d[0] * w; val dl = d[1] * dp; val dw = 5.5f * dp
                c.drawRoundRect(RectF(x - dw / 2, top, x + dw / 2, top + band * 0.4f + dl), dw / 2, dw / 2, cloud)
                c.drawCircle(x, top + band * 0.4f + dl, dw * 0.75f, cloud)
            }
            // puffy clouds along the top edge
            var x = r * 0.6f
            var i = 0
            while (x < w - r * 0.6f) {
                val pr = (if (i % 3 == 1) 13f else if (i % 3 == 2) 9.5f else 11f) * dp
                c.drawCircle(x, top + 2.2f * dp, pr, cloudShade)
                c.drawCircle(x, top, pr, cloud)
                x += pr * 1.35f; i++
            }
        }
        c.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun start() { if (!anim.isStarted) anim.start() }
    override fun stop() { anim.cancel() }
    override fun isRunning(): Boolean = anim.isRunning
}

/** Bubblegum sticker lettering: a pink-to-violet-to-sky fill, a fat white outline and a pink drop shadow. */
class CandyText(ctx: Context) : TextView(ctx) {
    private var fill: Shader? = null
    private val white: Shader = LinearGradient(0f, 0f, 0f, 1f, Color.WHITE, Color.WHITE, Shader.TileMode.CLAMP)
    private val shadow: Shader = LinearGradient(0f, 0f, 0f, 1f, rgb(255, 130, 200), rgb(255, 130, 200), Shader.TileMode.CLAMP)
    init { typeface = BUBBLE; setPadding(6, 4, 6, 8) }
    override fun onDraw(c: Canvas) {
        paint.style = Paint.Style.STROKE; paint.strokeJoin = Paint.Join.ROUND
        paint.shader = shadow; paint.strokeWidth = textSize * 0.22f
        c.save(); c.translate(0f, textSize * 0.09f); super.onDraw(c); c.restore()
        paint.shader = white; paint.strokeWidth = textSize * 0.2f
        super.onDraw(c)
        paint.shader = fill; paint.style = Paint.Style.FILL
        super.onDraw(c)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        fill = LinearGradient(0f, 0f, w.toFloat().coerceAtLeast(1f), 0f, intArrayOf(CANDY_PINK, CANDY_LILAC, CANDY_SKY), null, Shader.TileMode.CLAMP)
    }
}

/** A candy-cane progress bar: pink with white stripes that crawl along, a white outline and a sweet at the end. */
fun drawCandyBar(c: Canvas, w: Float, h: Float, fraction: Float, offset: Float) {
    val r = h / 2f
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = Color.argb(170, 255, 255, 255)
    c.drawRoundRect(RectF(0f, 0f, w, h), r, r, p)
    val end = (w * fraction).coerceAtLeast(h)
    val bar = RectF(0f, 0f, end, h)
    p.color = CANDY_PINK
    c.drawRoundRect(bar, r, r, p)
    c.save()
    val clip = Path().apply { addRoundRect(bar, r, r, Path.Direction.CW) }
    c.clipPath(clip)
    p.color = Color.argb(190, 255, 255, 255); p.strokeWidth = h * 0.42f
    var x = -h * 2 + (offset % (h * 1.4f))
    while (x < end + h) { c.drawLine(x, h + 2, x + h + 2, -2f, p); x += h * 1.4f }
    c.restore()
    p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.16f; p.color = Color.WHITE
    c.drawRoundRect(RectF(0f, 0f, w, h), r, r, p)
    // the sweet on the end
    p.style = Paint.Style.FILL; p.color = Color.WHITE
    c.drawCircle(end - r, r, h * 0.85f, p)
    p.color = rgb(255, 214, 64)
    c.drawCircle(end - r, r, h * 0.55f, p)
}
