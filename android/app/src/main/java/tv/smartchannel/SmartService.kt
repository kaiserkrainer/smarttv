package tv.smartchannel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs in the background on the box: the tablet app's web server, guide refreshes and moving on when a show ends. */
class SmartService : Service() {
    private val pool = Executors.newFixedThreadPool(4)
    private val timers = Executors.newScheduledThreadPool(2)
    private var server: ServerSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Engine.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("smart", "Smart Channel", NotificationManager.IMPORTANCE_MIN))
        startForeground(1, Notification.Builder(this, "smart").setContentTitle("Smart Channel")
            .setContentText("Ready").setSmallIcon(android.R.drawable.ic_media_play).build())
        thread(name = "web") { serve() }
        thread(name = "tvmaze", isDaemon = true) { ShowInfo.worker() }
        thread(name = "ranker", isDaemon = true) { Engine.ranker() }
        timers.scheduleWithFixedDelay({ runCatching { ShowInfo.queueUpcoming() } }, 90, 30 * 60, TimeUnit.SECONDS)
        timers.scheduleWithFixedDelay({ runCatching { Engine.advanceIfEnded() } }, 30, 30, TimeUnit.SECONDS)
        timers.scheduleWithFixedDelay({ refreshIfDue() }, 5, 30 * 60, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() { server?.close(); pool.shutdownNow(); timers.shutdownNow(); super.onDestroy() }

    private fun refreshIfDue(force: Boolean = false) {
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
            android.util.Log.e("SmartChannel", "guide refresh failed", e)
            Engine.note("guide refresh failed: ${e.javaClass.simpleName} ${e.message} / ${e.cause}")
        }
        finally { refreshing = false }
    }

    // ---------- a tiny web server for the tablet app ----------

    private fun serve() {
        try {
            // 8765 normally; the next free one if another app already has it
            val s = (PORT..PORT + 5).firstNotNullOfOrNull { p -> runCatching { ServerSocket(p) }.getOrNull()?.also { port = p } }
                ?: throw java.io.IOException("ports $PORT-${PORT + 5} are all in use")
            server = s
            Engine.note("tablet app at http://<box>:$port/")
            while (!s.isClosed) { val c = s.accept(); pool.execute { handle(c) } }
        } catch (e: Exception) { Engine.note("web server stopped: ${e.message}") }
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
        val method = parts[0]; val path = parts[1].substringBefore('?')
        val headers = mutableMapOf<String, String>()
        while (true) { val h = readLine(inp) ?: break; if (h.isEmpty()) break
            val i = h.indexOf(':'); if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim() }
        val n = headers["content-length"]?.toIntOrNull() ?: 0
        val bytes = ByteArray(n); var got = 0
        while (got < n) { val k = inp.read(bytes, got, n - got); if (k < 0) break; got += k }
        val body = String(bytes, 0, got, Charsets.UTF_8)
        val out = s.getOutputStream()
        try {
            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    // an updated page pushed to the app's files folder wins over the one built into the app
                    val local = java.io.File(filesDir, "index.html")
                    send(out, 200, "text/html; charset=utf-8", if (local.exists()) local.readBytes() else assets.open("index.html").use { it.readBytes() })
                }
                method == "GET" && path == "/remote.apk" -> {
                    val apk = java.io.File(filesDir, "remote.apk")
                    if (apk.exists()) send(out, 200, "application/vnd.android.package-archive", apk.readBytes())
                    else send(out, 404, "text/plain", "The phone app hasn't been put on the box yet.".toByteArray())
                }
                method == "GET" && path == "/api/state" -> json(out, Engine.state())
                method == "GET" && path == "/api/settings" -> json(out, Settings.status())
                method == "GET" && path == "/api/profile" -> json(out, Prefs.view())
                method == "GET" && path == "/api/learned" -> json(out, Learner.summary(Engine.db))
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
        } catch (e: Exception) {
            json(out, JSONObject().put("ok", false).put("message", "Error: ${e.message}"), 500)
        }
    } }

    private fun action(name: String, p: JSONObject): JSONObject {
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
            "prefs" -> Prefs.change(p)
            // setup (the product edition): try the TV service, then save it and load the channels
            "setup_check" -> Setup.check(p)
            "setup" -> Setup.apply(p).also { r -> if (r.optBoolean("ok")) thread(name = "setup") { refreshIfDue(force = true); Engine.requestRank() } }
            "subtitles" -> {
                val u = Engine.ui ?: return JSONObject().put("ok", false).put("message", "Nothing is playing.")
                val on = u.toggleSubtitles()
                val avail = u.subtitles().optBoolean("available")
                JSONObject().put("ok", true).put("subtitles", u.subtitles()).put("message",
                    if (!on) "Subtitles off." else if (avail) "Subtitles on." else "Subtitles on. This channel isn't sending any right now; they'll show on channels that do.")
            }
            "volume" -> { if (p.optBoolean("mute")) Volume.toggleMute() else Volume.set(p.optInt("level"))
                          JSONObject().put("ok", true).put("message", "").put("volume", Volume.json()) }
            "stop" -> Engine.stop(openMyTvOnline = p.optBoolean("mytvonline"))
            "key" -> { (Engine.ui as? PlayerActivity)?.key(p.optString("key")); JSONObject().put("ok", true).put("message", "") }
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
        r.optString("message").takeIf { it.isNotEmpty() && name !in setOf("key", "volume", "setup_check") }?.let { Engine.say(it) }
        return r
    }

    private fun json(out: OutputStream, o: JSONObject, code: Int = 200) = send(out, code, "application/json; charset=utf-8", o.toString().toByteArray())

    private fun send(out: OutputStream, code: Int, type: String, bytes: ByteArray) {
        val status = mapOf(200 to "OK", 403 to "Forbidden", 404 to "Not Found", 500 to "Server Error")[code] ?: "OK"
        out.write(("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n").toByteArray())
        out.write(bytes); out.flush()
    }

    companion object {
        const val PORT = 8765
        @Volatile var port = PORT                 // the one actually in use
        @Volatile var refreshing = false
        fun ensure(ctx: Context) { ctx.startForegroundService(Intent(ctx, SmartService::class.java)) }
    }
}

/** Starts the background service when the box boots, so the tablet app works straight away. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "tv.smartchannel.START") SmartService.ensure(ctx)
    }
}
