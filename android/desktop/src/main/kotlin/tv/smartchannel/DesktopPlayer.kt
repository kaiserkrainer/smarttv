package tv.smartchannel

import android.os.SystemClock
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * The player screen on a computer. The video and the banner are a web page (assets/player.html) in a browser
 * window; this keeps what it should be showing, and the page asks for it (a long poll on /api/player) and reports back.
 */
object DesktopPlayer : PlayerUi {
    private val lock = Object()
    private var version = 0L                  // goes up with every change the page should see
    @Volatile var seq = 0; private set          // goes up with every new stream
    private var kind = "ts"                     // "ts" (a plain stream, through the relay) or "hls" (a playlist, through the proxy)
    private var playing: Candidate? = null
    private var ready = false
    private var stopped = true
    private var toastId = 0; private var toastText = ""
    private var infoId = 0
    private var idle = ""                       // why nothing is on, when the smart channel couldn't find anything
    private val keys = ArrayDeque<Pair<Int, String>>(); private var keyId = 0
    @Volatile private var level = 20; @Volatile private var muted = false
    @Volatile private var subsOn = false; @Volatile private var subsAvailable = false
    private const val STEPS = 20
    private val timers = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "player").apply { isDaemon = true } }

    private fun bump() { synchronized(lock) { version++; lock.notifyAll() } }

    // ---------- PlayerUi (what the engine asks of the screen) ----------

    override fun play(url: String, c: Candidate) {
        val s: Int
        synchronized(lock) {
            seq++; s = seq
            playing = c; ready = false; stopped = false; subsAvailable = false; idle = ""
            kind = if (url.substringBefore('?').lowercase().endsWith(".m3u8")) "hls" else "ts"
            Relay.reset(s, url)
            version++; lock.notifyAll()
        }
        Relay.closeUpstream()            // the TV service allows one stream at a time: let go of the last one now
        if (!pageAlive()) DesktopPlatform.openPlayer()
        checkStarted(s, 0)
    }

    /** The same rule as the box: a stream that hasn't started within 15 s (once the window is open) counts as failed. */
    private fun checkStarted(s: Int, waited: Int) {
        timers.schedule({
            val stuck = synchronized(lock) { s == seq && !ready && !stopped }
            when {
                !stuck -> {}
                !pageAlive() && waited < 120 -> checkStarted(s, waited + 15)       // the window is still opening
                pageAlive() -> { Engine.note("stream didn't start within 15 s"); thread { if (seq == s) Engine.onPlaybackFailed() } }
            }
        }, 15, TimeUnit.SECONDS)
    }

    override fun stopPlayback() {
        synchronized(lock) { seq++; playing = null; stopped = true; ready = false; Relay.reset(seq, null); version++; lock.notifyAll() }
        Relay.closeUpstream()
    }

    override fun isPlaying(): Boolean = synchronized(lock) { !stopped && playing != null } && pageAlive()

    override fun notify(msg: String) { synchronized(lock) { toastId++; toastText = msg; version++; lock.notifyAll() } }
    override fun refreshInfo() { synchronized(lock) { infoId++; version++; lock.notifyAll() } }
    override fun themeChanged() = bump()

    override fun toggleSubtitles(): Boolean { subsOn = !subsOn; savePrefs(); bump(); return subsOn }
    override fun subtitles(): JSONObject = JSONObject().put("on", subsOn).put("available", subsAvailable)

    // ---------- volume (the player's own; the phone/tablet slider moves it) ----------

    fun volumeJson(): JSONObject = JSONObject().put("level", if (muted) 0 else level).put("max", STEPS).put("muted", muted)
    fun setVolume(l: Int) { level = l.coerceIn(0, STEPS); muted = false; savePrefs(); bump() }
    fun toggleMute() { muted = !muted; savePrefs(); bump() }

    /** A remote button pressed in the phone/tablet app: the page acts on it as if pressed on the keyboard. */
    fun key(name: String) {
        when (name) {
            "vol_up" -> setVolume(level + 1)
            "vol_down" -> setVolume(level - 1)
            "mute" -> toggleMute()
            else -> synchronized(lock) {
                keys.addLast(++keyId to name); while (keys.size > 20) keys.removeFirst()
                version++; lock.notifyAll()
            }
        }
    }

    private val prefsFile get() = File(Files.dir, "player.json")
    fun loadPrefs() = runCatching {
        val p = JSONObject(prefsFile.readText())
        level = p.optInt("volume", STEPS).coerceIn(0, STEPS); muted = p.optBoolean("muted"); subsOn = p.optBoolean("subtitles")
    }
    private fun savePrefs() = runCatching {
        prefsFile.writeText(JSONObject().put("volume", level).put("muted", muted).put("subtitles", subsOn).toString())
    }

    // ---------- the page ----------

    /** Each open player page (a reload makes a new one): how many requests it has waiting, and when it last asked. */
    private class Page { val pollers = AtomicInteger(); @Volatile var lastSeen = System.currentTimeMillis() }
    private val pages = java.util.concurrent.ConcurrentHashMap<String, Page>()
    @Volatile private var seenOnce = false

    /** Whether the player window is open (it always has a request waiting, or has just had one answered). */
    fun pageAlive(): Boolean { val now = System.currentTimeMillis(); return pages.values.any { it.pollers.get() > 0 || now - it.lastSeen < 8000 } }

    private fun cand(c: Candidate) = JSONObject().put("title", c.title).put("channel", c.channel).put("key", c.guideKey)
        .put("start", c.start).put("stop", c.stop).put("range", "${T.hm(c.start)}–${T.hm(c.stop)}")
        .put("why", JSONArray(c.why)).put("descr", c.descr).put("title_key", c.titleKey)

    /** Changes every time the app starts, so a page left open from before reloads rather than waiting on old news. */
    private val boot = java.util.UUID.randomUUID().toString().take(8)

    private fun snapshot(): JSONObject {
        val o = synchronized(lock) {
            JSONObject().put("boot", boot).put("v", version).put("seq", seq).put("kind", kind).put("stopped", stopped).put("ready", ready)
                .put("src", if (stopped) "" else if (kind == "hls") "/hls/$seq/0" else "/stream/$seq")
                .put("playing", playing?.let { cand(it) } ?: JSONObject.NULL)
                .put("toast", JSONObject().put("id", toastId).put("text", toastText)).put("info", infoId).put("idle", idle)
                .put("keys", JSONArray(keys.map { JSONObject().put("id", it.first).put("key", it.second) }))
        }
        return o.put("volume", level).put("muted", muted).put("max", STEPS).put("subtitles", subsOn).put("theme", Settings.theme())
            .put("back", Engine.backPreview()?.let { JSONObject().put("title", it.first).put("channel", it.second) } ?: JSONObject.NULL)
    }

    /** Answers as soon as something changes after version [since], or after [ms] anyway. */
    private fun waitFor(since0: Long, ms: Long, pageId: String, pageBoot: String?): JSONObject {
        val since = if (pageBoot != null && pageBoot != boot) -1 else since0      // from before a restart: answer at once
        val page = pages.computeIfAbsent(pageId) { Page() }
        page.pollers.incrementAndGet(); seenOnce = true
        try {
            synchronized(lock) {
                val end = System.currentTimeMillis() + ms
                while (version <= since) { val left = end - System.currentTimeMillis(); if (left <= 0) break; lock.wait(left) }
            }
            return snapshot()
        } finally { page.pollers.decrementAndGet(); page.lastSeen = System.currentTimeMillis() }
    }

    private fun event(e: JSONObject) {
        val s = e.optInt("seq", -1)
        when (e.optString("event")) {
            "hello" -> {
                pages.computeIfAbsent(e.optString("page", "?")) { Page() }.lastSeen = System.currentTimeMillis(); seenOnce = true
                // the window just opened: start the smart channel if nothing is on (once it's set up)
                thread {
                    if (Setup.status().optBoolean("ready") && synchronized(lock) { stopped } && Engine.current() == null) {
                        val r = Engine.start()
                        if (!r.optBoolean("ok")) synchronized(lock) { idle = r.optString("message"); version++; lock.notifyAll() }
                    }
                }
            }
            "ready" -> synchronized(lock) {
                if (s == seq && !ready) {
                    ready = true
                    if (Engine.switchAskedAt > 0) {
                        Engine.note("on screen ${SystemClock.elapsedRealtime() - Engine.switchAskedAt} ms after the switch was asked for")
                        Engine.switchAskedAt = 0
                    }
                }
            }
            "error" -> if (s == seq && !synchronized(lock) { stopped }) {
                Engine.note("player: ${e.optString("detail").take(200)}")
                thread { if (seq == s) Engine.onPlaybackFailed() }
            }
            "tracks" -> if (s == seq) {
                subsAvailable = e.optBoolean("subtitles")
                val langs = e.optJSONArray("audio")?.strings() ?: emptyList()
                val c = synchronized(lock) { playing }
                if (c != null && langs.isNotEmpty()) thread { Engine.rememberAudio(c.streamId, c.channel, langs, e.optString("chosen").ifEmpty { null }) }
            }
            "show" -> if (!pageAlive()) Window.open() else key("focus")
            "jslog" -> Engine.note("player page: ${e.optString("detail").take(300)}")
            "closed" -> { pages.remove(e.optString("page", "?"))
                          timers.schedule({ if (!pageAlive()) windowClosed() }, 4, TimeUnit.SECONDS) }   // unless it was just a reload
            "quit" -> timers.schedule({ quit() }, 300, TimeUnit.MILLISECONDS)
        }
    }

    /** A playlist turned up where a plain stream was expected: the page plays it through the HLS proxy instead. */
    fun switchToHls(s: Int) { synchronized(lock) { if (s == seq && kind != "hls") { kind = "hls"; version++; lock.notifyAll() } } }

    // ---------- closing ----------

    @Volatile private var quitWhenClosed = false

    /** Quits once the window has gone (checked every few seconds, minding that the computer may have been asleep). */
    fun watch(quitWhenClosed: Boolean) {
        this.quitWhenClosed = quitWhenClosed
        var lastTick = System.currentTimeMillis()
        timers.scheduleWithFixedDelay({
            val now = System.currentTimeMillis()
            val slept = now - lastTick > 20_000; lastTick = now
            if (slept) pages.values.forEach { it.lastSeen = now }          // give the page a moment to come back after sleep
            else if (seenOnce && pages.values.none { it.pollers.get() > 0 || now - it.lastSeen < 45_000 }) windowClosed()
        }, 5, 5, TimeUnit.SECONDS)
    }

    fun windowClosed() {
        if (pageAlive()) return
        Engine.note("player window closed")
        thread { runCatching { if (Engine.current() != null) Engine.close("stopped") } }
        stopPlayback()
        if (quitWhenClosed) quit()
    }

    fun quit() {
        runCatching { if (Engine.current() != null) Engine.close("stopped") }
        Relay.closeUpstream()
        Window.close()
        Host.stop()
        Runtime.getRuntime().halt(0)
    }

    // ---------- the pages and streams this computer's window asks for ----------

    private fun asset(name: String): ByteArray? = runCatching { Engine.app.assets.open(name).use { it.readBytes() } }.getOrNull()

    val route = Route { r, out ->
        val p = r.path
        if (p != "/player" && p != "/player.html" && !p.startsWith("/lib/") && !p.startsWith("/stream/") && !p.startsWith("/hls/") &&
            p != "/api/player" && p != "/api/player_event") return@Route false
        // the player is for this computer only; phones and tablets get the remote-control page
        if (!r.local) { Host.send(out, 403, "text/plain", "This page is only for the computer Smart Channel runs on.".toByteArray()); return@Route true }
        when {
            p == "/player" || p == "/player.html" -> asset("player.html")?.let { Host.send(out, 200, "text/html; charset=utf-8", it) }
                ?: Host.send(out, 404, "text/plain", "missing".toByteArray())
            p.startsWith("/lib/") -> {
                val name = p.removePrefix("/lib/")
                val bytes = if (Regex("[a-z0-9.\\-]+\\.js").matches(name)) asset("lib/$name") else null
                if (bytes != null) Host.send(out, 200, "text/javascript; charset=utf-8", bytes) else Host.send(out, 404, "text/plain", "not found".toByteArray())
            }
            p == "/api/player" -> Host.json(out, waitFor(r.param("since")?.toLongOrNull() ?: -1, 20_000, r.param("page") ?: "?", r.param("boot")))
            p == "/api/player_event" -> { event(if (r.body.isBlank()) JSONObject() else JSONObject(r.body)); Host.json(out, JSONObject().put("ok", true)) }
            p.startsWith("/stream/") -> Relay.ts(p.removePrefix("/stream/").toIntOrNull() ?: -1, out)
            else -> {     // /hls/<seq>/<id>
                val parts = p.removePrefix("/hls/").split('/')
                Relay.hls(parts.getOrNull(0)?.toIntOrNull() ?: -1, parts.getOrNull(1)?.toIntOrNull() ?: -1, out)
            }
        }
        true
    }
}
