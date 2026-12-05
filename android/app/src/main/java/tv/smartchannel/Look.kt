package tv.smartchannel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** The colours of one look on the TV screen: black and gold (the default), white and gold, the original 80s, or Freakshake. */
class Look(
    val id: String,
    val panel: Int, val panelStroke: Int,
    val text: Int, val text2: Int, val muted: Int,
    val accent: Int,       // gold for fills: the progress bar, tags, the logo
    val accentText: Int,   // gold for words (darker on white so it stays readable)
    val accentInk: Int,    // words on a gold fill
    val track: Int, val keyBg: Int, val keyStroke: Int, val selBg: Int,
) {
    val retro get() = id == "retro"
    val candy get() = id == "freakshake"

    companion object {
        private fun rgb(r: Int, g: Int, b: Int) = Color.rgb(r, g, b)
        private fun argb(a: Int, r: Int, g: Int, b: Int) = Color.argb(a, r, g, b)

        val BLACK = Look("black", panel = argb(238, 17, 17, 18), panelStroke = argb(36, 255, 255, 255),
            text = rgb(242, 239, 232), text2 = rgb(205, 200, 190), muted = rgb(142, 137, 127),
            accent = rgb(200, 164, 93), accentText = rgb(217, 182, 110), accentInk = rgb(20, 20, 20),
            track = argb(46, 255, 255, 255), keyBg = argb(26, 255, 255, 255), keyStroke = argb(70, 255, 255, 255), selBg = argb(44, 200, 164, 93))

        val WHITE = Look("white", panel = argb(246, 250, 249, 246), panelStroke = argb(26, 0, 0, 0),
            text = rgb(27, 26, 23), text2 = rgb(68, 65, 59), muted = rgb(125, 120, 110),
            accent = rgb(200, 164, 93), accentText = rgb(138, 106, 44), accentInk = rgb(27, 26, 23),
            track = argb(26, 0, 0, 0), keyBg = argb(12, 0, 0, 0), keyStroke = argb(56, 0, 0, 0), selBg = argb(40, 200, 164, 93))

        val RETRO = Look("retro", panel = argb(235, 16, 5, 40), panelStroke = argb(140, 255, 43, 214),
            text = Color.WHITE, text2 = rgb(230, 222, 250), muted = rgb(185, 172, 220),
            accent = rgb(255, 43, 214), accentText = rgb(41, 240, 255), accentInk = Color.WHITE,
            track = argb(40, 255, 255, 255), keyBg = argb(90, 255, 255, 255), keyStroke = argb(160, 255, 255, 255), selBg = argb(150, 255, 43, 214))

        /** Freakshake: pearly pinks with raspberry writing (its card, clouds and sprinkles are drawn in Candy.kt). */
        val CANDY = Look("freakshake", panel = argb(242, 255, 222, 241), panelStroke = Color.WHITE,
            text = rgb(110, 22, 84), text2 = rgb(128, 52, 108), muted = rgb(168, 84, 146),
            accent = rgb(255, 63, 164), accentText = rgb(212, 28, 126), accentInk = Color.WHITE,
            track = argb(160, 255, 255, 255), keyBg = argb(225, 255, 255, 255), keyStroke = rgb(255, 128, 196), selBg = argb(210, 255, 128, 196))

        fun current(): Look = when (Settings.theme()) { "white" -> WHITE; "retro" -> RETRO; "freakshake" -> CANDY; else -> BLACK }
    }
}

/**
 * The Smart Channel logo: a TV with a two-pronged aerial and an "on air" signal on its screen. The same shape, on the
 * same 100-unit grid, is drawn for the icons (windows/SmartChannel.cs) and the page (an SVG in web/index.html).
 */
class LogoView(ctx: Context, color: Int) : View(ctx) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 6f; this.color = color }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val screen = RectF(10f, 31f, 90f, 88f)
    private val signal = RectF(32f, 41.5f, 68f, 77.5f)

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) / 100f
        c.save()
        c.translate((width - 100 * s) / 2, (height - 100 * s) / 2); c.scale(s, s)
        c.drawLine(50f, 31f, 32f, 10f, stroke); c.drawLine(50f, 31f, 68f, 10f, stroke)
        c.drawRoundRect(screen, 11f, 11f, stroke)
        c.drawCircle(50f, 59.5f, 7f, fill)
        c.drawArc(signal, 140f, 80f, false, stroke); c.drawArc(signal, -40f, 80f, false, stroke)
        c.restore()
    }
}
