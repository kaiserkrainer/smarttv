package tv.smartchannel

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.regex.Pattern

/** Shared helpers: time, names, settings files, HTTP and the database. Mirrors common.py on the PC. */
object T {
    /** The household's time zone: the box's own setting in the product edition, Vilnius for the home box. */
    val LT: ZoneId = if (BuildConfig.PRODUCT) ZoneId.systemDefault() else ZoneId.of("Europe/Vilnius")
    fun now(): Long = System.currentTimeMillis() / 1000
    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    fun hm(epoch: Long): String = Instant.ofEpochSecond(epoch).atZone(LT).format(HM)
    fun localHm(epoch: Long = now()): String = hm(epoch)
    fun localDow(epoch: Long = now()): Int = Instant.ofEpochSecond(epoch).atZone(LT).dayOfWeek.value   // 1=Mon..7=Sun
    fun localMd(epoch: Long = now()): String = Instant.ofEpochSecond(epoch).atZone(LT).let { "%02d-%02d".format(it.monthValue, it.dayOfMonth) }
}

object Names {
    // Android's regex engine (ICU) is Unicode-aware already and rejects UNICODE_CHARACTER_CLASS
    private const val U = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    val PREFIX: Pattern = Pattern.compile("^\\s*([A-Za-z0-9+ \\-]{1,12}?)\\s*[|:]")
    private val QUALITY = Pattern.compile(
        "\\b(fhd|uhd|hd|sd|hevc|h265|raw|4k|8k|backup|vip|60fps|50fps|europe|eu|lietuva)\\b|[ᴴᴰᵁˢᶠᴿᴬᵂ⁶⁰ᶠᵖˢ]+|\\(.*?\\)|\\[.*?\\]", U)
    private val NONWORD = Pattern.compile("[^\\w]+", U)
    private val BRACKETS = Pattern.compile("\\(.*?\\)|\\[.*?\\]", U)
    private val EPISODE_TAIL = Pattern.compile(
        "\\b(s\\d+\\s*e\\d+|season \\d+|series \\d+|episode \\d+|\\d+ sezonas|\\d+ serija)\\b.*$", U)

    fun prefix(name: String): String {
        val m = PREFIX.matcher(name)
        return if (m.find()) m.group(1)!!.trim().uppercase() else "?"
    }

    /** 'UK| BBC 1 FHD' -> 'bbc 1': merges HD/FHD/SD copies of one channel. */
    fun channelKey(name: String): String {
        var n = PREFIX.matcher(name).replaceFirst("")
        n = QUALITY.matcher(n).replaceAll(" ")
        return NONWORD.matcher(n).replaceAll(" ").trim().lowercase()
    }

    /** Normalised programme title for bans/likes/skips. */
    fun titleKey(title: String): String {
        var t = title.lowercase()
        t = BRACKETS.matcher(t).replaceAll(" ")
        t = EPISODE_TAIL.matcher(t).replaceAll(" ")
        t = NONWORD.matcher(t).replaceAll(" ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    /** Lower is better when choosing among copies of one channel. */
    fun qualityRank(name: String): Int {
        val n = name.uppercase()
        return when {
            "HEVC" in n || "H265" in n -> 3
            Regex("\\bFHD\\b|ᶠᴴᴰ").containsMatchIn(n) -> 0
            Regex("\\bHD\\b|ᴴᴰ").containsMatchIn(n) -> 1
            Regex("\\bSD\\b").containsMatchIn(n) -> 4
            else -> 2
        }
    }
}

/**
 * config.json (how to reach the TV service) and profile.json (household tastes) live in the app's files folder.
 * The home edition ships both inside the app; the product edition starts without them and setup writes them.
 * config.json is either {"type": "xtream", "server", "username", "password"} (a missing type means xtream)
 * or {"type": "m3u", "playlist": url, "epg": url}.
 */
object Files {
    lateinit var dir: File
    fun init(ctx: Context) {
        dir = ctx.filesDir
        for (name in listOf("config.json", "profile.json")) {
            val f = File(dir, name)
            if (!f.exists()) runCatching { ctx.assets.open(name).use { input -> f.outputStream().use { input.copyTo(it) } } }
        }
        if (!File(dir, "profile.json").exists()) saveProfile(Setup.defaultProfile())
    }
    fun configured(): Boolean = File(dir, "config.json").exists()
    fun config(): JSONObject = JSONObject(File(dir, "config.json").readText())
    fun saveConfig(c: JSONObject) = File(dir, "config.json").writeText(c.toString(2))
    /** The tastes of whoever is watching (see Profiles). */
    fun profile(): JSONObject = Profiles.tastes()
    /** The household's own profile.json: what's shared by everyone (countries, the weekly scan's sports...). */
    fun mainProfile(): JSONObject = JSONObject(File(dir, "profile.json").readText())
    fun saveProfile(p: JSONObject) = File(dir, "profile.json").writeText(p.toString(2))
}

object Net {
    const val UA = "Mozilla/5.0 (Linux; Android 11) ExoPlayer"
    const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

    fun open(url: String, ua: String = UA, timeoutMs: Int = 60_000): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", ua)
        c.connectTimeout = 20_000
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        return c
    }
    fun text(url: String, ua: String = UA): String = open(url, ua).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    fun toFile(url: String, dest: File) {
        val tmp = File(dest.path + ".part")
        open(url, timeoutMs = 300_000).inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        tmp.renameTo(dest)
    }
    fun streamUrl(streamId: Long): String {
        val c = Files.config()
        if (c.optString("type") == "m3u")      // playlist channels carry their own link
            return Engine.db.readableDatabase.rawQuery("SELECT url FROM channels WHERE stream_id=?", arrayOf(streamId.toString()))
                .use { if (it.moveToFirst()) it.getString(0) ?: "" else "" }
        return "${c.getString("server").trimEnd('/')}/live/${c.getString("username")}/${c.getString("password")}/$streamId.ts"
    }
}

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "tv.db", null, 9) {
    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
    override fun onCreate(db: SQLiteDatabase) {
        listOf(
            """CREATE TABLE channels (stream_id INTEGER PRIMARY KEY, name TEXT, category TEXT, epg_id TEXT, bucket TEXT,
               lang TEXT, catchup_days INTEGER, chan_key TEXT, quality INTEGER, guide_key TEXT)""",
            "CREATE INDEX ix_channels_guide ON channels(guide_key)",
            """CREATE TABLE programmes (guide_key TEXT, start INTEGER, stop INTEGER, title TEXT, descr TEXT, genre TEXT,
               season TEXT, episode TEXT, orig_title TEXT, source TEXT, PRIMARY KEY (guide_key, start))""",
            "CREATE INDEX ix_prog_time ON programmes(start, stop)",
            """CREATE TABLE history (id INTEGER PRIMARY KEY AUTOINCREMENT, started INTEGER, ended INTEGER, stream_id INTEGER,
               channel TEXT, title TEXT, title_key TEXT, genre TEXT, outcome TEXT, reason TEXT)""",
            "CREATE TABLE bans (title_key TEXT PRIMARY KEY, title TEXT, created INTEGER)",
            "CREATE TABLE likes (title_key TEXT PRIMARY KEY, title TEXT, created INTEGER)",
            "CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT)",
            """CREATE TABLE priorities (title_key TEXT, title TEXT, kind TEXT, channel TEXT, country TEXT, start INTEGER,
               why TEXT, week_of INTEGER, PRIMARY KEY (title_key, kind, week_of))""",
            """CREATE TABLE title_info (title_key TEXT PRIMARY KEY, title TEXT, kind TEXT, first_year INTEGER, genres TEXT,
               christmas INTEGER, quality INTEGER, updated INTEGER)""",
        ).forEach { db.execSQL(it) }
        onUpgrade(db, 1, 9)
    }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) db.execSQL("""CREATE TABLE IF NOT EXISTS show_info (title_key TEXT PRIMARY KEY, found INTEGER, fetched INTEGER,
            name TEXT, year INTEGER, rating REAL, genres TEXT, type TEXT, poster TEXT, poster_small TEXT, summary TEXT,
            prev_air INTEGER, next_air INTEGER, tvmaze_id INTEGER)""")
        if (o < 3) db.execSQL("CREATE TABLE IF NOT EXISTS wrong_guide (chan_key TEXT PRIMARY KEY, name TEXT, guide_key TEXT, created INTEGER)")
        if (o < 4) { db.execSQL("ALTER TABLE channels ADD COLUMN name_key TEXT"); db.execSQL("CREATE INDEX IF NOT EXISTS ix_channels_bucket ON channels(bucket)") }
        // the soundtrack languages each channel carries, noted when it plays (e.g. "cs,en" on a Czech sports channel)
        if (o < 5) db.execSQL("CREATE TABLE IF NOT EXISTS channel_audio (stream_id INTEGER PRIMARY KEY, langs TEXT, seen INTEGER)")
        // channels from a playlist link (M3U) keep their own stream link
        if (o < 6) db.execSQL("ALTER TABLE channels ADD COLUMN url TEXT")
        // what was played, under its original-language title too (so the dubbed copy isn't offered straight after)
        if (o < 7) db.execSQL("ALTER TABLE history ADD COLUMN orig_key TEXT DEFAULT ''")
        // the wrong-show log (WrongShows.kt) replaces "never use this channel's guide again": channels flagged before go into
        // the log and get their guide back at the next guide refresh, which is made due straight away
        if (o < 8) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS wrong_reports (id INTEGER PRIMARY KEY AUTOINCREMENT, reported INTEGER, stream_id INTEGER,
                channel TEXT, chan_key TEXT, guide_key TEXT, epg_id TEXT, title TEXT, descr TEXT, genre TEXT, start INTEGER, stop INTEGER,
                status TEXT, note TEXT)""")
            db.execSQL("CREATE TABLE IF NOT EXISTS guide_fixes (chan_key TEXT PRIMARY KEY, epg_id TEXT, note TEXT, created INTEGER)")
            db.execSQL("""INSERT INTO wrong_reports (reported, stream_id, channel, chan_key, guide_key, epg_id, title, descr, genre, start, stop, status, note)
                SELECT created, 0, name, chan_key, guide_key, CASE WHEN guide_key LIKE 'epg:%' THEN substr(guide_key, 5) ELSE '' END,
                    '', '', '', 0, 0, 'open', 'Reported before the log existed; the channel had been left out of the guide since and now has it back.'
                FROM wrong_guide""")
            db.execSQL("UPDATE meta SET v='1' WHERE k='refreshed' AND EXISTS (SELECT 1 FROM wrong_guide)")
            db.execSQL("DELETE FROM wrong_guide")
        }
        // profiles (Profiles.kt): history, likes and bans belong to whoever was watching; what there was is the household's
        if (o < 9) {
            db.execSQL("ALTER TABLE history ADD COLUMN profile TEXT NOT NULL DEFAULT 'main'")
            db.execSQL("CREATE INDEX IF NOT EXISTS ix_history_profile ON history(profile, started)")
            for (t in listOf("likes", "bans")) {
                db.execSQL("CREATE TABLE ${t}_p (profile TEXT NOT NULL DEFAULT 'main', title_key TEXT, title TEXT, created INTEGER, PRIMARY KEY (profile, title_key))")
                db.execSQL("INSERT INTO ${t}_p (profile, title_key, title, created) SELECT 'main', title_key, title, created FROM $t")
                db.execSQL("DROP TABLE $t")
                db.execSQL("ALTER TABLE ${t}_p RENAME TO $t")
            }
        }
    }

    fun meta(k: String): String? = readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(k)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    fun setMeta(k: String, v: String?) {
        if (v == null) writableDatabase.delete("meta", "k=?", arrayOf(k))
        else writableDatabase.insertWithOnConflict("meta", null, ContentValues().apply { put("k", k); put("v", v) },
            SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun keys(sql: String, vararg args: String): MutableSet<String> = readableDatabase.rawQuery(sql, args).use { c ->
        val out = mutableSetOf<String>(); while (c.moveToNext()) c.getString(0)?.let { out += it }; out
    }
}

fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
fun JSONObject.strList(k: String): List<String> = optJSONArray(k)?.strings() ?: emptyList()
