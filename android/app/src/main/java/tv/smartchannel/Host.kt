package tv.smartchannel

import android.util.Log
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject

/** What the engine needs from the device it runs on: the TV box (Android) or a computer (the desktop app). */
interface Platform {
    /** Bring up the player screen; once open it plays Engine.takePending(). */
    fun openPlayer()
    /** After Stop from the tablet/phone (the box can hand over to its own IPTV app). */
    fun afterStop(openMyTvOnline: Boolean) {}
    /** This device's address on the home network, for the setup screen. */
    fun lanIp(): String? = Host.guessLanIp()
    /** {level, max, muted} for the tablet/phone volume slider, or null when there's no volume to control. */
    fun volume(): JSONObject?
    fun setVolume(level: Int)
    fun toggleMute()
    /** A remote-control button pressed in the tablet/phone app. */
    fun key(name: String) {}
    /** What to call this device on the setup page ("What you enter stays on your …"). */
    val device: String get() = "TV box"
    /** When the app itself was last installed or updated (ms): a page left in its files folder from before is out of date. */
    val installedAt: Long get() = 0L
}

/** One HTTP request to the built-in web server. */
class Request(val method: String, val path: String, val query: String, val headers: Map<String, String>, val body: String, val sock: Socket) {
    fun param(name: String): String? = query.split('&').firstNotNullOfOrNull { kv ->
        val i = kv.indexOf('=')
        if (i > 0 && kv.substring(0, i) == name) java.net.URLDecoder.decode(kv.substring(i + 1), "UTF-8") else null
    }
    /** Asked from this same machine (the desktop player), not from another device on the network. */
    val local: Boolean get() = sock.inetAddress.isLoopbackAddress
}

/** Extra pages a platform adds to the web server; returns false to leave the request to the shared ones. */
fun interface Route { fun handle(r: Request, out: OutputStream): Boolean }

/**
 * The background half shared by the box and the desktop app: the tablet/phone web server, guide refreshes,
 * the ranker and moving on when a show ends.
 */
object Host {
    const val PORT = 8765
    @Volatile var port = PORT                 // the one actually in use
    @Volatile var refreshing = false
    private var pool: ExecutorService? = null
    private var timers: ScheduledExecutorService? = null
    private var server: ServerSocket? = null
    private var workers = false
    private val routes = mutableListOf<Route>()
    @Volatile private var staleNoted = false

    @Synchronized fun start(vararg extra: Route) {
        if (server != null) return
        routes.clear(); routes += extra
        pool = Executors.newCachedThreadPool { r -> Thread(r, "web-req").apply { isDaemon = true } }
        val s = (PORT..PORT + 5).firstNotNullOfOrNull { p -> runCatching { ServerSocket(p) }.getOrNull()?.also { port = p } }
        if (s == null) Engine.note("web server: ports $PORT-${PORT + 5} are all in use")
        else { server = s; thread(name = "web", isDaemon = true) { serve(s) } }
        if (!workers) {
            workers = true
            thread(name = "tvmaze", isDaemon = true) { ShowInfo.worker() }
            thread(name = "ranker", isDaemon = true) { Engine.ranker() }
        }
        timers = Executors.newScheduledThreadPool(2) { r -> Thread(r, "timer").apply { isDaemon = true } }.apply {
            scheduleWithFixedDelay({ runCatching { ShowInfo.queueUpcoming() } }, 90, 30 * 60, TimeUnit.SECONDS)
            scheduleWithFixedDelay({ runCatching { Engine.advanceIfEnded() } }, 30, 5, TimeUnit.SECONDS)
            scheduleWithFixedDelay({ refreshIfDue() }, 5, 30 * 60, TimeUnit.SECONDS)
        }
    }

    @Synchronized fun stop() {
        runCatching { server?.close() }; server = null
        pool?.shutdownNow(); pool = null
        timers?.shutdownNow(); timers = null
    }

    fun refreshIfDue(force: Boolean = false) {
        if (refreshing || !Files.configured()) return            // the product edition waits for setup
        val last = Engine.db.meta("refreshed")?.toLongOrNull() ?: 0
        if (!force && T.now() - last < 6 * 3600) return
        refreshing = true
        try {
            Guide(Engine.db) { Engine.note(it) }.refresh(force); Engine.say("Guide refreshed."); Engine.requestRank()
            ShowInfo.queueUpcoming()
            thread(name = "ai") { AiJobs.runDue() }
        }
        catch (e: Throwable) {
            Log.e("SmartChannel", "guide refresh failed", e)
            Engine.note("guide refresh failed: ${e.javaClass.simpleName} ${e.message} / ${e.cause}")
        }
        finally { refreshing = false }
    }

    /** The first IPv4 address on the home network (192.168.x.x and the like). */
    fun guessLanIp(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .sortedByDescending { it.isSiteLocalAddress }
            .firstOrNull()?.hostAddress
    }.getOrNull()

    // ---------- a tiny web server for the tablet and phone apps ----------

    private fun serve(s: ServerSocket) {
        Engine.note("tablet app at http://<this device>:$port/")
        try { while (!s.isClosed) { val c = s.accept(); pool?.execute { handle(c) } ?: c.close() } }
        catch (e: Exception) { if (!s.isClosed) Engine.note("web server stopped: ${e.message}") }
    }

    /** Reads one header line as raw bytes (so the body that follows can be read byte-exact). */
    private fun readLine(inp: java.io.InputStream): String? {
        val buf = java.io.ByteArrayOutputStream()
        while (true) {
            val b = inp.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) return buf.toString("UTF-8").trimEnd('\r')
            buf.write(b)
        }
    }

    private fun handle(sock: Socket) { sock.use { s ->
        s.soTimeout = 15_000
        val inp = java.io.BufferedInputStream(s.getInputStream())
        val line = readLine(inp) ?: return
        val parts = line.split(" ")
        if (parts.size < 2) return
        val method = parts[0]; val path = parts[1].substringBefore('?'); val query = parts[1].substringAfter('?', "")
        val headers = mutableMapOf<String, String>()
        while (true) { val h = readLine(inp) ?: break; if (h.isEmpty()) break
            val i = h.indexOf(':'); if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim() }
        val n = headers["content-length"]?.toIntOrNull()?.coerceAtMost(4 shl 20) ?: 0
        val bytes = ByteArray(n); var got = 0
        while (got < n) { val k = inp.read(bytes, got, n - got); if (k < 0) break; got += k }
        val body = String(bytes, 0, got, Charsets.UTF_8)
        val out = s.getOutputStream()
        try {
            val req = Request(method, path, query, headers, body, s)
            if (routes.any { it.handle(req, out) }) return
            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    // an updated page put in the app's files folder wins over the one built into the app, but only if
                    // it's newer than the app: one left there from before an update would hide the update's changes
                    val local = java.io.File(Files.dir, "index.html")
                    val fresh = local.exists() && local.lastModified() > runCatching { Engine.platform.installedAt }.getOrDefault(0L)
                    if (local.exists() && !fresh && !staleNoted) { staleNoted = true; Engine.note("ignoring an index.html in the files folder older than the app") }
                    send(out, 200, "text/html; charset=utf-8", if (fresh) local.readBytes() else Engine.app.assets.open("index.html").use { it.readBytes() })
                }
                method == "GET" && path == "/remote.apk" -> {
                    val apk = java.io.File(Files.dir, "remote.apk")
                    if (apk.exists()) send(out, 200, "application/vnd.android.package-archive", apk.readBytes())
                    else send(out, 404, "text/plain", "The phone app hasn't been put here yet.".toByteArray())
                }
                method == "GET" && path == "/api/state" -> json(out, Engine.state())
                method == "GET" && path == "/api/settings" -> json(out, Settings.status())
                method == "GET" && path == "/api/profile" -> json(out, Prefs.view())
                method == "GET" && path == "/api/profiles" -> json(out, Profiles.view())
                method == "GET" && path == "/api/learned" -> json(out, Learner.summary(Engine.db))
                method == "GET" && path == "/api/wrong" -> json(out, WrongShows.log(Engine.db))
                method == "GET" && path == "/api/setup" -> json(out, Setup.status())
                method == "GET" && path == "/api/log" -> send(out, 200, "text/plain; charset=utf-8",
                    synchronized(Engine.log) { Engine.log.joinToString("\n") }.toByteArray())
                method == "POST" && path.startsWith("/api/") -> {
                    if (headers["x-smart-channel"] != "1") return send(out, 403, "text/plain", "forbidden".toByteArray())
                    val p = if (body.isBlank()) JSONObject() else JSONObject(body)
                    json(out, action(path.removePrefix("/api/"), p))
                }
                else -> send(out, 404, "text/plain", "not found".toByteArray())
            }
        } catch (e: java.net.SocketException) {
            // the other end went away (a closed tab, a switched channel): nothing to answer
        } catch (e: Exception) {
            runCatching { json(out, JSONObject().put("ok", false).put("message", "Error: ${e.message}"), 500) }
        }
    } }

    fun action(name: String, p: JSONObject): JSONObject {
        val r = when (name) {
            "play" -> {
                val key = p.optString("key")
                if (key.isNotEmpty()) Engine.watch(key)
                else { Engine.close("stopped"); Engine.start() }
            }
            "next" -> Engine.skip()
            "back" -> Engine.back()
            "never" -> Engine.never()
            "like" -> Engine.like()
            "wrong" -> Engine.wrongGuide()
            // the wrong-show log: mark a report fixed or dismissed; point a channel at another guide
            "wrong_status" -> WrongShows.setStatus(Engine.db, p)
            "guide_fix" -> WrongShows.fix(Engine.db, p).also { r -> if (r.optBoolean("reload")) thread(name = "guide") { refreshIfDue(force = true) } }
            "prefs" -> Prefs.change(p)
            // profiles: switch who's watching; add, rename, kids on/off, remove
            "profile_switch" -> Engine.switchProfile(p.optString("id"))
            "profiles" -> Profiles.change(p)
            // setup (the product edition): try the TV service, then save it and load the channels
            "setup_check" -> Setup.check(p)
            "setup" -> Setup.apply(p).also { r -> if (r.optBoolean("ok")) thread(name = "setup") { refreshIfDue(force = true); Engine.requestRank() } }
            "subtitles" -> {
                val u = Engine.ui ?: return JSONObject().put("ok", false).put("message", "Nothing is playing.")
                val on = u.toggleSubtitles()
                val avail = u.subtitles().optBoolean("available")
                JSONObject().put("ok", true).put("subtitles", u.subtitles()).put("message",
                    if (!on) "Subtitles off." else if (avail) "Subtitles on." else "Subtitles on. None have come through on this channel yet; they'll show as soon as they do.")
            }
            "volume" -> { if (p.optBoolean("mute")) Engine.platform.toggleMute() else Engine.platform.setVolume(p.optInt("level"))
                          JSONObject().put("ok", true).put("message", "").put("volume", Engine.platform.volume() ?: JSONObject.NULL) }
            "stop" -> Engine.stop(openMyTvOnline = p.optBoolean("mytvonline"))
            "key" -> { Engine.platform.key(p.optString("key")); JSONObject().put("ok", true).put("message", "") }
            "refresh" -> { thread { refreshIfDue(force = true) }; JSONObject().put("ok", true).put("message", "Refreshing the guide in the background...") }
            "import" -> Engine.import(p)
            "settings" -> {
                val changed = Settings.save(p)
                if ("theme" in changed) Engine.ui?.themeChanged()
                if ("tmdb" in changed && Tmdb.configured()) {
                    val err = Tmdb.test(); Settings.setCheck("tmdb", err ?: "ok")
                    if (err == null) thread { ShowInfo.retryUnknown() }
                }
                if (("anthropic" in changed || "model" in changed) && Ai.configured()) {
                    val err = Ai.test(); Settings.setCheck("anthropic", err ?: "ok")
                    if (err == null) thread(name = "ai") { AiJobs.runDue() }
                }
                Settings.status().put("ok", true).put("message", when {
                    changed.isEmpty() -> "Nothing changed."
                    changed == setOf("theme") -> "Look changed."
                    else -> "Settings saved." })
            }
            "ai" -> {
                if (!Ai.configured()) JSONObject().put("ok", false).put("message", "Add an Anthropic API key in Settings first.")
                else { thread(name = "ai") { AiJobs.runDue(forceWeekly = p.optString("job") == "weekly") }
                       JSONObject().put("ok", true).put("message", "Reading this week's TV magazines… this takes a few minutes.") }
            }
            else -> JSONObject().put("ok", false).put("message", "Unknown action $name")
        }
        r.optString("message").takeIf { it.isNotEmpty() && name !in setOf("key", "volume", "setup_check", "wrong_status") }?.let { Engine.say(it) }
        return r
    }

    fun json(out: OutputStream, o: JSONObject, code: Int = 200) = send(out, code, "application/json; charset=utf-8", o.toString().toByteArray())

    private val STATUS = mapOf(200 to "OK", 204 to "No Content", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found",
        409 to "Conflict", 410 to "Gone", 500 to "Server Error", 502 to "Bad Gateway")

    /** Just the status line and headers, for answers that stream their body afterwards. */
    fun head(out: OutputStream, code: Int, type: String, length: Long = -1, extra: String = "") {
        out.write(("HTTP/1.1 $code ${STATUS[code] ?: "OK"}\r\nContent-Type: $type\r\n" +
            (if (length >= 0) "Content-Length: $length\r\n" else "") +
            "Cache-Control: no-store\r\n$extra" + "Connection: close\r\n\r\n").toByteArray())
    }

    fun send(out: OutputStream, code: Int, type: String, bytes: ByteArray) {
        head(out, code, type, bytes.size.toLong()); out.write(bytes); out.flush()
    }
}
