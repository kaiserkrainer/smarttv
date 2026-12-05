package tv.smartchannel

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.PrintStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlin.concurrent.thread

/** The desktop app is always the product edition: nothing personal inside, set up on first start. */
object BuildConfig {
    const val PRODUCT = true
}

/** The computer's side of what the engine needs: the player is a browser window, the volume is the player's own. */
object DesktopPlatform : Platform {
    // with --no-window the phone/tablet only starts the engine: a player page opened by hand plays it
    override fun openPlayer() { if (Window.enabled && !DesktopPlayer.pageAlive()) Window.open() }
    override fun volume(): JSONObject = DesktopPlayer.volumeJson()
    override fun setVolume(level: Int) = DesktopPlayer.setVolume(level)
    override fun toggleMute() = DesktopPlayer.toggleMute()
    override fun key(name: String) = DesktopPlayer.key(name)
    override val device = "computer"
    // the app's own jar: when this copy of the app was installed or updated
    override val installedAt: Long by lazy {
        runCatching { File(DesktopPlatform::class.java.protectionDomain.codeSource.location.toURI()).lastModified() }.getOrDefault(0L)
    }
}

private val OS = System.getProperty("os.name").lowercase()
val isWindows = "win" in OS
val isMac = "mac" in OS

/** Where the guide, history and settings are kept, as each system likes it. */
private fun defaultDataDir(): File {
    val home = System.getProperty("user.home")
    return when {
        isWindows -> File(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "Smart Channel Player")
        isMac -> File(home, "Library/Application Support/Smart Channel Player")
        else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "smart-channel-player")
    }
}

/**
 * Options: --data <folder> (where to keep everything), --fullscreen, --no-window (just the server, for the phone and
 * tablet apps), --stay (keep running after the window is closed).
 */
fun main(args: Array<String>) {
    val opts = args.toList()
    fun value(name: String) = opts.indexOf(name).takeIf { it >= 0 }?.let { opts.getOrNull(it + 1) }
    val dir = File(value("--data") ?: System.getenv("SMART_CHANNEL_DATA") ?: defaultDataDir().path).absoluteFile
    dir.mkdirs()

    // started from a shortcut there's no console: keep a log file instead
    if (System.console() == null) runCatching {
        val log = File(dir, "smart-channel.log")
        if (log.length() > 2_000_000) log.renameTo(File(dir, "smart-channel.old.log"))
        System.setErr(PrintStream(java.io.FileOutputStream(log, true), true, "UTF-8"))
    }

    // one at a time: starting it again just brings up the one already running
    val lock = runCatching {
        FileChannel.open(File(dir, ".lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).tryLock()
    }.getOrNull()
    if (lock == null) {
        val port = runCatching { File(dir, "port").readText().trim().toInt() }.getOrDefault(Host.PORT)
        runCatching {
            (URL("http://127.0.0.1:$port/api/player_event").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; connectTimeout = 3000; readTimeout = 5000
                outputStream.use { it.write("""{"event":"show"}""".toByteArray()) }
                responseCode
            }
        }
        return
    }

    Engine.init(Context(dir), DesktopPlatform)
    Engine.ui = DesktopPlayer
    DesktopPlayer.loadPrefs()
    if (Engine.current() != null) Engine.close("stopped")       // left "playing" when the app was last closed
    Host.start(DesktopPlayer.route)
    File(dir, "port").writeText(Host.port.toString())
    Engine.note("Smart Channel for computers started; data in $dir")

    val window = "--no-window" !in opts
    Window.enabled = window
    if (window) Window.open(fullscreen = "--fullscreen" in opts || Window.steamDeck)
    DesktopPlayer.watch(quitWhenClosed = window && "--stay" !in opts)
    Runtime.getRuntime().addShutdownHook(thread(start = false) { runCatching { Engine.close("stopped") } })
    while (true) Thread.sleep(60_000)
}

/** The player window: a browser in "app" mode (no tabs or address bar), with its own profile so it closes cleanly. */
object Window {
    @Volatile private var process: Process? = null
    /** Whether the app may open its window by itself (not with --no-window). */
    @Volatile var enabled = true
    @Volatile private var launchedAt = 0L

    val steamDeck: Boolean by lazy {
        System.getenv("SteamDeck") == "1" || runCatching { File("/etc/os-release").readText().contains("steamos", ignoreCase = true) }.getOrDefault(false)
    }

    private fun exists(p: String?) = p != null && File(p).isFile

    /** Chromium-based browsers play the TV streams best (Edge first on Windows: it has the most sound and video formats). */
    private fun browser(): List<String>? {
        if (isWindows) {
            val pf = System.getenv("ProgramFiles") ?: "C:\\Program Files"
            val pf86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
            val local = System.getenv("LOCALAPPDATA") ?: ""
            return listOf("$pf86\\Microsoft\\Edge\\Application\\msedge.exe", "$pf\\Microsoft\\Edge\\Application\\msedge.exe",
                "$pf\\Google\\Chrome\\Application\\chrome.exe", "$pf86\\Google\\Chrome\\Application\\chrome.exe",
                "$local\\Google\\Chrome\\Application\\chrome.exe", "$pf\\BraveSoftware\\Brave-Browser\\Application\\brave.exe")
                .firstOrNull { exists(it) }?.let { listOf(it) }
        }
        if (isMac) {
            val home = System.getProperty("user.home")
            return listOf("Google Chrome", "Microsoft Edge", "Chromium", "Brave Browser").flatMap { n ->
                listOf("/Applications/$n.app/Contents/MacOS/$n", "$home/Applications/$n.app/Contents/MacOS/$n") }
                .firstOrNull { exists(it) }?.let { listOf(it) }
        }
        val path = (System.getenv("PATH") ?: "/usr/bin:/bin").split(':')
        listOf("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge", "microsoft-edge-stable", "brave-browser")
            .firstNotNullOfOrNull { n -> path.map { File(it, n) }.firstOrNull { it.canExecute() } }?.let { return listOf(it.path) }
        // the Steam Deck and other immutable systems install browsers as Flatpaks
        val flatpak = path.map { File(it, "flatpak") }.firstOrNull { it.canExecute() } ?: return null
        val installed = runCatching { ProcessBuilder(flatpak.path, "list", "--app", "--columns=application").start().inputStream.bufferedReader().readText() }.getOrDefault("")
        return listOf("com.google.Chrome", "org.chromium.Chromium", "com.microsoft.Edge", "com.brave.Browser")
            .firstOrNull { it in installed }?.let { listOf(flatpak.path, "run", it) }
    }

    @Synchronized fun open(fullscreen: Boolean = steamDeck) {
        val url = "http://127.0.0.1:${Host.port}/player"
        val cmd = browser()
        if (cmd == null) {
            Engine.note("No Chrome, Edge or Chromium found; opening the default browser at $url")
            runCatching {
                ProcessBuilder(when { isWindows -> listOf("rundll32", "url.dll,FileProtocolHandler", url); isMac -> listOf("open", url); else -> listOf("xdg-open", url) }).start()
            }
            return
        }
        // the window's own browser profile (inside the Flatpak's folder for a Flatpak browser, which can't see elsewhere)
        val profile = if (cmd.firstOrNull()?.endsWith("flatpak") == true)
            File(System.getProperty("user.home"), ".var/app/${cmd.last()}/data/smart-channel-window") else File(Files.dir, "window")
        val args = cmd + listOf("--app=$url", "--user-data-dir=${profile.path}", "--no-first-run", "--no-default-browser-check",
            "--autoplay-policy=no-user-gesture-required", "--hide-crash-restore-bubble", "--disable-features=Translate,MediaRouter",
            if (fullscreen) "--start-fullscreen" else "--window-size=1280,760")
        val p = runCatching { ProcessBuilder(args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }
            .onFailure { Engine.note("couldn't open the player window: ${it.message}") }.getOrNull() ?: return
        process = p; launchedAt = System.currentTimeMillis()
        thread(name = "window", isDaemon = true) {
            p.waitFor()
            // a browser that hands the window to one already running exits at once: then the page itself says when it closes
            if (process === p && System.currentTimeMillis() - launchedAt > 5000) DesktopPlayer.windowClosed()
        }
    }

    fun close() { process?.let { process = null; it.descendants().forEach { d -> d.destroy() }; it.destroy() } }
}
