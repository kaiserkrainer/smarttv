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
private const val PANEL_W = 470f       // the side panel (the skip-order list / the history), in dp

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
    @Volatile private var captionsSeen = false      // captions have actually come through on this channel
    private var santaSubs: androidx.media3.ui.SubtitleView? = null
    private val posterCache = android.util.LruCache<String, android.graphics.Bitmap>(24)
    private lateinit var clock: TextView
    private lateinit var switching: TextView
    private lateinit var listPanel: LinearLayout
    private lateinit var listRows: LinearLayout
    private lateinit var listHead: LinearLayout
    private lateinit var toast: TextView
    private var playing: Candidate? = null
    private var listItems: List<Candidate> = emptyList()
    private var listSel = 0
    // the side panel shows either the skip-order list (yellow / guide / ▶) or the history (☰): one box, so opening one
    // always closes the other, and the banner closes for either
    private enum class Panel { PICKS, HISTORY, PROFILES, COMING }
    private var panel = Panel.PICKS
    private var panelLeft = false                       // "Coming up" slides in from the left; the others from the right
    private var historyItems: List<Engine.Past> = emptyList()
    private var profileItems: List<Profiles.P> = emptyList()
    private var comingItems: List<Candidate> = emptyList()
    private var comingLoaded = false
    private var legendScale = 1f                        // the key hints, a little smaller if they'd not fit on one line
    private var historyNext: Map<String, Pair<Long, String>> = emptyMap()
    private lateinit var listTitle: TextView
    private lateinit var listHint: TextView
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
        // North American channels carry their captions inside the video signal (CEA-608), and IPTV streams almost never
        // announce them, so the stream reader is told to always look for them (it doesn't by default). DVB subtitles
        // are found without this; teletext subtitles (some UK/European channels) the player can't read at all.
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().setTsSubtitleFormats(listOf(
            androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA608)
                .setAccessibilityChannel(1).build()))
        player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(http, extractors)).setLoadControl(loadControl).build()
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
                // every channel now has a caption track (it's always looked for), so only count it once captions arrive;
                // any other kind of subtitle track (DVB, a labelled one) counts straight away
                subsAvailable = captionsSeen || tracks.groups.any { g ->
                    g.type == androidx.media3.common.C.TRACK_TYPE_TEXT &&
                        (0 until g.length).any { g.getTrackFormat(it).sampleMimeType != androidx.media3.common.MimeTypes.APPLICATION_CEA608 }
                }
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
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) { fitHatFrame(size) }
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                if (cueGroup.cues.isNotEmpty()) { captionsSeen = true; subsAvailable = true }
                santaSubs?.setCues(cueGroup.cues)                // in Santa mode the subtitles are drawn on top of it all
            }
        })
        Engine.ui = this
        main.post(clockTick)
    }

    override fun onResume() {
        super.onResume()
        Engine.ui = this
        RemoteButtons.attach(this) { e -> boxButton(e) }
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

    override fun onPause() { RemoteButtons.detach(this); super.onPause() }

    override fun onStop() {
        super.onStop()
        // Leaving the screen (Home, or another app) stops the stream so MyTVOnline can use it.
        if (!isChangingConfigurations) {
            setSantaHats(false, quiet = true)
            player.stop(); playing = null
            thread { Engine.close("stopped") }
            Engine.ui = null
        }
    }

    override fun onDestroy() { player.release(); main.removeCallbacksAndMessages(null); super.onDestroy() }

    // ---------- buttons the box keeps (through RemoteButtons / the KeyWatcher accessibility service) ----------

    /**
     * On a Formuler IR1 remote: Guide (KEYCODE_12) opens or closes "Also on now", and the three programmable buttons
     * (F1, F2, F3) switch subtitles, change the look and put Santa hats on faces; the ★ Favourite button (F4) opens
     * "Who's watching?". Only while this screen is showing; everywhere else the buttons stay the box's.
     */
    private fun boxButton(e: KeyEvent): Boolean {
        if (e.keyCode !in setOf(KeyEvent.KEYCODE_12, KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F2, KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F4)) return false
        if (setupPanel.visibility == View.VISIBLE) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) when (e.keyCode) {
            KeyEvent.KEYCODE_12 -> if (listPanel.visibility == View.VISIBLE && panel == Panel.PICKS) hideList() else showList()
            KeyEvent.KEYCODE_F1 -> toggleSubtitles()
            KeyEvent.KEYCODE_F2 -> nextLook()
            KeyEvent.KEYCODE_F3 -> setSantaHats(santa == null)
            KeyEvent.KEYCODE_F4 -> toggleProfiles()
        }
        return true
    }

    /** The next look, in Settings order: black and gold, white and gold, Retro, Freakshake. Every app follows. */
    private fun nextLook() = thread {
        val looks = Settings.THEMES
        val next = looks[(looks.indexOf(Settings.theme()) + 1).mod(looks.size)]
        Settings.save(org.json.JSONObject().put("theme", next))
        val name = mapOf("black" to "Black & gold", "white" to "White & gold", "retro" to "Retro 80s", "freakshake" to "Freakshake")[next] ?: next
        main.post { themeChanged(); main.post { showToast("Look: $name") } }
    }

    private var santa: SantaHats? = null
    private var hatFrame: AspectRatioFrameLayout? = null
    private var festive: FestiveView? = null

    /**
     * Santa mode: hats on faces, snow settling along the bottom, and now and then Santa's sleigh, angels, a peeking
     * reindeer/Santa/snowman, a gingerbread man or presents (see FestiveView), with sleigh bells and a fanfare.
     * The video plays into a TextureView (so its picture can be read for faces) only while it's on.
     */
    private fun setSantaHats(on: Boolean, quiet: Boolean = false) {
        val video = findViewById<PlayerView>(VIDEO_ID)
        val root = video.parent as FrameLayout
        if (on && santa == null) {
            val frame = AspectRatioFrameLayout(this).apply { resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT }
            val texture = android.view.TextureView(this)
            val hats = HatView(this)
            frame.addView(texture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            frame.addView(hats, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            root.addView(frame, root.indexOfChild(video) + 1, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            hatFrame = frame
            fitHatFrame(player.videoSize)
            player.setVideoTextureView(texture)
            santa = SantaHats(texture, hats).also { it.start() }
            // the snow, sleigh and reindeer go over the whole screen, under the banner and the list
            festive = FestiveView(this).also { root.addView(it, root.indexOfChild(frame) + 1, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            // the player's own subtitles are underneath the picture now, so they're shown up here instead, over the snow
            santaSubs = androidx.media3.ui.SubtitleView(this).apply {
                setUserDefaultStyle(); setUserDefaultTextSize(); setBottomPaddingFraction(0.08f)
                setCues(player.currentCues.cues)
            }.also { root.addView(it, root.indexOfChild(festive) + 1, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            // Christmas means the Freakshake look: switch to it if it isn't on already
            thread {
                if (Settings.theme() != "freakshake") {
                    Settings.save(org.json.JSONObject().put("theme", "freakshake"))
                    main.post { themeChanged() }
                }
            }
            if (!quiet) showToast("🎅  Ho ho ho! Santa mode on")
        } else if (!on && santa != null) {
            santa?.stop(); santa = null
            video.player = null; video.player = player            // the picture goes back to the normal video view
            hatFrame?.let { root.removeView(it) }; hatFrame = null
            festive?.let { root.removeView(it) }; festive = null
            santaSubs?.let { root.removeView(it) }; santaSubs = null
            if (!quiet) showToast("Santa mode off")
        }
    }

    private fun fitHatFrame(size: androidx.media3.common.VideoSize) {
        if (size.height > 0) hatFrame?.setAspectRatio(size.width * size.pixelWidthHeightRatio / size.height)
    }

    // ---------- PlayerUi ----------

    override fun play(url: String, c: Candidate) = main.post {
        playing = c
        captionsSeen = false; subsAvailable = false
        santaSubs?.setCues(emptyList())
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
            // ▲ ▼ bring the banner up, as OK does, and never change channel; if it's already up they leave it be (no flicker).
            // In the expanded view they move between "on now", "up next" and the buttons.
            KeyEvent.KEYCODE_DPAD_UP -> when { listOpen -> moveSel(-1); expanded -> moveFocus(-1); bannerUp -> keepBanner(); else -> playing?.let { showBanner(it) } }
            KeyEvent.KEYCODE_DPAD_DOWN -> when { listOpen -> moveSel(1); expanded -> moveFocus(1); bannerUp -> keepBanner(); else -> playing?.let { showBanner(it) } }
            // ◀ ▶: in the expanded view, browse what else is on / other choices for next (nothing changes until OK), or move
            // along the buttons; otherwise ▶ opens the list (it slides in from the right) and ◀ closes it. "Coming up" is on
            // the left, so there it's ▶ that closes it.
            KeyEvent.KEYCODE_DPAD_LEFT -> when { listOpen && panel == Panel.COMING -> {}; listOpen -> hideList(); expanded -> browse(-1); bannerUp -> keepBanner(); else -> playing?.let { showBanner(it) } }
            KeyEvent.KEYCODE_DPAD_RIGHT -> when { listOpen && panel == Panel.COMING -> hideList(); listOpen -> {}; expanded -> browse(1); else -> showList() }
            // Info: "Coming up", the programmes starting soon, to book one ahead (slides in from the left)
            KeyEvent.KEYCODE_INFO -> if (listOpen && panel == Panel.COMING) hideList() else showComing()
            KeyEvent.KEYCODE_PROG_RED -> if (expanded) { collapseBanner(); act { Engine.wrongGuide() } } else act { Engine.never() }
            KeyEvent.KEYCODE_PROG_GREEN -> act { Engine.like() }
            KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_12 -> if (listOpen && panel == Panel.PICKS) hideList() else showList()
            KeyEvent.KEYCODE_MENU -> if (listOpen && panel == Panel.HISTORY) hideList() else showHistory()
            KeyEvent.KEYCODE_PROG_BLUE -> act { Engine.stop(openMyTvOnline = true) }
            KeyEvent.KEYCODE_F1 -> toggleSubtitles()
            KeyEvent.KEYCODE_F2 -> nextLook()
            KeyEvent.KEYCODE_F3 -> setSantaHats(santa == null)
            // ★ Favourite: who's watching
            KeyEvent.KEYCODE_F4, KeyEvent.KEYCODE_BOOKMARK -> toggleProfiles()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                if (listOpen && panel == Panel.COMING) comingItems.getOrNull(listSel)?.let { bookComing(it) }
                else if (listOpen && panel == Panel.PROFILES) profileItems.getOrNull(listSel)?.let { p ->
                    hideList(); thread { Engine.switchProfile(p.id) }     // the engine says "Watching as ..." itself
                }
                else if (listOpen && panel == Panel.HISTORY) historyItems.getOrNull(listSel)?.let { p ->
                    if (p.onNow) { hideList(); act { Engine.returnTo(p) } }
                    else showToast(historyNext[p.title.lowercase()]?.let { (at, ch) -> "${p.title} has ended. Next on ${whenText(at)}, ${shortChannel(ch)}" }
                        ?: "${p.title} has ended, and isn't in the guide again yet.")
                }
                else if (listOpen) { val c = listItems.getOrNull(listSel); hideList(); if (c != null) act { Engine.close("next"); Engine.start(c) } }
                else if (expanded) okInfo()
                else if (banner.alpha < 0.1f) playing?.let { showBanner(it) }
                else expandBanner()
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
            // Santa mode from the phone/tablet, and for trying it out: one of its pop-ups straight away
            // (santa_sleigh, santa_rudolph, santa_santa, santa_snowman, santa_angels, santa_gingerbread, santa_presents,
            // santa_trees, santa_bells, santa_lights, santa_holly; santa_drift fills up the snow along the bottom)
            "santa" -> setSantaHats(santa == null)
            "profiles" -> toggleProfiles()
            "info" -> onKeyDown(KeyEvent.KEYCODE_INFO, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_INFO))
            "santa_flight" -> festive?.show("sleigh")
            "santa_peek" -> festive?.show("rudolph")
            else -> if (name.startsWith("santa_")) festive?.show(name.removePrefix("santa_"))
        }
    }

    // ---------- the on-screen banner ----------

    private val hideBannerLater = Runnable { hideBanner() }

    private fun showBanner(c: Candidate) {
        if (listPanel.visibility == View.VISIBLE) hideList()
        if (expanded) collapseBanner(showBanner = false)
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

    /** The remote's shortcuts, drawn like the real buttons: key badges and coloured dots, at [legendScale] (see [fitLegend]). */
    private fun buildLegend(): LinearLayout {
        val k = legendScale
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val labelColor = if (look.retro) Color.rgb(225, 215, 245) else look.text2
        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f * k; setTextColor(labelColor); setPadding(dpi(6f * k), 0, dpi(16f * k), 0) }
        fun key(t: String) = TextView(this).apply {
            text = t; textSize = 11f * k; typeface = Typeface.DEFAULT_BOLD; setTextColor(if (look.retro) Color.WHITE else look.text)
            setPadding(dpi(7f * k), dpi(2f), dpi(7f * k), dpi(2f))
            background = GradientDrawable().apply { cornerRadius = dp(6f); setColor(look.keyBg); setStroke(dpi(1f), look.keyStroke) } }
        val ring = if (look.id == "white" || look.candy) Color.argb(90, 0, 0, 0) else Color.argb(200, 255, 255, 255)
        fun dot(c: Int) = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dpi(if (look.retro) 2f else 1f), ring) } }
        // IPTV remotes have CH+/CH- and colour buttons; Fire TV / Google TV remotes have fast-forward/rewind and a menu button
        val channelKeys = android.view.KeyCharacterMap.deviceHasKey(KeyEvent.KEYCODE_CHANNEL_UP)
        val colourKeys = android.view.KeyCharacterMap.deviceHasKey(KeyEvent.KEYCODE_PROG_RED)
        row.addView(key(if (channelKeys) "CH+" else "▶▶")); row.addView(label("next"))
        row.addView(key(if (channelKeys) "CH−" else "◀◀")); row.addView(label("back"))
        row.addView(key("OK")); legendOkLabel = label("more info"); row.addView(legendOkLabel)
        row.addView(key("i")); row.addView(label("coming up"))
        legendRedLabel = null
        if (colourKeys) for ((c, t) in listOf(RED to "never", GREEN to "like", YEL to "list", BLUE to "stop")) {
            row.addView(dot(c), LinearLayout.LayoutParams(dpi(14f * k), dpi(14f * k)))
            val l = label(t); row.addView(l); if (c == RED) legendRedLabel = l
        } else { row.addView(key("▶")); row.addView(label("list")) }
        row.addView(key("☰")); row.addView(label("history"))
        row.addView(key("★")); row.addView(label("profiles"))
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
        fitLegend()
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

    /**
     * Keeps the key hints on one line: if they're wider than the banner has room for (beside the artwork, if there is
     * any), they're drawn a little smaller, down to 70%; when there's room again they grow back.
     */
    private fun fitLegend() {
        val w = banner.width.takeIf { it > 0 } ?: (overlay.width.takeIf { it > 0 } ?: return) - 2 * dpi(GAP)
        val art = if (poster.visibility == View.VISIBLE) (poster.layoutParams as LinearLayout.LayoutParams).let { it.width + it.marginEnd } else 0
        val avail = w - banner.paddingLeft - banner.paddingRight - art
        if (avail <= 0) return
        legendRow.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val natural = legendRow.measuredWidth / legendScale
        val want = (avail / natural * 0.98f).coerceIn(0.7f, 1f)
        if (kotlin.math.abs(want - legendScale) < 0.03f && legendRow.measuredWidth <= avail) return
        legendScale = want
        val okText = legendOkLabel.text; val redText = legendRedLabel?.text
        val i = textCol.indexOfChild(legendRow); val lp = legendRow.layoutParams; val vis = legendRow.visibility
        textCol.removeView(legendRow)
        legendRow = buildLegend(); legendRow.visibility = vis
        textCol.addView(legendRow, i, lp)
        legendOkLabel.text = okText; redText?.let { legendRedLabel?.text = it }
    }

    /** ◀ ▶ on the expanded view's buttons: choose one (OK then does it). */
    private fun moveAction(d: Int) {
        actionSel = if (actionSel < 0) (if (d > 0) 0 else actions.size - 1) else (actionSel + d).mod(actions.size)
        renderActions()
        keepBanner()
    }

    /** Next/back pick from the remote; closes anything open so the new programme's banner shows cleanly. */
    private fun zap(d: Int) {
        if (listPanel.visibility == View.VISIBLE) hideList()
        if (expanded) collapseBanner(showBanner = false)
        act { if (d > 0) Engine.skip() else Engine.back() }
    }

    /** Keeps the banner (or the expanded view) up a while longer; caught while fading out, it comes back smoothly. */
    private fun keepBanner() {
        if (!expanded && banner.alpha < 0.99f) { banner.animate().cancel(); banner.animate().alpha(1f).translationY(0f).setDuration(200).start() }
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

    // ---------- the expanded view (OK on the banner): on now and up next, each in full with its artwork ----------
    // ▲ ▼ choose "on now", "up next" or the buttons; ◀ ▶ browse what else is on now / other choices for next (nothing
    // changes while browsing); OK watches the one shown now, or locks in the one shown as up next.

    private lateinit var infoCard: LinearLayout
    private lateinit var nowCard: ShowCard
    private lateinit var nextCard: ShowCard
    private lateinit var infoHint: TextView
    private lateinit var infoClock: TextView
    private var focus = 0                                         // 0: on now, 1: up next, 2: the buttons
    private var nowOptions: List<Candidate> = emptyList(); private var nowIdx = 0
    private var nextOptions: List<Engine.Slot> = emptyList(); private var nextIdx = 0
    private var nextLoading = false
    private var booked: List<Engine.Booking> = emptyList()          // what's booked (locked in as up next, or booked ahead)
    private class Art(val bmp: android.graphics.Bitmap?, val text: String, val info: ShowInfo.Info?)
    private val artMemo = android.util.LruCache<String, Art>(60)

    private fun same(a: Candidate?, b: Candidate?) = a != null && b != null && a.guideKey == b.guideKey && a.start == b.start
    private fun isBooked(c: Candidate?) = booked.any { same(it.c, c) }

    /** OK on the banner: the full view, starting on what's on now. */
    private fun expandBanner() {
        val c = playing ?: return
        expanded = true
        focus = 0; nowIdx = 0; nextIdx = 0; actionSel = -1
        nowOptions = listOf(c); nextOptions = emptyList(); nextLoading = true
        renderActions(); renderInfo()
        main.removeCallbacks(hideBannerLater)
        banner.animate().cancel(); banner.animate().alpha(0f).setDuration(150).start()
        infoCard.animate().cancel(); infoCard.visibility = View.VISIBLE; infoCard.alpha = 0f; infoCard.translationY = dp(24f)
        infoCard.animate().alpha(1f).translationY(0f).setDuration(260).start()
        main.postDelayed(hideBannerLater, 30_000)
        thread {
            // what else is on now (the skip order), and up next as planned: both quick
            val others = runCatching { Engine.picks(12) }.getOrDefault(emptyList()).filter { !same(it, c) && it.titleKey != c.titleKey }
            val planned = runCatching { Engine.schedule(1) }.getOrDefault(emptyList())
            val bk = runCatching { Engine.bookings() }.getOrDefault(emptyList())
            main.post {
                if (!expanded || !same(playing, c)) return@post
                nowOptions = listOf(c) + others; booked = bk
                if (nextOptions.isEmpty()) nextOptions = planned
                renderInfo()
            }
            // the other choices for next take a moment longer (the guide is ranked for when this ends)
            val more = runCatching { Engine.upNextOptions(10) }.getOrDefault(planned)
            main.post {
                if (!expanded || !same(playing, c)) return@post
                val keep = nextOptions.getOrNull(nextIdx)?.c
                nextOptions = more; nextLoading = false
                nextIdx = more.indexOfFirst { same(it.c, keep) }.coerceAtLeast(0)
                renderInfo()
            }
        }
    }

    /** Back to the compact banner (or nothing, when something else takes over the screen). */
    private fun collapseBanner(showBanner: Boolean = true) {
        if (!expanded) return
        expanded = false; actionSel = -1
        infoCard.animate().cancel()
        infoCard.animate().alpha(0f).translationY(dp(24f)).setDuration(200).withEndAction { if (!expanded) infoCard.visibility = View.GONE }.start()
        main.removeCallbacks(hideBannerLater)
        if (showBanner && playing != null) {
            fillNextLines(false)
            banner.animate().cancel(); banner.animate().alpha(1f).translationY(0f).setDuration(250).start()
            main.postDelayed(hideBannerLater, 7000)
        }
    }

    /** ▲ ▼ in the expanded view: on now → up next → the buttons. */
    private fun moveFocus(d: Int) {
        val was = focus
        focus = (focus + d).coerceIn(0, 2)
        // browsing is only a look: moving off a half puts it back to what's on, or to what's locked in / planned for next
        if (was == 0 && focus != 0) nowIdx = 0
        if (was == 1 && focus != 1) nextIdx = nextOptions.indexOfFirst { isBooked(it.c) }.coerceAtLeast(0)
        actionSel = if (focus == 2) actionSel.coerceAtLeast(0) else -1
        renderActions(); renderInfo(); keepBanner()
    }

    /** ◀ ▶ in the expanded view: show the next / previous choice (nothing changes until OK). */
    private fun browse(d: Int) {
        when (focus) {
            0 -> if (nowOptions.size > 1) nowIdx = (nowIdx + d).mod(nowOptions.size)
            1 -> if (nextOptions.size > 1) nextIdx = (nextIdx + d).mod(nextOptions.size)
            else -> { moveAction(d); return }
        }
        renderInfo(); keepBanner()
    }

    /** OK in the expanded view: watch the show chosen under "on now", lock in the one under "up next", or press the button. */
    private fun okInfo() {
        when (focus) {
            0 -> {
                val c = nowOptions.getOrNull(nowIdx)
                if (nowIdx == 0 || c == null) collapseBanner()
                else { collapseBanner(showBanner = false); act { Engine.close("next"); Engine.start(c) } }
            }
            1 -> {
                val s = nextOptions.getOrNull(nextIdx) ?: return
                booked = booked.filter { kotlin.math.abs(it.at - s.at) >= 300 } + Engine.Booking(s.c, s.at); renderInfo()   // locked in straight away
                keepBanner()
                thread {
                    val r = Engine.lockNext(s.c)
                    val bk = runCatching { Engine.bookings() }.getOrDefault(emptyList())
                    main.post { booked = bk; showToast(r.optString("message")); if (expanded) renderInfo() }
                }
            }
            else -> if (actionSel >= 0) { val a = actions[actionSel]; collapseBanner(); act { a.second() } }
        }
    }

    /** Fills both halves of the expanded view, and the key hint at the bottom, from the current choices. */
    private fun renderInfo() {
        val c = playing ?: return
        val shownNow = nowOptions.getOrNull(nowIdx) ?: c
        val alt = nowIdx > 0
        nowCard.show(shownNow,
            if (alt) "ALSO ON NOW  ·  ${nowIdx} OF ${nowOptions.size - 1}" else "ON NOW",
            if (alt) "OK  watch this now" else "", focus == 0, nowOptions.size > 1)
        val s = nextOptions.getOrNull(nextIdx)
        if (s == null) nextCard.empty("UP NEXT", if (nextLoading) "Working out what's next…" else "Nothing planned yet", focus == 1)
        else {
            val locked = isBooked(s.c)
            val choice = if (nextOptions.size > 1) "  ·  CHOICE ${nextIdx + 1} OF ${nextOptions.size}" else ""
            nextCard.show(s.c, "UP NEXT AT ${T.hm(s.at)}$choice",
                if (locked) "✓  Locked in" else if (focus == 1) "OK  lock it in" else "", focus == 1, nextOptions.size > 1)
        }
        infoHint.text = when (focus) {
            0 -> "▲▼ choose   ·   ◀ ▶ what else is on   ·   OK " + (if (alt) "watch this now" else "less") + "   ·   BACK close"
            1 -> "▲▼ choose   ·   ◀ ▶ other choices for next   ·   OK lock it in   ·   BACK close"
            else -> "◀ ▶ choose a button   ·   OK press it   ·   ▲ back up   ·   BACK close"
        }
        fitInfoSoon()
    }

    private val fitInfoLater = Runnable { fitInfo() }
    private fun fitInfoSoon() { main.removeCallbacks(fitInfoLater); main.post(fitInfoLater) }

    /** Keeps the expanded view inside the screen: the descriptions give up lines first, up next's before on now's. */
    private fun fitInfo() {
        if (!expanded) return
        val h = overlay.height.takeIf { it > 0 } ?: return
        val w = infoCard.width.takeIf { it > 0 } ?: (overlay.width - 2 * dpi(GAP))
        val maxH = h - 2 * dpi(EDGE)
        val ws = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val hs = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        fun tooTall(): Boolean {
            // the spacer stretches when there's room, so measure with it at nothing
            infoCard.measure(ws, hs); return infoCard.measuredHeight > maxH
        }
        if (!tooTall()) return
        val cards = listOf(nextCard, nowCard)           // up next gives way first
        for (card in cards) if (card.episode.visibility == View.VISIBLE && card.episode.maxLines > 1 && tooTall()) card.episode.maxLines = 1
        // one line at a time from the longer description (only ones showing, and never more than a few rounds)
        var rounds = 0
        while (tooTall() && rounds++ < 12) {
            val card = cards.filter { it.summary.visibility == View.VISIBLE && it.summary.maxLines in 2..12 }.maxByOrNull { it.summary.maxLines } ?: break
            card.summary.maxLines = card.summary.maxLines - 1
        }
        for (card in cards) if (tooTall() && card.episode.visibility == View.VISIBLE) card.episode.visibility = View.GONE
        for (card in cards) if (tooTall() && card.summary.visibility == View.VISIBLE) card.summary.visibility = View.GONE
        infoCard.requestLayout()
    }

    /** The highlight behind the chosen half of the expanded view. */
    private fun cardBackground(selected: Boolean): android.graphics.drawable.Drawable? = when {
        !selected -> null
        look.candy -> GradientDrawable().apply { cornerRadius = dp(22f); setColor(Color.argb(150, 255, 255, 255)); setStroke(dpi(2f), CANDY_PINK, dp(8f), dp(5f)) }
        look.retro -> GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.argb(105, 255, 43, 214), Color.argb(22, 255, 43, 214))).apply {
            cornerRadius = dp(14f); setStroke(dpi(1.5f), MAGENTA) }
        else -> GradientDrawable().apply { cornerRadius = dp(14f); setColor(look.selBg); setStroke(dpi(1f), look.accent) }
    }

    private fun arrowView(t: String) = TextView(this).apply {
        text = t; textSize = 30f; gravity = Gravity.CENTER; visibility = View.INVISIBLE
        if (look.retro) { setTextColor(CYAN); setShadowLayer(14f, 0f, 0f, CYAN) }
        else if (look.candy) { setTextColor(CANDY_PINK); setShadowLayer(6f, 0f, 0f, Color.WHITE) }
        else setTextColor(look.accent)
    }

    /** TVmaze / TMDB artwork and description for a show (looked up if we don't have it yet; remembered for browsing). */
    private fun fetchArt(c: Candidate): Art? {
        artMemo.get(c.titleKey)?.let { return it }
        var info = ShowInfo.get(c.titleKey)
        if (info == null) {
            ShowInfo.request(c.title, Names.prefix(c.channel), urgent = true, channel = c.channel, minutes = (c.stop - c.start) / 60)
            Thread.sleep(3500); info = ShowInfo.get(c.titleKey)
        }
        if (info == null) return null
        if (!info.found) return Art(null, "", info).also { artMemo.put(c.titleKey, it) }
        val bmp = info.poster.takeIf { it.isNotEmpty() }?.let { url ->
            posterCache.get(url) ?: runCatching {
                Net.open(url).inputStream.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }) }
            }.getOrNull()?.also { posterCache.put(url, it) }
        }
        val meta = listOfNotNull(info.year.takeIf { it > 0 }?.toString(), info.rating.takeIf { it > 0 }?.let { "★ %.1f".format(it) },
            info.genres.take(2).joinToString(" / ").takeIf { it.isNotEmpty() })
        val text = (if (meta.isNotEmpty()) meta.joinToString("  ·  ") + "   —   " else "") + info.summary
        return Art(bmp, text, info).also { artMemo.put(c.titleKey, it) }
    }

    /** One half of the expanded view, laid out like the banner: artwork, title, channel and time, reasons, description. */
    private inner class ShowCard(val isNow: Boolean) {
        val root = LinearLayout(this@PlayerActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(4f), dpi(10f), dpi(4f), dpi(10f)) }
        val left = arrowView("◀")
        val right = arrowView("▶")
        val art = FrameLayout(this@PlayerActivity).apply {
            background = GradientDrawable().apply { cornerRadius = dp(if (look.retro) 12f else 8f); setColor(Color.argb(60, 128, 128, 128))
                if (look.retro) setStroke(dpi(2f), MAGENTA) else if (look.candy) setStroke(dpi(3f), Color.WHITE) }
            clipToOutline = true; elevation = dp(if (look.retro) 8f else 2f)
        }
        val initial = TextView(this@PlayerActivity).apply { gravity = Gravity.CENTER; textSize = 44f; typeface = MEDIUM; setTextColor(look.muted) }
        val img = android.widget.ImageView(this@PlayerActivity).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
        val label = TextView(this@PlayerActivity).apply { textSize = 12f; letterSpacing = 0.14f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (look.retro) { setTextColor(CYAN); setShadowLayer(10f, 0f, 0f, CYAN) }
            else if (look.candy) { typeface = BUBBLE; textSize = 14f; letterSpacing = 0.05f; setTextColor(look.accentText) }
            else setTextColor(look.accentText) }
        val status = TextView(this@PlayerActivity).apply { textSize = 12f; typeface = Typeface.DEFAULT_BOLD; visibility = View.GONE
            setPadding(dpi(9f), dpi(3f), dpi(9f), dpi(3f))
            if (look.retro) { setTextColor(Color.WHITE); background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(MAGENTA, ORANGE)).apply { cornerRadius = dp(7f) } }
            else if (look.candy) { typeface = BUBBLE; setTextColor(Color.WHITE); setShadowLayer(3f, 0f, 1f, CANDY_RASPBERRY)
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(CANDY_PINK, CANDY_LILAC)).apply { cornerRadius = dp(12f); setStroke(dpi(2f), Color.WHITE) } }
            else { setTextColor(look.accentInk); background = GradientDrawable().apply { cornerRadius = dp(6f); setColor(look.accent) } } }
        val title: TextView = when {
            look.retro -> ChromeText(this@PlayerActivity).apply { typeface = DISPLAY; textSize = 27f; maxLines = 1; setShadowLayer(18f, 0f, 3f, Color.argb(160, 255, 95, 162)) }
            look.candy -> CandyText(this@PlayerActivity).apply { textSize = 24f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            else -> TextView(this@PlayerActivity).apply { typeface = MEDIUM; textSize = 23f; maxLines = 1; setTextColor(look.text); ellipsize = android.text.TextUtils.TruncateAt.END }
        }
        val sub = TextView(this@PlayerActivity).apply { textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            if (look.retro) { setTextColor(CYAN); setShadowLayer(10f, 0f, 0f, Color.argb(160, 41, 240, 255)) }
            else if (look.candy) { setTextColor(look.accentText); typeface = BUBBLE; setShadowLayer(5f, 0f, 0f, Color.WHITE) }
            else setTextColor(look.accentText) }
        val why = TextView(this@PlayerActivity).apply { textSize = 13.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (look.retro) Color.rgb(255, 211, 244) else look.muted) }
        val summary = TextView(this@PlayerActivity).apply { textSize = 14f; setTextColor(look.text2); ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.1f); visibility = View.GONE; maxLines = 3 }
        val episode = TextView(this@PlayerActivity).apply { textSize = 14f; setTextColor(if (look.retro) Color.rgb(255, 236, 200) else look.text2)
            ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f); visibility = View.GONE; maxLines = 2 }
        val bar: SunsetBar? = if (isNow) SunsetBar(this@PlayerActivity, look) else null
        var shown: Candidate? = null

        init {
            art.addView(initial, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            art.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            root.addView(left, LinearLayout.LayoutParams(dpi(40f), WRAP_CONTENT))
            root.addView(art, LinearLayout.LayoutParams(dpi(104f), dpi(152f)).apply { marginEnd = dpi(22f) })
            val col = LinearLayout(this@PlayerActivity).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(this@PlayerActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            head.addView(status, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dpi(10f) })
            if (isNow) head.addView(infoClock, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dpi(16f) })
            col.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            col.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(2f) })
            col.addView(sub, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(1f) })
            col.addView(why, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(2f) })
            col.addView(summary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(5f) })
            col.addView(episode, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(4f) })
            bar?.let { col.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, dpi(if (look.retro) 6f else if (look.candy) 10f else 4f)).apply { topMargin = dpi(8f) }) }
            root.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            root.addView(right, LinearLayout.LayoutParams(dpi(40f), WRAP_CONTENT))
        }

        /** Shows [c]: the label above it, a status pill ("OK  lock it in"), whether it's chosen, and the ◀ ▶ arrows. */
        fun show(c: Candidate, labelText: String, statusText: String, selected: Boolean, browsable: Boolean) {
            label.text = labelText
            status.text = statusText; status.visibility = if (statusText.isEmpty()) View.GONE else View.VISIBLE
            root.background = cardBackground(selected)
            val arrows = if (selected && browsable) View.VISIBLE else View.INVISIBLE
            left.visibility = arrows; right.visibility = arrows
            if (same(shown, c)) return
            shown = c
            title.text = c.title
            sub.text = "${shortChannel(c.channel)}  ·  ${T.hm(c.start)}–${T.hm(c.stop)}"
            why.text = c.why.joinToString(if (look.retro) "  ✦  " else if (look.candy) "  💖  " else "  ·  ")
            why.visibility = if (c.why.isEmpty()) View.GONE else View.VISIBLE
            bar?.fraction = if (c.stop > c.start) ((T.now() - c.start).toFloat() / (c.stop - c.start)).coerceIn(0f, 1f) else 0f
            initial.text = c.title.take(1).uppercase(); img.setImageDrawable(null)
            summary.visibility = View.GONE; summary.maxLines = if (isNow) 4 else 3
            val ep = c.descr.trim()
            episode.text = if (ep.isNotEmpty()) "This episode: $ep" else ""; episode.maxLines = 2
            episode.visibility = if (ep.isEmpty()) View.GONE else View.VISIBLE
            val memo = artMemo.get(c.titleKey)
            if (memo != null) apply(memo, c)
            else thread { val a = runCatching { fetchArt(c) }.getOrNull(); if (a != null) main.post { if (same(shown, c)) apply(a, c) } }
        }

        private fun apply(a: Art, c: Candidate) {
            if (a.bmp != null) { img.setImageBitmap(a.bmp); img.alpha = 0f; img.animate().alpha(1f).setDuration(250).start() }
            if (a.text.isNotBlank()) {
                summary.text = a.text; summary.visibility = View.VISIBLE
                if (c.descr.isNotBlank() && a.text.contains(c.descr.trim().take(40))) episode.visibility = View.GONE
            }
            if (ShowInfo.isNewEpisode(a.info, c.start)) sub.text = "${shortChannel(c.channel)}  ·  ${T.hm(c.start)}–${T.hm(c.stop)}  ·  NEW EPISODE"
            fitInfoSoon()
        }

        /** Nothing to show here yet (or at all). */
        fun empty(labelText: String, text: String, selected: Boolean) {
            shown = null
            label.text = labelText; status.visibility = View.GONE
            root.background = cardBackground(selected); left.visibility = View.INVISIBLE; right.visibility = View.INVISIBLE
            title.text = text; sub.text = ""; why.visibility = View.GONE; summary.visibility = View.GONE; episode.visibility = View.GONE
            initial.text = ""; img.setImageDrawable(null)
        }
    }

    /** "UP NEXT" (what plays when this ends) and "CH+" (what skipping would play right now). */
    private fun fillNextLines(many: Boolean) {
        thread {
            val n = if (many) 3 else 1
            val sched = runCatching { Engine.schedule(n) }.getOrDefault(emptyList())
            val skip = runCatching { Engine.picks(n) }.getOrDefault(emptyList())
            val back = runCatching { Engine.backPreview() }.getOrNull()
            val bk = runCatching { Engine.bookings() }.getOrDefault(emptyList())
            fun mark(s: Engine.Slot) = if (bk.any { same(it.c, s.c) }) "  ·  locked in" else ""
            main.post {
                if (expanded) return@post
                if (look.retro) {
                    upNext.text = sched.joinToString("\n") { fit("UP NEXT  ${T.hm(it.at)}  ${it.c.title}" + mark(it) + if (many) "  ·  ${shortChannel(it.c.channel)}" else "") }
                    chNext.text = skip.mapIndexed { i, c -> fit((if (i == 0) "CH+  ▸ " else "then ▸ ") + "${c.title}  ·  ${shortChannel(c.channel)}") }.joinToString("\n")
                    backNext.text = back?.let { fit("CH−  ◂ ${it.first}  ·  ${shortChannel(it.second)}") } ?: ""
                } else {
                    upNext.text = sched.joinToString("\n") { fit("${T.hm(it.at)}   ${it.c.title}" + mark(it) + if (many) "  ·  ${shortChannel(it.c.channel)}" else "", 64) }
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
        if (expanded) collapseBanner(showBanner = false)
        banner.animate().alpha(0f).translationY(dp(30f)).setDuration(450).start()
    }

    private fun showToast(m: String) {
        toast.text = if (look.candy) "🍬 $m" else m; toast.animate().cancel(); toast.alpha = 0f; toast.translationY = -dp(16f)
        toast.animate().alpha(1f).translationY(0f).setDuration(250).withEndAction {
            toast.animate().alpha(0f).setStartDelay(3200).setDuration(400).start() }.start()
    }

    // ---------- the side panel: the skip-order list (yellow button) or the history (☰ menu button) ----------

    private fun showList() = openPanel(Panel.PICKS)
    private fun showHistory() = openPanel(Panel.HISTORY)
    private fun showComing() = openPanel(Panel.COMING)
    private fun toggleProfiles() { if (listPanel.visibility == View.VISIBLE && panel == Panel.PROFILES) hideList() else openPanel(Panel.PROFILES) }

    /** How far a panel slides in from: the right for the others, the left for "Coming up". */
    private fun slideFrom() = dp(60f) * (if (panelLeft) -1 else 1)

    /**
     * Opens the side panel with the skip-order list, the history, the profiles or "Coming up" (on the left). The banner
     * and the expanded view close first, so the panel never opens behind them; if the panel is already open with another
     * list on the same side, it just switches over.
     */
    private fun openPanel(which: Panel) {
        // "Coming up" ranks the guide for the next few hours, so it opens straight away and fills in a moment later
        if (which == Panel.COMING) {
            comingItems = emptyList(); comingLoaded = false
            thread {
                val coming = runCatching { Engine.upcoming(7) }.getOrDefault(emptyList())
                val bk = runCatching { Engine.bookings() }.getOrDefault(emptyList())
                main.post { comingItems = coming; comingLoaded = true; booked = bk; if (panel == Panel.COMING) { listSel = 0; renderList() } }
            }
        }
        thread {
            val items = if (which == Panel.PICKS) Engine.picks(7) else emptyList()
            val past = if (which == Panel.HISTORY) runCatching { Engine.history(15) }.getOrDefault(emptyList()) else emptyList()
            val people = if (which == Panel.PROFILES) runCatching { Profiles.list() }.getOrDefault(emptyList()) else emptyList()
            val watching = if (which == Panel.PROFILES) runCatching { Profiles.activeId() }.getOrDefault(Profiles.MAIN) else ""
            main.post {
                val left = which == Panel.COMING
                val sideChanged = left != panelLeft
                if (sideChanged && listPanel.visibility == View.VISIBLE) { listPanel.animate().cancel(); listPanel.visibility = View.GONE }
                panelLeft = left
                (listPanel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    lp.gravity = if (left) Gravity.START else Gravity.END; lp.marginStart = dpi(EDGE); lp.marginEnd = dpi(EDGE); listPanel.layoutParams = lp }
                panel = which; listItems = items; historyItems = past; historyNext = emptyMap(); profileItems = people
                listSel =if (which == Panel.PROFILES) people.indexOfFirst { it.id == watching }.coerceAtLeast(0) else 0
                setListHeading(); renderList()
                if (listPanel.visibility == View.VISIBLE) {          // already open (or closing): stay open, showing this one
                    listPanel.animate().cancel(); listPanel.animate().translationX(0f).alpha(1f).setDuration(200).start()
                    return@post
                }
                val slideIn = {
                    listPanel.visibility = View.VISIBLE; listPanel.translationX = slideFrom(); listPanel.alpha = 0f
                    listPanel.animate().translationX(0f).alpha(1f).setDuration(300).start()
                }
                // the banner (or the expanded view) closes first, so the list never opens behind it
                if (expanded) collapseBanner(showBanner = false)
                if (banner.alpha > 0.05f) {
                    main.removeCallbacks(hideBannerLater)
                    banner.animate().cancel()
                    banner.animate().alpha(0f).translationY(dp(30f)).setDuration(200).withEndAction { slideIn() }.start()
                } else slideIn()
            }
            // when the shows that have ended are next on: looked up after the panel is showing (it's a slower search)
            if (which == Panel.HISTORY && past.any { !it.onNow }) {
                val next = runCatching { Engine.nextAirings(past) }.getOrDefault(emptyMap())
                main.post { if (panel == Panel.HISTORY && historyItems === past) { historyNext = next; renderList() } }
            }
        }
    }
    private fun hideList() { listPanel.animate().alpha(0f).translationX(slideFrom()).setDuration(250).withEndAction { listPanel.visibility = View.GONE }.start() }

    /** OK on a programme in "Coming up": book it (it comes on at its start, whatever is on then); OK again un-books it. */
    private fun bookComing(c: Candidate) {
        val already = isBooked(c)
        thread {
            val r = if (already) Engine.cancelBooking(c) else Engine.book(c, c.start)
            val bk = runCatching { Engine.bookings() }.getOrDefault(emptyList())
            main.post {
                booked = bk
                showToast(r.optString("message") + if (already) "" else " It'll switch over then.")
                if (panel == Panel.COMING) renderList()
            }
        }
    }

    private fun moveSel(d: Int) {
        val n = when (panel) { Panel.HISTORY -> historyItems.size; Panel.PROFILES -> profileItems.size; Panel.COMING -> comingItems.size; else -> listItems.size }
        if (n == 0) return
        listSel = (listSel + d).mod(n); renderList()
    }

    private fun setListHeading() {
        val history = panel == Panel.HISTORY
        val people = panel == Panel.PROFILES
        val coming = panel == Panel.COMING
        listTitle.text = when {
            coming && look.candy -> "✨ Coming up ✨"
            coming && look.retro -> "COMING UP  ·  BOOK AHEAD"
            coming -> "Coming up"
            people && look.candy -> "✨ Who's watching? ✨"
            people && look.retro -> "WHO'S WATCHING?"
            people -> "Who's watching?"
            look.candy -> if (history) "✨ Your history ✨" else "✨ Also on now ✨"
            look.retro -> if (history) "HISTORY  ·  WATCHED LATELY" else "ALSO ON NOW  ·  SKIP ORDER"
            else -> if (history) "History" else "Also on now"
        }
        listHint.text = when {
            coming && look.retro -> "▲▼ choose   ·   OK book it   ·   ▶ close"
            coming -> "Starting soon   ·   ▲▼ choose   ·   OK book it   ·   ▶ close"
            people && look.retro -> "▲▼ choose   ·   OK switch   ·   ◀ close"
            people -> "Each has their own picks   ·   ▲▼ choose   ·   OK switch   ·   ◀ close"
            history && look.retro -> "▲▼ choose   ·   OK go back to it   ·   ◀ close"
            history -> "Watched lately   ·   ▲▼ choose   ·   OK go back to it   ·   ◀ close"
            look.retro -> "▲▼ choose   ·   OK watch   ·   ◀ close"
            else -> "In skip order   ·   ▲▼ choose   ·   OK watch   ·   ◀ close"
        }
        // the hint stays on one line, a touch smaller if it must
        listHint.isSingleLine = true; listHint.ellipsize = android.text.TextUtils.TruncateAt.END
        val w = dpi(PANEL_W) - listPanel.paddingLeft - listPanel.paddingRight
        val full = Paint(listHint.paint).apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics) }
            .measureText(listHint.text.toString())
        listHint.textSize = if (full <= w) 12f else (12f * w / full).coerceAtLeast(10f)
    }

    /** "today 20:00", "tomorrow 06:30", "Tue 21:00". */
    private fun whenText(at: Long): String {
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochSecond(at).atZone(zone).toLocalDate()
        val today = java.time.LocalDate.now(zone)
        val name = when (day) {
            today -> "today"; today.plusDays(1) -> "tomorrow"
            else -> day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK)
        }
        return "$name ${T.hm(at)}"
    }

    /** The background of a row in the side panel: highlighted when it's the chosen one. */
    private fun rowBackground(selected: Boolean) = when {
        !selected -> null
        look.candy -> GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.argb(235, 255, 110, 190), Color.argb(215, 185, 140, 255))).apply {
            cornerRadius = dp(20f); setStroke(dpi(2f), Color.WHITE, dp(7f), dp(5f)) }
        look.retro -> GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.argb(150, 255, 43, 214), Color.argb(30, 255, 43, 214))).apply { cornerRadius = dp(12f); setStroke(dpi(1.5f), MAGENTA) }
        else -> GradientDrawable().apply { cornerRadius = dp(10f); setColor(look.selBg); setStroke(dpi(1f), look.accent) }
    }

    /** The panel's rows: the skip-order list (numbered) or the history (when each was on, and whether it still is). */
    private fun renderList() {
        fun note(s: String) { listRows.removeAllViews()
            listRows.addView(TextView(this).apply { text = s; textSize = 15f; setTextColor(look.muted); setPadding(dpi(12f), dpi(12f), dpi(12f), 0) }) }
        if (panel == Panel.PROFILES) fillRows(profileItems.size) { i -> profileRow(i) }
        else if (panel == Panel.COMING) {
            if (comingItems.isEmpty()) note(if (comingLoaded) "Nothing worth booking in the next three hours." else "Finding what's coming up…")
            else fillRows(comingItems.size) { i -> comingRow(i) }
        }
        else if (panel == Panel.HISTORY) {
            if (historyItems.isEmpty()) note("Nothing watched in the last two days yet.")
            else fillRows(historyItems.size) { i -> historyRow(i) }
        } else fillRows(listItems.size) { i ->
            val c = listItems[i]
            panelRow("${i + 1}", true, c.title, "${T.hm(c.start)}–${T.hm(c.stop)}  ·  ${c.channel}", look.muted, i == listSel)
        }
    }

    /** A programme starting soon: its start time, its title, the channel, and whether it's booked. */
    private fun comingRow(i: Int): View {
        val c = comingItems[i]
        val bk = isBooked(c)
        val detail = (if (bk) "✓ Booked  ·  " else "") + "${shortChannel(c.channel)}  ·  till ${T.hm(c.stop)}"
        return panelRow(T.hm(c.start), false, c.title, detail, if (bk) look.accentText else look.muted, i == listSel)
    }

    /** A profile: its initial, its name, and whether it's the one watching now. */
    private fun profileRow(i: Int): View {
        val p = profileItems[i]
        val now = p.id == Profiles.activeId()
        val kind = when { p.kids -> "Kids' programmes only"; p.id == Profiles.MAIN -> "The household's picks"; else -> "Their own picks" }
        return panelRow(p.name.take(1).uppercase(), true, p.name, if (now) "▶ Watching now  ·  $kind" else kind,
            if (now) look.accentText else look.muted, i == listSel)
    }

    private fun historyRow(i: Int): View {
        val p = historyItems[i]
        val channel = shortChannel(p.channel)
        val status = when {
            p.onNow && (p.guideKey.isEmpty() || p.guideKey.startsWith("ev:")) -> "▶ Still on  ·  $channel"
            p.onNow -> "▶ On now, till ${T.hm(p.stop)}  ·  $channel"
            else -> historyNext[p.title.lowercase()]?.let { (t, ch) -> "Ended  ·  next ${whenText(t)}  ·  ${shortChannel(ch)}" } ?: "Ended  ·  $channel"
        }
        return panelRow(T.hm(p.seenAt), false, p.title, status, if (p.onNow) look.accentText else look.muted, i == listSel)
    }

    /**
     * Fills the panel with as many rows as fit below its heading, measured (so it's right in every look, whatever its
     * fonts), and scrolls with the choice when there are more; a last line says how many more are above / below. When
     * it scrolls, the space left over is shared out between the rows, so the list fills the panel to the bottom.
     */
    private fun fillRows(count: Int, row: (Int) -> View) {
        listRows.removeAllViews()
        if (count == 0) return
        val inner = dpi(PANEL_W) - listPanel.paddingLeft - listPanel.paddingRight
        fun height(v: View): Int {
            v.measure(View.MeasureSpec.makeMeasureSpec(inner, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return v.measuredHeight
        }
        val screen = overlay.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val space = screen - dpi(EDGE) * 2 - listPanel.paddingTop - listPanel.paddingBottom - height(listHead) - height(listHint)
        val rowH = maxOf(1, height(row(listSel)))
        val moreH = height(moreLine("▼ 9 more"))
        var fits = (space / rowH).coerceAtLeast(1)
        if (fits < count) fits = ((space - moreH) / rowH).coerceAtLeast(1)     // room for the "more" line too
        fits = fits.coerceAtMost(count)
        val spare = if (fits < count) ((space - moreH - fits * rowH) / fits / 2).coerceAtLeast(0) else 0
        val first = (listSel - fits + 1).coerceIn(0, count - fits)
        for (i in first until first + fits) listRows.addView(row(i).apply {
            if (spare > 0) setPadding(paddingLeft, paddingTop + spare, paddingRight, paddingBottom + spare) })
        val later = count - (first + fits)
        if (first > 0 || later > 0) listRows.addView(moreLine(
            listOfNotNull(if (first > 0) "▲ $first above" else null, if (later > 0) "▼ $later more" else null).joinToString("   ·   ")))
    }

    private fun moreLine(s: String) = TextView(this).apply { text = s; textSize = 12f; setTextColor(look.muted); setPadding(dpi(12f), dpi(4f), dpi(12f), 0) }

    /**
     * One row of the side panel: a short label on the left (a number, or when it was on), the title, and a detail line
     * under it. Each stays on one line: it shrinks a little to fit, and only then ends in "…".
     */
    private fun panelRow(left: String, big: Boolean, title: String, detail: String, detailColor: Int, selected: Boolean): LinearLayout {
        val onPink = look.candy && selected
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(12f), dpi(8f), dpi(12f), dpi(8f)); background = rowBackground(selected)
        }
        val label = when {
            look.candy -> CandyText(this).apply { text = left; textSize = if (big) 22f else 15f; minWidth = dpi(if (big) 38f else 64f) }
            look.retro -> ChromeText(this).apply { text = left; typeface = DISPLAY; textSize = if (big) 26f else 17f; minWidth = dpi(if (big) 40f else 66f) }
            else -> TextView(this).apply { text = left; typeface = MEDIUM; textSize = if (big) 20f else 15f; setTextColor(look.accentText); minWidth = dpi(if (big) 34f else 60f) }
        }
        row.addView(label)
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val textW = dpi(PANEL_W) - listPanel.paddingLeft - listPanel.paddingRight - dpi(12f) * 2 - label.measuredWidth - dpi(10f)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(10f), 0, 0, 0) }
        col.addView(oneLine(title, if (look.retro) Typeface.DEFAULT_BOLD else if (look.candy) BUBBLE else MEDIUM, 18f, 14f, textW).apply {
            setTextColor(if (onPink) Color.WHITE else look.text); if (onPink) setShadowLayer(4f, 0f, 1f, CANDY_RASPBERRY) })
        col.addView(oneLine(detail, Typeface.DEFAULT, 13f, 11f, textW).apply {
            setTextColor(if (onPink) Color.argb(235, 255, 255, 255) else detailColor) })
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        return row
    }

    /** A line of text sized to fit [width] px: as big as [maxSp], down to [minSp] if it must, and then cut short with "…". */
    private fun oneLine(s: String, face: Typeface, maxSp: Float, minSp: Float, width: Int) = TextView(this).apply {
        typeface = face; text = s; isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        val p = Paint(paint).apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, maxSp, resources.displayMetrics) }
        val full = p.measureText(s)
        textSize = if (full <= width || full <= 0f) maxSp else (maxSp * width / full).coerceAtLeast(minSp)
    }

    // ---------- layout ----------

    private val clockTick = object : Runnable {
        override fun run() { val t = clockText(); clock.text = t; listClock.text = t; infoClock.text = t; main.postDelayed(this, 10_000) }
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
        legendScale = 1f
        legendRow = buildLegend()
        textCol.addView(legendRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dpi(8f) })
        overlay.addView(banner, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            if (!retro) { leftMargin = gap; rightMargin = gap; bottomMargin = dpi(EDGE) } })

        // the expanded view (OK on the banner): a full-height card with on now above up next, then the buttons and key hints
        infoClock = TextView(this).apply {
            if (retro) { typeface = Typeface.MONOSPACE; textSize = 20f; setTextColor(CYAN); setShadowLayer(14f, 0f, 0f, CYAN) }
            else if (candy) candyPill(this)
            else { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textSize = 20f; setTextColor(look.muted) }
            text = clockText() }
        nowCard = ShowCard(true); nextCard = ShowCard(false)
        infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; alpha = 0f
            setPadding(dpi(14f), dpi(if (candy) 30f else 14f), dpi(14f), dpi(14f))
            background = if (candy) pearl(26f)
                else if (retro) GradientDrawable().apply { setColor(look.panel); cornerRadius = dp(20f); setStroke(dpi(1.5f), look.panelStroke) }
                else GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(look.panel,
                    Color.argb(Color.alpha(look.panel) * 3 / 4, Color.red(look.panel), Color.green(look.panel), Color.blue(look.panel)))).apply {
                    cornerRadius = dp(18f); setStroke(dpi(1f), look.panelStroke) }
            if (!retro && !candy) elevation = dp(6f)
        }
        infoCard.addView(nowCard.root, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        infoCard.addView(nextCard.root, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpi(8f) })
        infoCard.addView(View(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, _) in actions) actionRow.addView(TextView(this).apply { text = label; textSize = 14f; typeface = if (candy) BUBBLE else MEDIUM
            setPadding(dpi(14f), dpi(7f), dpi(14f), dpi(7f)) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dpi(10f) })
        infoCard.addView(actionRow, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dpi(44f); topMargin = dpi(10f) })
        infoHint = TextView(this).apply { textSize = 12.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (retro) Color.rgb(225, 215, 245) else look.muted) }
        infoCard.addView(infoHint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { marginStart = dpi(44f); topMargin = dpi(10f) })
        overlay.addView(infoCard, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            leftMargin = gap; rightMargin = gap; topMargin = dpi(EDGE); bottomMargin = dpi(EDGE) })
        expanded = false; actionSel = -1; renderActions()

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
        listHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        listTitle = (if (candy) CandyText(this) else TextView(this)).apply {
            if (candy) textSize = 20f
            else if (retro) { textSize = 13f; letterSpacing = 0.2f; setTextColor(CYAN); typeface = Typeface.DEFAULT_BOLD; setShadowLayer(10f, 0f, 0f, CYAN) }
            else { textSize = 19f; setTextColor(look.text); typeface = MEDIUM } }
        listHead.addView(listTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        listClock = TextView(this).apply {
            if (retro) { typeface = Typeface.MONOSPACE; textSize = 18f; setTextColor(CYAN); setShadowLayer(12f, 0f, 0f, CYAN) }
            else if (candy) candyPill(this)
            else { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textSize = 20f; setTextColor(look.muted) }
            text = clockText() }
        listHead.addView(listClock)
        listPanel.addView(listHead)
        listHint = TextView(this).apply { textSize = 12f; setTextColor(look.muted); setPadding(0, dpi(4f), 0, dpi(10f)) }
        listPanel.addView(listHint)
        setListHeading()
        listRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listPanel.addView(listRows)
        overlay.addView(listPanel, FrameLayout.LayoutParams(dpi(PANEL_W), MATCH_PARENT, Gravity.END).apply {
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
