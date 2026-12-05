package tv.smartchannel

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.concurrent.thread

private val MAGENTA = Color.rgb(255, 43, 214); private val PINK = Color.rgb(255, 95, 162); private val ORANGE = Color.rgb(255, 154, 60)
private val YELLOW = Color.rgb(255, 224, 102); private val CYAN = Color.rgb(41, 240, 255); private val MUTED = Color.rgb(185, 172, 220)
private val DISPLAY: Typeface = Typeface.create(Typeface.create("sans-serif-black", Typeface.NORMAL), Typeface.BOLD_ITALIC)
private val SCRIPT: Typeface = Typeface.create("cursive", Typeface.BOLD)
private val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
/** The gap of picture left of and right of the banner. 40dp = 80px on a 1080p TV. */
private const val GAP = 40f
/** The small gap from the edge of the screen (about 1 cm on a typical TV): below the banner, above it too when expanded, and round the list. */
private const val EDGE = 10f

/** Text painted in 80s chrome (sky, a dark horizon line, then a sunset) with a dark outline for contrast. */
class ChromeText(ctx: Context) : TextView(ctx) {
    private var chrome: Shader? = null
    private val outline: Shader = LinearGradient(0f, 0f, 0f, 1f, Color.argb(235, 18, 3, 40), Color.argb(235, 18, 3, 40), Shader.TileMode.CLAMP)
    override fun onDraw(c: Canvas) {
        paint.shader = outline; paint.style = Paint.Style.STROKE; paint.strokeJoin = Paint.Join.ROUND; paint.strokeWidth = textSize * 0.14f
        super.onDraw(c)
        paint.shader = chrome; paint.style = Paint.Style.FILL
        super.onDraw(c)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        chrome = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.rgb(243, 251, 255), Color.WHITE, Color.rgb(159, 180, 224), Color.rgb(42, 27, 82), Color.rgb(59, 42, 110),
                Color.rgb(201, 168, 255), Color.rgb(255, 224, 246)),
            floatArrayOf(0f, .3f, .46f, .5f, .53f, .72f, 1f), Shader.TileMode.CLAMP)
        paint.shader = chrome
    }
}

/** Progress bar: a sunset gradient with a glow in the Retro look, a crawling candy cane in Freakshake, a plain gold line in the others. */
class SunsetBar(ctx: Context, private val look: Look) : View(ctx) {
    var fraction = 0f; set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.track }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.accent }
    private var crawl = 0f
    private var lastFrame = 0L
    private val crawler = if (!look.candy) null else ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600; repeatCount = ValueAnimator.INFINITE; interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { crawl = (it.animatedValue as Float) * height * 1.4f
            val now = System.nanoTime(); if (now - lastFrame > 40_000_000L) { lastFrame = now; invalidate() } }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); crawler?.start() }
    override fun onDetachedFromWindow() { crawler?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        if (look.candy) { drawCandyBar(c, width.toFloat(), height.toFloat(), fraction, crawl); return }
        val r = height / 2f
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, track)
        if (look.retro) {
            fill.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, intArrayOf(MAGENTA, PINK, ORANGE, YELLOW), null, Shader.TileMode.CLAMP)
            fill.setShadowLayer(14f, 0f, 0f, PINK)
        }
        c.drawRoundRect(RectF(0f, 0f, width * fraction, height.toFloat()), r, r, fill)
    }
    init { if (look.retro) setLayerType(LAYER_TYPE_SOFTWARE, null) }
}

class PlayerActivity : Activity(), PlayerUi {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var player: ExoPlayer
    private lateinit var overlay: FrameLayout        // everything drawn over the video; rebuilt when the look changes
    private var look = Look.current()
    private var switchingAnim: ValueAnimator? = null
    private val pearls = mutableListOf<PearlDrawable>()          // Freakshake's shimmering cards, stopped when the look changes
    private lateinit var banner: LinearLayout
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var why: TextView
    private lateinit var bar: SunsetBar
    private lateinit var upNext: TextView
    private lateinit var chNext: TextView
    private lateinit var chRow: LinearLayout
    private lateinit var listClock: TextView
    private lateinit var backNext: TextView
    private lateinit var backRow: LinearLayout
    private lateinit var chBox: LinearLayout
    private lateinit var legendRow: LinearLayout
    private lateinit var upRow: LinearLayout
    private lateinit var nextBox: LinearLayout
    private lateinit var bannerRow: LinearLayout
    private lateinit var textCol: LinearLayout
    private lateinit var spacer: View
    private lateinit var poster: android.widget.ImageView
    private lateinit var summary: TextView
    private lateinit var newTag: TextView
    private lateinit var episodeDesc: TextView
    private var legendRedLabel: TextView? = null        // only on remotes with colour buttons
    private lateinit var actionRow: LinearLayout
    private var actionSel = -1
    // the expanded banner's buttons (◀ ▶ to choose, OK): Like and Never for remotes without colour buttons
    private val actions: List<Pair<String, () -> org.json.JSONObject>> = listOf(
        "♥  Like" to { Engine.like() }, "⊘  Never again" to { Engine.never() },
        "Wrong show?" to { Engine.wrongGuide() }, "■  Stop" to { Engine.stop(openMyTvOnline = true) })
    private lateinit var setupPanel: LinearLayout
    private lateinit var setupUrl: TextView
    private lateinit var setupQr: android.widget.ImageView
    private lateinit var setupStatus: TextView
    private lateinit var legendOkLabel: TextView
    private var expanded = false
    @Volatile private var subsOn = false
    @Volatile private var subsAvailable = false
    private val posterCache = android.util.LruCache<String, android.graphics.Bitmap>(24)
    private lateinit var clock: TextView
    private lateinit var switching: TextView
    private lateinit var listPanel: LinearLayout
    private lateinit var listRows: LinearLayout
    private lateinit var toast: TextView
    private var playing: Candidate? = null
    private var listItems: List<Candidate> = emptyList()
    private var listSel = 0
    private var startTimeout: Runnable? = null

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun dpi(v: Float) = dp(v).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidPlatform.init(this)
        SmartService.ensure(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        val http = DefaultHttpDataSource.Factory().setUserAgent(Net.UA).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
        // Start playing as soon as ~0.4 s of video is buffered (the default waits for 2.5 s), so switches feel instant.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 20_000, 400, 1_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(http)).setLoadControl(loadControl).build()
        findViewById<PlayerView>(VIDEO_ID).player = player
        // Subtitles: remembered between channels; when on, the player picks a subtitle/caption track by itself wherever
        // the channel sends one (English preferred, unlabelled tracks accepted).
        subsOn = getSharedPreferences("player", MODE_PRIVATE).getBoolean("subtitles", false)
        applyTrackPrefs()
        findViewById<PlayerView>(VIDEO_ID).subtitleView?.apply {
            setUserDefaultStyle(); setUserDefaultTextSize()
            setBottomPaddingFraction(0.08f)
        }
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    clearTimeout(); switching.visibility = View.GONE
                    if (Engine.switchAskedAt > 0) {
                        Engine.note("on screen ${android.os.SystemClock.elapsedRealtime() - Engine.switchAskedAt} ms after the switch was asked for")
                        Engine.switchAskedAt = 0
                    }
                }
                if (state == Player.STATE_BUFFERING) switching.visibility = View.VISIBLE
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                subsAvailable = tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }
                // note the soundtrack languages this channel carries (and which one is playing)
                val audio = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
                val langs = audio.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).language ?: "und" } }
                val chosen = audio.firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language ?: "und" } }
                val c = playing
                if (c != null && langs.isNotEmpty()) thread { Engine.rememberAudio(c.streamId, c.channel, langs, chosen) }
            }
            override fun onPlayerError(error: PlaybackException) {
                clearTimeout(); thread { Engine.onPlaybackFailed() }
            }
        })
        Engine.ui = this
        main.post(clockTick)
    }

    override fun onResume() {
        super.onResume()
        Engine.ui = this
        val pend = Engine.takePending()
        if (pend != null) play(Net.streamUrl(pend.streamId), pend)
        else if (playing == null) thread {               // opened from the launcher: start the smart channel
            if (!Setup.status().optBoolean("ready")) main.post { showSetup() }      // not set up yet, or channels still loading
            else if (Engine.current() == null) Engine.start() else main.post { refreshInfo() }
        }
    }

    // ---------- first-run setup screen (the product edition; the home box only sees it while a fresh guide loads) ----------

    private val setupTick = object : Runnable {
        override fun run() { updateSetup(); main.postDelayed(this, 2000) }
    }
    private var setupQrFor = ""

    private fun showSetup() {
        setupPanel.visibility = View.VISIBLE
        main.removeCallbacks(setupTick); main.post(setupTick)
    }

    private fun updateSetup() { thread {
        val st = Setup.status()
        main.post {
            if (setupPanel.visibility != View.VISIBLE) return@post
            if (st.optBoolean("ready")) {                 // channels are in: start watching
                main.removeCallbacks(setupTick); setupPanel.visibility = View.GONE
                thread { Engine.start() }
                return@post
            }
            val url = st.optString("address")
            setupUrl.text = url.removePrefix("http://").trimEnd('/')
            if (url != setupQrFor) { setupQr.setImageBitmap(qr(url, dpi(176f))); setupQrFor = url }
            setupStatus.text = when {
                !st.optBoolean("configured") -> "Waiting for you to finish on your phone or computer…"
                st.optBoolean("loading") -> "Loading your channels…  " + st.optString("progress").substringAfter(' ')
                else -> "Couldn't load any channels. Open the address above to check your TV service."
            }
        }
    } }

    /** A QR code for the setup address (scan it with a phone camera). */
    private fun qr(text: String, size: Int): android.graphics.Bitmap {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return android.graphics.Bitmap.createBitmap(px, size, size, android.graphics.Bitmap.Config.ARGB_8888)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the screen (Home, or another app) stops the stream so MyTVOnline can use it.
        if (!isChangingConfigurations) {
            player.stop(); playing = null
            thread { Engine.close("stopped") }
            Engine.ui = null
        }
    }

    override fun onDestroy() { player.release(); main.removeCallbacksAndMessages(null); super.onDestroy() }

    // ---------- PlayerUi ----------

    override fun play(url: String, c: Candidate) = main.post {
        playing = c
        // where a channel carries several soundtracks: English, or Lithuanian on Lithuanian channels
        audioLangs = if (Names.prefix(c.channel) == "LT") arrayOf("lt", "lit") else arrayOf("en", "eng")
        applyTrackPrefs()
        switching.visibility = View.VISIBLE
        player.setMediaItem(MediaItem.fromUri(url)); player.prepare(); player.playWhenReady = true
        clearTimeout()
        startTimeout = Runnable { if (player.playbackState != Player.STATE_READY) thread { Engine.onPlaybackFailed() } }.also { main.postDelayed(it, 15_000) }
        showBanner(c)
    }.let { }

    override fun stopPlayback() = main.post { player.stop(); playing = null; hideBanner(); finish() }.let { }
    override fun isPlaying(): Boolean = playing != null

    private var audioLangs = arrayOf("en", "eng")

    /** Subtitles on or off, and which soundtrack to prefer when a channel carries more than one. */
    private fun applyTrackPrefs() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, !subsOn)
            .setPreferredTextLanguages("en", "eng")
            .setSelectUndeterminedTextLanguage(true)
            .setPreferredAudioLanguages(*audioLangs)
            .build()
    }

    override fun toggleSubtitles(): Boolean {
        subsOn = !subsOn
        getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("subtitles", subsOn).apply()
        main.post { applyTrackPrefs(); showToast(if (subsOn) "Subtitles on" else "Subtitles off") }
        return subsOn
    }

    override fun subtitles(): org.json.JSONObject = org.json.JSONObject().put("on", subsOn).put("available", subsAvailable)

    /** Software volume, used only when the box's own volume is fixed (e.g. audio over HDMI ARC). */
    fun setGain(f: Float) = main.post { player.volume = f.coerceIn(0f, 1f) }
    override fun notify(msg: String) = main.post { showToast(msg) }.let { }
    override fun refreshInfo() = main.post { playing?.let { showBanner(it) } }.let { }

    /** A new look was chosen in Settings: rebuild what's drawn over the video (the video keeps playing). */
    override fun themeChanged() = main.post {
        expanded = false
        buildOverlay()
        playing?.let { showBanner(it) }
    }.let { }

    private fun clearTimeout() { startTimeout?.let { main.removeCallbacks(it) }; startTimeout = null }

    // ---------- remote ----------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (setupPanel.visibility == View.VISIBLE) return if (keyCode == KeyEvent.KEYCODE_BACK) { finish(); true } else true
        val listOpen = listPanel.visibility == View.VISIBLE
        val bannerUp = banner.alpha > 0.1f
        // holding a key only repeats while moving through the list (so holding ▲ can't zap through ten channels)
        if (event.repeatCount > 0 && !(listOpen && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN))) return true
        when (keyCode) {
            // next/back pick: CH+/CH- on IPTV remotes, fast-forward/rewind on Fire TV and Google TV remotes
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> zap(1)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> zap(-1)
            // ▲ ▼ bring the banner up, as OK does, and never change channel; if it's already up they leave it be (no flicker)
            KeyEvent.KEYCODE_DPAD_UP -> when { listOpen -> moveSel(-1); expanded -> focusActions(false); bannerUp -> keepBanner(); else -> playing?.let { showBanner(it) } }
            KeyEvent.KEYCODE_DPAD_DOWN -> when { listOpen -> moveSel(1); expanded -> focusActions(true); bannerUp -> keepBanner(); else -> playing?.let { showBanner(it) } }
            // ◀ ▶: along the buttons when expanded; ▶ opens the list (it slides in from the right), ◀ closes it
            KeyEvent.KEYCODE_DPAD_LEFT -> when { listOpen -> hideList(); expanded -> moveAction(-1); bannerUp -> keepBanner(); else -> playing?.let { showBanner(it) } }
            KeyEvent.KEYCODE_DPAD_RIGHT -> when { listOpen -> {}; expanded -> moveAction(1); else -> showList() }
            KeyEvent.KEYCODE_PROG_RED -> if (expanded) { collapseBanner(); act { Engine.wrongGuide() } } else act { Engine.never() }
            KeyEvent.KEYCODE_PROG_GREEN -> act { Engine.like() }
            KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_MENU -> if (listOpen) hideList() else showList()
            KeyEvent.KEYCODE_PROG_BLUE -> act { Engine.stop(openMyTvOnline = true) }
            KeyEvent.KEYCODE_GUIDE -> if (listOpen) hideList() else showList()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO ->
                if (listOpen) { val c = listItems.getOrNull(listSel); hideList(); if (c != null) act { Engine.close("next"); Engine.start(c) } }
                else if (banner.alpha < 0.1f) playing?.let { showBanner(it) }
                else if (!expanded) expandBanner()
                else if (actionSel >= 0) { val a = actions[actionSel]; collapseBanner(); act { a.second() } }
                else collapseBanner()
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> player.playWhenReady = !player.playWhenReady
            KeyEvent.KEYCODE_CAPTIONS -> toggleSubtitles()
            KeyEvent.KEYCODE_BACK -> if (listOpen) hideList() else if (expanded) collapseBanner() else if (banner.alpha > 0.1f) hideBanner() else act { Engine.stop() }
            else -> {
                if (keyCode !in setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_HOME))
                    Engine.note("remote button not used: ${KeyEvent.keyCodeToString(keyCode)}")
                return super.onKeyDown(keyCode, event)
            }
        }
        return true
    }

    private fun act(fn: () -> org.json.JSONObject) = thread {
        val r = fn(); val m = r.optString("message"); if (m.isNotEmpty()) main.post { showToast(m) }
    }

    /** Remote buttons on the tablet app that act on this screen. */
    fun key(name: String) = main.post {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        when (name) {
            "vol_up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "vol_down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "playpause" -> player.playWhenReady = !player.playWhenReady
            "up" -> onKeyDown(KeyEvent.KEYCODE_DPAD_UP, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
            "down" -> onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
            "left" -> onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
            "right" -> onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            "ok" -> onKeyDown(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
            "back" -> onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            "home" -> startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    // ---------- the on-screen banner ----------

    private val hideBannerLater = Runnable { hideBanner() }

    private fun showBanner(c: Candidate) {
        if (listPanel.visibility == View.VISIBLE) hideList()
        if (expanded) { expanded = false; episodeDesc.visibility = View.GONE
            legendRedLabel?.text = "never"; legendOkLabel.text = "more info"; actionSel = -1; actionRow.visibility = View.GONE }
        layoutFor(false)
        title.text = c.title
        val now = T.now()
        sub.text = "${c.channel}  ·  ${T.hm(c.start)}–${T.hm(c.stop)}"
        why.text = c.why.joinToString(if (look.retro) "  ✦  " else if (look.candy) "  💖  " else "  ·  ")
        bar.fraction = if (c.stop > c.start) (now - c.start).toFloat() / (c.stop - c.start) else 0f
        fillNextLines(false)
        poster.visibility = View.GONE; summary.visibility = View.GONE; newTag.visibility = View.GONE
        thread { loadArt(c, 0) }
        banner.animate().cancel()
        if (banner.alpha < 0.99f) { banner.translationY = dp(40f); banner.alpha = 0f }
        banner.animate().alpha(1f).translationY(0f).setDuration(380).start()
        main.removeCallbacks(hideBannerLater); main.postDelayed(hideBannerLater, 7000)
    }

    /** TVmaze poster + summary for the banner (asks for a lookup and retries once if we don't have it yet). */
    private fun loadArt(c: Candidate, attempt: Int) {
        val info = ShowInfo.get(c.titleKey)
        if (info == null) {
            if (attempt == 0) { ShowInfo.request(c.title, Names.prefix(c.channel), urgent = true, channel = c.channel, minutes = (c.stop - c.start) / 60); Thread.sleep(3500); loadArt(c, 1) }
            return
        }
        if (!info.found || playing?.titleKey != c.titleKey) return
        val bmp = info.poster.takeIf { it.isNotEmpty() }?.let { url ->
            posterCache.get(url) ?: runCatching {
                Net.open(url).inputStream.use { android.graphics.BitmapFactory.decodeStream(it, null,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }) }
            }.getOrNull()?.also { posterCache.put(url, it) }
        }
        val meta = listOfNotNull(info.year.takeIf { it > 0 }?.toString(), info.rating.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
            info.genres.take(2).joinToString(" / ").takeIf { it.isNotEmpty() })
        main.post {
            if (playing?.titleKey != c.titleKey) return@post
            if (bmp != null) { poster.setImageBitmap(bmp); poster.visibility = View.VISIBLE; poster.alpha = 0f; poster.animate().alpha(1f).setDuration(400).start() }
            val text = (if (meta.isNotEmpty()) meta.joinToString("  ·  ") + "   —   " else "") + info.summary
            if (text.isNotBlank()) { summary.text = text; summary.visibility = View.VISIBLE }
            newTag.visibility = if (ShowInfo.isNewEpisode(info, c.start)) View.VISIBLE else View.GONE
            fitBannerSoon()
        }
    }

    private val RED = Color.rgb(244, 67, 54); private val GREEN = Color.rgb(76, 175, 80)
    private val YEL = Color.rgb(255, 235, 59); private val BLUE = Color.rgb(33, 150, 243)

    /** The remote's shortcuts, drawn like the real buttons: key badges and coloured dots. */
    private fun buildLegend(): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val labelColor = if (look.retro) Color.rgb(225, 215, 245) else look.text2
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f; setTextColor(labelColor); setPadding(dpi(6f), 0, dpi(16f), 0) }
        fun key(t: String) = TextView(this).apply {
            text = t; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(if (look.retro) Color.WHITE else look.text)
            setPadding(dpi(7f), dpi(2f), dpi(7f), dpi(2f))
            background = GradientDrawable().apply { cornerRadius = dp(6f); setColor(look.keyBg); setStroke(dpi(1f), look.keyStroke) } }
        val ring = if (look.id == "white" || look.candy) Color.argb(90, 0, 0, 0) else Color.argb(200, 255, 255, 255)
        fun dot(c: Int) = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dpi(if (look.retro) 2f else 1f), ring) } }
        // IPTV remotes have CH+/CH- and colour buttons; Fire TV / Google TV remotes have fast-forward/rewind and a menu button
        val channelKeys = android.view.KeyCharacterMap.deviceHasKey(KeyEvent.KEYCODE_CHANNEL_UP)
        val colourKeys = android.view.KeyCharacterMap.deviceHasKey(KeyEvent.KEYCODE_PROG_RED)
        row.addView(key(if (channelKeys) "CH+" else "▶▶")); row.addView(label("next"))
        row.addView(key(if (channelKeys) "CH−" else "◀◀")); row.addView(label("back"))
        row.addView(key("OK")); legendOkLabel = label("more info"); row.addView(legendOkLabel)
        legendRedLabel = null
        if (colourKeys) for ((c, t) in listOf(RED to "never", GREEN to "like", YEL to "list", BLUE to "stop")) {
            row.addView(dot(c), LinearLayout.LayoutParams(dpi(14f), dpi(14f)))
            val l = label(t); row.addView(l); if (c == RED) legendRedLabel = l
        } else { row.addView(key("☰")); row.addView(label("list")) }
        return row
    }

    /**
     * Collapsed: a compact card in the bottom 40% of the screen, "up next" and "CH+" side by side.
     * Expanded: a full-height card with the same gap of picture on all four sides; the details at the top, the buttons and
     * key hints at the bottom, "up next" and "CH+" stacked three deep, and a larger poster in the middle.
     */
    private fun layoutFor(full: Boolean) {
        val card = full && !look.retro
        (banner.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.height = if (card) MATCH_PARENT else WRAP_CONTENT
            lp.topMargin = if (card) dpi(EDGE) else 0
            banner.layoutParams = lp
        }
        bannerRow.layoutParams = (bannerRow.layoutParams as LinearLayout.LayoutParams).apply { height = if (card) MATCH_PARENT else WRAP_CONTENT }
        bannerRow.gravity = if (full) Gravity.TOP else Gravity.CENTER_VERTICAL
        textCol.layoutParams = (textCol.layoutParams as LinearLayout.LayoutParams).apply { height = if (card) MATCH_PARENT else WRAP_CONTENT }
        spacer.layoutParams = (spacer.layoutParams as LinearLayout.LayoutParams).apply { weight = if (card) 1f else 0f }
        poster.layoutParams = (poster.layoutParams as LinearLayout.LayoutParams).apply {
            width = dpi(if (full) 118f else 80f); height = dpi(if (full) 174f else 118f); marginEnd = dpi(if (full) 26f else 20f) }
        for (box in listOf(nextBox, chBox)) box.orientation = if (full) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        fun pair(first: View, second: View) {
            first.layoutParams = (first.layoutParams as LinearLayout.LayoutParams).apply { width = if (full) MATCH_PARENT else 0; weight = if (full) 0f else 1f }
            second.layoutParams = (second.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (full) MATCH_PARENT else 0; weight = if (full) 0f else 1f
                marginStart = if (full) 0 else dpi(20f); topMargin = if (full) dpi(6f) else 0 }
        }
        pair(upRow, why); pair(chRow, backRow)
        upNext.maxLines = if (full) 3 else 1; chNext.maxLines = if (full) 3 else 1; why.maxLines = if (full) 2 else 1
        legendRow.visibility = if (full) View.GONE else View.VISIBLE        // expanded: the buttons do it all
        summary.maxLines = if (full) (if (look.retro) 14 else 8) else 1
        episodeDesc.maxLines = 4
        banner.requestLayout()
        fitBannerSoon()
    }

    private val fitLater = Runnable { fitBanner() }
    private fun fitBannerSoon() { main.removeCallbacks(fitLater); main.post(fitLater) }

    /**
     * Keeps the banner inside its space so nothing is ever squashed or cut off: the bottom 40% of the screen (gap
     * included) when collapsed, the whole screen less the gap above and below when expanded. Trims the longest text first.
     */
    private fun fitBanner() {
        val screenH = overlay.height.takeIf { it > 0 } ?: return
        val w = banner.width.takeIf { it > 0 } ?: (overlay.width - 2 * dpi(GAP))
        val maxH = if (expanded) screenH - 2 * dpi(EDGE) else (screenH * 0.4f).toInt() - dpi(EDGE)
        val ws = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val hs = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        fun tooTall(): Boolean { banner.measure(ws, hs); return banner.measuredHeight > maxH }
        if (!tooTall()) return
        while (summary.visibility == View.VISIBLE && summary.maxLines > 1 && tooTall()) summary.maxLines = summary.maxLines - 1
        while (episodeDesc.visibility == View.VISIBLE && episodeDesc.maxLines > 1 && tooTall()) episodeDesc.maxLines = episodeDesc.maxLines - 1
        if (episodeDesc.visibility == View.VISIBLE && tooTall()) episodeDesc.visibility = View.GONE
        while (why.maxLines > 1 && tooTall()) why.maxLines = why.maxLines - 1
        while (upNext.maxLines > 1 && tooTall()) { upNext.maxLines = upNext.maxLines - 1; chNext.maxLines = chNext.maxLines - 1 }
        if (summary.visibility == View.VISIBLE && tooTall()) summary.visibility = View.GONE
        banner.requestLayout()
    }

    /** ◀ ▶ in the expanded banner: choose one of its buttons (OK then does it). */
    private fun moveAction(d: Int) {
        actionSel = if (actionSel < 0) (if (d > 0) 0 else actions.size - 1) else (actionSel + d).mod(actions.size)
        legendOkLabel.text = "select"
        renderActions()
        main.removeCallbacks(hideBannerLater); main.postDelayed(hideBannerLater, 30_000)
    }

    private fun focusActions(on: Boolean) {
        if (on && actionSel < 0) actionSel = 0
        if (!on) actionSel = -1
        legendOkLabel.text = if (actionSel >= 0) "select" else "less"
        renderActions()
        main.removeCallbacks(hideBannerLater); main.postDelayed(hideBannerLater, 30_000)
    }

    /** Next/back pick from the remote; closes anything open so the new programme's banner shows cleanly. */
    private fun zap(d: Int) {
        if (listPanel.visibility == View.VISIBLE) hideList()
        if (expanded) collapseBanner()
        act { if (d > 0) Engine.skip() else Engine.back() }
    }

    /** Keeps the banner up a while longer; caught while fading out, it comes back smoothly rather than jumping. */
    private fun keepBanner() {
        if (banner.alpha < 0.99f) { banner.animate().cancel(); banner.animate().alpha(1f).translationY(0f).setDuration(200).start() }
        main.removeCallbacks(hideBannerLater); main.postDelayed(hideBannerLater, if (expanded) 30_000 else 7000)
    }

    private fun renderActions() {
        for (i in 0 until actionRow.childCount) (actionRow.getChildAt(i) as TextView).apply {
            val on = i == actionSel
            setTextColor(if (on) look.accentInk else look.text)
            background = if (look.candy) (if (on) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(CANDY_PINK, CANDY_LILAC)) else GradientDrawable().apply { setColor(look.keyBg) }).apply {
                    cornerRadius = dp(18f); setStroke(dpi(2f), if (on) Color.WHITE else look.keyStroke, dp(6f), dp(4f)) }
                else GradientDrawable().apply { cornerRadius = dp(8f); setColor(if (on) look.accent else look.keyBg); setStroke(dpi(1f), if (on) look.accent else look.keyStroke) }
        }
    }

    /** OK / Info while the banner is up: show everything about the episode. */
    private fun expandBanner() {
        val c = playing ?: return
        expanded = true
        layoutFor(true)
        val ep = c.descr.trim()
        if (ep.isNotEmpty() && !summary.text.contains(ep.take(40))) { episodeDesc.text = "This episode: $ep"; episodeDesc.visibility = View.VISIBLE }
        if (summary.text.isNullOrBlank() && ep.isEmpty()) { summary.text = "No description in the guide for this one."; summary.visibility = View.VISIBLE }
        legendRedLabel?.text = "wrong show?"; legendOkLabel.text = "less"
        actionSel = -1; renderActions(); actionRow.visibility = View.VISIBLE
        fillNextLines(true)
        fitBannerSoon()
        main.removeCallbacks(hideBannerLater); main.postDelayed(hideBannerLater, 30_000)
    }

    private fun collapseBanner() {
        expanded = false
        episodeDesc.visibility = View.GONE
        legendRedLabel?.text = "never"; legendOkLabel.text = "more info"
        actionSel = -1; actionRow.visibility = View.GONE
        layoutFor(false)
        if (playing != null) fillNextLines(false)
        main.removeCallbacks(hideBannerLater); main.postDelayed(hideBannerLater, 7000)
    }

    /** "UP NEXT" (what plays when this ends) and "CH+" (what skipping would play right now); three of each when expanded. */
    private fun fillNextLines(many: Boolean) {
        thread {
            val n = if (many) 3 else 1
            val sched = runCatching { Engine.schedule(n) }.getOrDefault(emptyList())
            val skip = runCatching { Engine.picks(n) }.getOrDefault(emptyList())
            val back = runCatching { Engine.backPreview() }.getOrNull()
            main.post {
                if (many != expanded) return@post
                if (look.retro) {
                    upNext.text = sched.joinToString("\n") { fit("UP NEXT  ${T.hm(it.at)}  ${it.c.title}" + if (many) "  ·  ${shortChannel(it.c.channel)}" else "") }
                    chNext.text = skip.mapIndexed { i, c -> fit((if (i == 0) "CH+  ▸ " else "then ▸ ") + "${c.title}  ·  ${shortChannel(c.channel)}") }.joinToString("\n")
                    backNext.text = back?.let { fit("CH−  ◂ ${it.first}  ·  ${shortChannel(it.second)}") } ?: ""
                } else {
                    upNext.text = sched.joinToString("\n") { fit("${T.hm(it.at)}   ${it.c.title}" + if (many) "  ·  ${shortChannel(it.c.channel)}" else "", 64) }
                    chNext.text = skip.joinToString("\n") { fit("${it.title}  ·  ${shortChannel(it.channel)}", 64) }
                    backNext.text = back?.let { fit("${it.first}  ·  ${shortChannel(it.second)}", 64) } ?: ""
                }
                backRow.visibility = if (back == null) View.INVISIBLE else View.VISIBLE
                chRow.visibility = if (skip.isEmpty()) View.INVISIBLE else View.VISIBLE
                fitBannerSoon()
            }
        }
    }

    /** "UK| BBC ONE NORTHERN IRELAND FHD" → "BBC ONE NORTHERN IRELAND" (no region, no picture-quality tag). */
    private fun shortChannel(ch: String) = ch.substringAfter("| ")
        .replace(Regex("\\s+(FHD|UHD|HD|SD|HEVC|4K|RAW|HQ)(\\s.*)?$", RegexOption.IGNORE_CASE), "").trim()

    /** Keeps a line of the banner on one line. */
    private fun fit(s: String, n: Int = 70) = if (s.length <= n) s else s.take(n - 1).trimEnd() + "…"

    private fun hideBanner() {
        if (expanded) collapseBanner()
        banner.animate().alpha(0f).translationY(dp(30f)).setDuration(450).start()
    }

    private fun showToast(m: String) {
        toast.text = if (look.candy) "🍬 $m" else m; toast.animate().cancel(); toast.alpha = 0f; toast.translationY = -dp(16f)
        toast.animate().alpha(1f).translationY(0f).setDuration(250).withEndAction {
            toast.animate().alpha(0f).setStartDelay(3200).setDuration(400).start() }.start()
    }

    // ---------- the skip-order list (yellow button) ----------

    private fun showList() {
        thread {
            val items = Engine.picks(7)
            main.post {
                listItems = items; listSel = 0; renderList()
                val slideIn = {
                    listPanel.visibility = View.VISIBLE; listPanel.translationX = dp(60f); listPanel.alpha = 0f
                    listPanel.animate().translationX(0f).alpha(1f).setDuration(300).start()
                }
                // the banner closes first, so the list never opens behind it
                if (banner.alpha > 0.05f) {
                    if (expanded) collapseBanner()
                    main.removeCallbacks(hideBannerLater)
                    banner.animate().cancel()
                    banner.animate().alpha(0f).translationY(dp(30f)).setDuration(200).withEndAction { slideIn() }.start()
                } else slideIn()
            }
        }
    }
    private fun hideList() { listPanel.animate().alpha(0f).translationX(dp(60f)).setDuration(250).withEndAction { listPanel.visibility = View.GONE }.start() }
    private fun moveSel(d: Int) { if (listItems.isEmpty()) return; listSel = (listSel + d).mod(listItems.size); renderList() }

    private fun renderList() {
        listRows.removeAllViews()
        listItems.forEachIndexed { i, c ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dpi(12f), dpi(9f), dpi(12f), dpi(9f))
                background = when {
                    i != listSel -> null
                    look.candy -> GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.argb(235, 255, 110, 190), Color.argb(215, 185, 140, 255))).apply {
                        cornerRadius = dp(20f); setStroke(dpi(2f), Color.WHITE, dp(7f), dp(5f)) }
                    look.retro -> GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(Color.argb(150, 255, 43, 214), Color.argb(30, 255, 43, 214))).apply { cornerRadius = dp(12f); setStroke(dpi(1.5f), MAGENTA) }
                    else -> GradientDrawable().apply { cornerRadius = dp(10f); setColor(look.selBg); setStroke(dpi(1f), look.accent) }
                }
            }
            row.addView(if (look.candy) CandyText(this).apply { text = "${i + 1}"; textSize = 22f; minWidth = dpi(38f) }
                        else if (look.retro) ChromeText(this).apply { text = "${i + 1}"; typeface = DISPLAY; textSize = 26f; minWidth = dpi(40f) }
                        else TextView(this).apply { text = "${i + 1}"; typeface = MEDIUM; textSize = 20f; setTextColor(look.accentText); minWidth = dpi(34f) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(10f), 0, 0, 0) }
            val onPink = look.candy && i == listSel
            col.addView(TextView(this).apply { text = c.title; setTextColor(if (onPink) Color.WHITE else look.text); textSize = 18f
                typeface = if (look.retro) Typeface.DEFAULT_BOLD else if (look.candy) BUBBLE else MEDIUM; maxLines = 1
                if (onPink) setShadowLayer(4f, 0f, 1f, CANDY_RASPBERRY) })
            col.addView(TextView(this).apply { text = "${T.hm(c.start)}–${T.hm(c.stop)}  ·  ${c.channel}"; setTextColor(if (onPink) Color.argb(235, 255, 255, 255) else look.muted); textSize = 13f; maxLines = 1 })
            row.addView(col)
            listRows.addView(row)
        }
    }

    // ---------- layout ----------

    private val clockTick = object : Runnable {
        override fun run() { val t = clockText(); clock.text = t; listClock.text = t; main.postDelayed(this, 10_000) }
    }

    /** The time as the look shows it (Freakshake wraps it in hearts). */
    private fun clockText() = if (look.candy) "♡ ${T.localHm()} ♡" else T.localHm()

    /** Freakshake's clock: pink bubble writing on a white sweetie-shaped pill. */
    private fun candyPill(v: TextView) = v.run {
        typeface = BUBBLE; textSize = 17f; setTextColor(CANDY_PINK); setPadding(dpi(12f), dpi(2f), dpi(12f), dpi(4f))
        background = GradientDrawable().apply { cornerRadius = dp(20f); setColor(Color.WHITE); setStroke(dpi(2f), Color.rgb(255, 150, 205)) }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(PlayerView(this).apply {
            id = VIDEO_ID; useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; setShutterBackgroundColor(Color.BLACK)
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay = FrameLayout(this)
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        buildOverlay()
    }

    /** The banner, the skip-order list, the "switching" sign and the toast, in the current look. */
    private fun buildOverlay() {
        look = Look.current()
        val retro = look.retro
        val candy = look.candy
        overlay.removeAllViews()
        switchingAnim?.cancel()
        pearls.forEach { it.stop() }; pearls.clear()
        fun pearl(radius: Float) = PearlDrawable(resources.displayMetrics.density, radius).also { pearls += it; it.start() }

        // banner: a floating card in the calm looks, with the same gap of picture left, right and below (and above too when
        // expanded); a full-width glow in the Retro look
        val gap = dpi(GAP)
        banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; alpha = 0f
            if (retro) {
                setPadding(dpi(48f), dpi(18f), dpi(48f), dpi(18f))
                background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(Color.argb(245, 10, 2, 32), Color.argb(225, 22, 4, 52), Color.argb(0, 22, 4, 52)))
            } else if (candy) {
                setPadding(dpi(24f), dpi(26f), dpi(24f), dpi(16f))      // room at the top for the clouds
                background = pearl(26f)
            } else {
                setPadding(dpi(22f), dpi(14f), dpi(22f), dpi(14f))
                // the card's colour fades towards the top (half as solid there) so more of the picture shows through; the border stays
                val half = Color.argb(Color.alpha(look.panel) / 2, Color.red(look.panel), Color.green(look.panel), Color.blue(look.panel))
                background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(look.panel, half)).apply {
                    cornerRadius = dp(18f); setStroke(dpi(1f), look.panelStroke) }
                elevation = dp(6f)
            }
        }
        if (retro) {
            val neon = View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.TRANSPARENT, MAGENTA, CYAN, Color.TRANSPARENT)) }
            banner.addView(neon, LinearLayout.LayoutParams(MATCH_PARENT, dpi(2f)).apply { bottomMargin = dpi(12f) })
        }
        bannerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }   // artwork centred beside the text
        poster = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(if (retro) 12f else 8f); setColor(Color.argb(120, 0, 0, 0))
                if (retro) setStroke(dpi(2f), MAGENTA) }
            if (retro) setPadding(dpi(2f), dpi(2f), dpi(2f), dpi(2f))
            clipToOutline = true; elevation = dp(if (retro) 8f else 2f)
        }
        bannerRow.addView(poster, LinearLayout.LayoutParams(dpi(80f), dpi(118f)).apply { marginEnd = dpi(20f) })
        textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bannerRow.addView(textCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        banner.addView(bannerRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = if (retro) Gravity.BOTTOM else Gravity.CENTER_VERTICAL }
        if (retro) {
            top.addView(TextView(this).apply { text = "Smart"; typeface = SCRIPT; textSize = 24f; setTextColor(PINK); setShadowLayer(16f, 0f, 0f, MAGENTA)
                setPadding(0, 0, dpi(14f), dpi(4f)) })
            title = ChromeText(this).apply { typeface = DISPLAY; textSize = 32f; maxLines = 1; setShadowLayer(18f, 0f, 3f, Color.argb(160, 255, 95, 162)) }
        } else if (candy) {
            top.addView(TextView(this).apply { text = "🍭"; textSize = 24f }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dpi(6f) })
            title = CandyText(this).apply { textSize = 27f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        } else {
            top.addView(LogoView(this, look.accent), LinearLayout.LayoutParams(dpi(24f), dpi(24f)).apply { marginEnd = dpi(12f) })
            title = TextView(this).apply { typeface = MEDIUM; textSize = 24f; maxLines = 1; setTextColor(look.text)
                ellipsize = android.text.TextUtils.TruncateAt.END }
        }
        top.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        clock = TextView(this).apply {
            if (retro) { typeface = Typeface.MONOSPACE; textSize = 20f; setTextColor(CYAN); setShadowLayer(14f, 0f, 0f, CYAN) }
            else if (candy) candyPill(this)
            else { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textSize = 20f; setTextColor(look.muted) }
            text = clockText() }
        top.addView(clock)
        textCol.addView(top)
        newTag = TextView(this).apply { text = "NEW EPISODE"; textSize = 10f; letterSpacing = 0.18f
            typeface = Typeface.DEFAULT_BOLD; visibility = View.GONE; setPadding(dpi(7f), dpi(2f), dpi(7f), dpi(2f))
            if (retro) { setTextColor(Color.WHITE); background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(MAGENTA, ORANGE)).apply { cornerRadius = dp(6f) } }
            else if (candy) { text = "✨ NEW EPISODE ✨"; setTextColor(Color.WHITE); setShadowLayer(4f, 0f, 1f, CANDY_RASPBERRY)
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(CANDY_PINK, CANDY_LILAC, CANDY_SKY)).apply {
                    cornerRadius = dp(12f); setStroke(dpi(2f), Color.WHITE) } }
            else { setTextColor(look.accentInk); background = GradientDrawable().apply { cornerRadius = dp(5f); setColor(look.accent) } } }
        textCol.addView(newTag, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dpi(4f) })
        sub = TextView(this).apply { textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            if (retro) { setTextColor(CYAN); setShadowLayer(10f, 0f, 0f, Color.argb(160, 41, 240, 255)) }
            else if (candy) { setTextColor(look.accentText); typeface = BUBBLE; setShadowLayer(5f, 0f, 0f, Color.WHITE) }
            else setTextColor(look.accentText) }
        textCol.addView(sub, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dpi(2f) })
        summary = TextView(this).apply { textSize = 14f; setTextColor(look.text2); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE; setLineSpacing(0f, 1.1f) }
        textCol.addView(summary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(3f) })
        episodeDesc = TextView(this).apply { textSize = 14f; setTextColor(if (retro) Color.rgb(255, 236, 200) else look.text2); visibility = View.GONE
            setLineSpacing(0f, 1.1f); ellipsize = android.text.TextUtils.TruncateAt.END }
        textCol.addView(episodeDesc, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(6f) })
        // expanded: pushes what follows to the bottom of the full-height card
        spacer = View(this)
        textCol.addView(spacer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 0f))
        bar = SunsetBar(this, look)
        textCol.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dpi(if (retro) 6f else if (candy) 10f else 4f)).apply { topMargin = dpi(8f) })
        // under the progress bar. Collapsed: "Up next:" with the reasons for this pick beside it, then "CH+:" and "CH−:" side by
        // side. Expanded: stacked, with three each of up next and CH+.
        fun labelView(t: String) = TextView(this).apply {
            text = if (candy) mapOf("Up next:" to "🧁 Up next:", "CH+:" to "☁️ CH+:", "CH−:" to "☁️ CH−:")[t] ?: t else t
            textSize = 14f; setTextColor(if (candy) look.accentText else look.muted); visibility = if (retro) View.GONE else View.VISIBLE
            if (candy) typeface = BUBBLE }
        fun labelParams() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dpi(8f) }
        fun lineView(retroColor: Int, retroGlow: Int) = TextView(this).apply { textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            if (retro) { setTextColor(retroColor); typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); setShadowLayer(10f, 0f, 0f, retroGlow) }
            else { setTextColor(look.text); setLineSpacing(0f, 1.1f); if (candy) typeface = MEDIUM } }
        upNext = lineView(YELLOW, Color.argb(180, 255, 224, 102))
        upRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            addView(labelView("Up next:"), labelParams()); addView(upNext, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
        why = TextView(this).apply { textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (retro) Color.rgb(255, 211, 244) else look.muted) }
        nextBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        nextBox.addView(upRow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        nextBox.addView(why, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dpi(20f) })
        textCol.addView(nextBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(8f) })
        chNext = lineView(PINK, Color.argb(170, 255, 43, 214))
        chRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.INVISIBLE
            addView(labelView("CH+:"), labelParams()); addView(chNext, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
        backNext = lineView(PINK, Color.argb(170, 255, 43, 214))
        backRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.INVISIBLE
            addView(labelView("CH−:"), labelParams()); addView(backNext, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
        chBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chBox.addView(chRow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        chBox.addView(backRow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dpi(20f) })
        textCol.addView(chBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(4f) })
        actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        for ((label, _) in actions) actionRow.addView(TextView(this).apply { text = label; textSize = 14f; typeface = if (candy) BUBBLE else MEDIUM
            setPadding(dpi(14f), dpi(7f), dpi(14f), dpi(7f)) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dpi(10f) })
        textCol.addView(actionRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dpi(12f) })
        legendRow = buildLegend()
        textCol.addView(legendRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dpi(8f) })
        overlay.addView(banner, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            if (!retro) { leftMargin = gap; rightMargin = gap; bottomMargin = dpi(EDGE) } })
        expanded = false; actionSel = -1

        // "switching" sign
        switching = (if (candy) CandyText(this) else TextView(this)).apply {
            visibility = View.GONE
            if (candy) { text = "🍦 Whipping it up… 🍦"; textSize = 30f }
            else if (retro) { text = "▶▶  SWITCHING"; typeface = DISPLAY; textSize = 34f; setTextColor(Color.WHITE); letterSpacing = 0.15f; setShadowLayer(20f, 3f, 0f, MAGENTA) }
            else { text = "Switching…"; typeface = MEDIUM; textSize = 20f; setTextColor(look.text); setPadding(dpi(26f), dpi(12f), dpi(26f), dpi(12f))
                background = GradientDrawable().apply { cornerRadius = dp(28f); setColor(look.panel); setStroke(dpi(1f), look.panelStroke) } }
        }
        overlay.addView(switching, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        switchingAnim = ValueAnimator.ofFloat(if (retro) 0.55f else 0.7f, 1f).apply {
            duration = if (retro) 600 else 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            addUpdateListener { val v = it.animatedValue as Float; switching.alpha = v
                if (candy) { switching.scaleX = 0.9f + 0.12f * v; switching.scaleY = 0.9f + 0.12f * v; switching.rotation = (v - 0.85f) * 20f } }; start() }

        // skip-order list on the right
        listPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            setPadding(dpi(22f), dpi(if (candy) 30f else 22f), dpi(22f), dpi(22f))
            // the same see-through fade as the banner: as solid as before at the bottom, half that at the top
            background = if (candy) pearl(24f) else if (retro) GradientDrawable().apply { setColor(look.panel); cornerRadius = dp(20f); setStroke(dpi(1.5f), look.panelStroke) }
                else GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(look.panel,
                    Color.argb(Color.alpha(look.panel) / 2, Color.red(look.panel), Color.green(look.panel), Color.blue(look.panel)))).apply {
                    cornerRadius = dp(18f); setStroke(dpi(1f), look.panelStroke) }
        }
        // heading with the time in the top right, as on the banner
        val listHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        listHead.addView((if (candy) CandyText(this) else TextView(this)).apply {
            if (candy) { text = "✨ Also on now ✨"; textSize = 20f }
            else if (retro) { text = "ALSO ON NOW  ·  SKIP ORDER"; textSize = 13f; letterSpacing = 0.2f; setTextColor(CYAN); typeface = Typeface.DEFAULT_BOLD; setShadowLayer(10f, 0f, 0f, CYAN) }
            else { text = "Also on now"; textSize = 19f; setTextColor(look.text); typeface = MEDIUM } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        listClock = TextView(this).apply {
            if (retro) { typeface = Typeface.MONOSPACE; textSize = 18f; setTextColor(CYAN); setShadowLayer(12f, 0f, 0f, CYAN) }
            else if (candy) candyPill(this)
            else { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textSize = 20f; setTextColor(look.muted) }
            text = clockText() }
        listHead.addView(listClock)
        listPanel.addView(listHead)
        listPanel.addView(TextView(this).apply {
            text = if (retro) "▲▼ choose   ·   OK watch   ·   ◀ close" else "In skip order   ·   ▲▼ choose   ·   OK watch   ·   ◀ close"
            textSize = 12f; setTextColor(look.muted); setPadding(0, dpi(4f), 0, dpi(10f)) })
        listRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listPanel.addView(listRows)
        overlay.addView(listPanel, FrameLayout.LayoutParams(dpi(470f), MATCH_PARENT, Gravity.END).apply {
            topMargin = dpi(EDGE); bottomMargin = dpi(EDGE); marginEnd = dpi(EDGE) })

        // toast at the top
        toast = TextView(this).apply {
            textSize = 18f; setTextColor(look.text); alpha = 0f; setPadding(dpi(22f), dpi(12f), dpi(22f), dpi(12f))
            background = if (candy) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.WHITE, Color.rgb(255, 205, 233), Color.rgb(232, 214, 255))).apply {
                    cornerRadius = dp(30f); setStroke(dpi(2.5f), CANDY_PINK, dp(8f), dp(5f)) }
                else GradientDrawable().apply { setColor(look.panel); cornerRadius = dp(30f)
                    setStroke(dpi(if (retro) 1.5f else 1f), if (retro) MAGENTA else look.panelStroke) }
            if (candy) typeface = BUBBLE
        }
        overlay.addView(toast, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dpi(36f) })

        // first-run setup: the logo, an address and QR code to open on a phone, and how it's going
        val wasSettingUp = ::setupPanel.isInitialized && setupPanel.visibility == View.VISIBLE
        setupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = if (wasSettingUp) View.VISIBLE else View.GONE
            setBackgroundColor(if (look.id == "white") Color.rgb(246, 244, 239) else if (candy) Color.rgb(255, 222, 241) else if (retro) Color.rgb(10, 2, 32) else Color.rgb(14, 14, 15))
            setPadding(dpi(60f), dpi(20f), dpi(60f), dpi(20f))
        }
        setupPanel.addView(LogoView(this, look.accent), LinearLayout.LayoutParams(dpi(56f), dpi(56f)).apply { bottomMargin = dpi(12f) })
        setupPanel.addView(TextView(this).apply { text = "Welcome to Smart Channel"; textSize = 30f; typeface = MEDIUM; setTextColor(look.text); gravity = Gravity.CENTER })
        setupPanel.addView(TextView(this).apply { text = "To set it up, open this address on a phone or computer on the same Wi-Fi, or scan the code:"
            textSize = 17f; setTextColor(look.text2); gravity = Gravity.CENTER; setPadding(0, dpi(10f), 0, dpi(6f)) })
        setupUrl = TextView(this).apply { textSize = 28f; typeface = MEDIUM; setTextColor(look.accentText); gravity = Gravity.CENTER }
        setupPanel.addView(setupUrl)
        setupQr = android.widget.ImageView(this).apply { setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f))
            background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(Color.WHITE) } }
        setupPanel.addView(setupQr, LinearLayout.LayoutParams(dpi(196f), dpi(196f)).apply { topMargin = dpi(12f); bottomMargin = dpi(12f) })
        setupStatus = TextView(this).apply { textSize = 17f; setTextColor(look.muted); gravity = Gravity.CENTER }
        setupPanel.addView(setupStatus)
        overlay.addView(setupPanel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setupQrFor = ""
    }

    companion object { const val VIDEO_ID = 0x5c01 }
}
