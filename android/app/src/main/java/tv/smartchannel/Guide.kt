package tv.smartchannel

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.text.Html
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import android.util.Xml
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

/** Sorts provider channels into buckets (port of pool.py). */
object Pool {
    private const val I = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    private val SEPARATOR = Pattern.compile("^\\W*#{2,}|^\\s*[-=*]{3,}|^\\s*#")
    private val EMPTY = Pattern.compile("no event|^\\s*(end|ended)\\s*\\||offline|coming soon", I)
    private val EVENT = Pattern.compile("\\bppv\\b|\\bevent\\b|@|\\bvs\\.?\\b| v | - .* - |\\blive \\||\\bnext \\||\\d{1,2}(:\\d\\d)?\\s*(am|pm)\\b", I)
    val SPORT: Pattern = Pattern.compile("sport|soccer|football|futbol|fútbol|calcio|f1|formula|moto ?gp|nba|nfl|nhl|mlb|ufc|boxing|tennis|golf|" +
        "rugby|cricket|dazn|espn|bein|eurosport|arena|viaplay sport|setanta|premier league|liga|ligue|bundesliga|serie a|hockey|basket|darts|snooker|racing|wwe", I)
    private val ENGLISH_CATS = Pattern.compile(
        "^(UK|US|AU|NZ)\\s*[|:]|^CA\\s*\\|\\s*(ENGLISH|KIDS|LOCALS|SPORT|SPORTSNET|STINGRAY|PRIME|SN\\+|TSN\\+|AHL|OHL|WHL|QMJHL|SOCCER)|" +
        "^IR\\s*\\|\\s*IRELAND|^EN\\s*[|:]|ENGLISH|^24/7|^4K UHD|^FORMULA 1|WORLD LIVE SPORTS", I)
    private val LT_CATS = Pattern.compile("^LT\\s*\\|", I)
    private val FRENCH_CA = Pattern.compile("^CA\\s*\\|\\s*(FRENCH|FOREIGN)", I)

    // ---- the product edition: "home" channels are those of the countries chosen in setup ----
    private val ALIASES = mapOf(
        "UK" to setOf("UK", "GB", "EN", "ENG"), "IE" to setOf("IE", "IRL", "IRE", "IR"), "US" to setOf("US", "USA"),
        "CA" to setOf("CA", "CAN"), "AU" to setOf("AU", "AUS"), "NZ" to setOf("NZ"), "DE" to setOf("DE", "GER", "DEU"),
        "FR" to setOf("FR", "FRA"), "ES" to setOf("ES", "ESP"), "IT" to setOf("IT", "ITA"), "NL" to setOf("NL", "NED", "NLD"),
        "PL" to setOf("PL", "POL"), "PT" to setOf("PT", "POR", "PRT"), "SE" to setOf("SE", "SWE"), "NO" to setOf("NO", "NOR"),
        "DK" to setOf("DK", "DEN", "DNK"), "LT" to setOf("LT", "LTU"))
    /** The prefixes providers use for a country: "UK" also covers "GB" and "EN", "IE" covers "IR" and "IRL"... */
    fun codesFor(country: String): Set<String> = ALIASES[country.uppercase()] ?: setOf(country.uppercase())
    @Volatile private var home: Set<String> = emptySet()
    fun setCountries(countries: List<String>) { home = countries.flatMap { codesFor(it) }.toSet() }

    /** "UK| BBC One", a category "UK: Sports", or a playlist's tvg-country -> "UK"; "" when nothing says. */
    fun region(name: String, cat: String, hint: String = ""): String {
        for (s in listOf(hint, Names.prefix(name), Names.prefix(cat))) {
            val p = s.trim().uppercase()
            if (p.length in 2..3 && p.all { it.isLetter() }) return p
        }
        return ""
    }

    /** The channels the household watches: English/Lithuanian on the home box, the chosen countries in the product. */
    fun isHome(lang: String) = lang == "en" || lang == "lt" || lang == "home"

    private fun productBucket(name0: String, cat: String, hasEpg: Boolean, hint: String): Pair<String, String> {
        val name = name0.trim()
        if (name.isEmpty() || SEPARATOR.matcher(name).find() || EMPTY.matcher(name).find()) return "skip" to ""
        val r = region(name, cat, hint)
        val isHomeChannel = home.isEmpty() || r.isEmpty() || r in home   // a playlist without country prefixes is all "home"
        val is247 = Regex("^\\s*24/7").containsMatchIn(name) || "24/7" in cat
        val isEvent = EVENT.matcher(name).find() && !hasEpg && !is247
        val isSport = SPORT.matcher(name).find() || SPORT.matcher(cat).find()
        if (isHomeChannel) {
            if (is247) return "loop247" to "home"
            if (isEvent) return "event" to "home"
            return (if (hasEpg) "main" else "main_noguide") to "home"
        }
        if (isSport) return (if (isEvent) "event" else "foreign_sport") to "other"
        return "skip" to ""
    }

    fun bucket(name0: String, cat: String, hasEpg: Boolean, hint: String = ""): Pair<String, String> {
        if (BuildConfig.PRODUCT) return productBucket(name0, cat, hasEpg, hint)
        val name = name0.trim()
        if (SEPARATOR.matcher(name).find() || EMPTY.matcher(name).find()) return "skip" to ""
        var lang = ""
        if (LT_CATS.matcher(cat).find() || Regex("^\\s*LT\\s*[|:]").containsMatchIn(name)) lang = "lt"
        else if (ENGLISH_CATS.matcher(cat).find() && !FRENCH_CA.matcher(cat).find()) lang = "en"
        else if (Regex("^\\s*(UK|US|AU|NZ|EN|ENGLISH)\\s*[|:]").containsMatchIn(name)) lang = "en"
        if (lang == "en" && Regex("WORLD LIVE SPORTS|4K UHD", RegexOption.IGNORE_CASE).containsMatchIn(cat)) {
            val p = Names.prefix(name)
            if (p != "?" && p !in setOf("UK", "US", "CA", "AU", "NZ", "EN", "4K")) lang = ""
        }
        val is247 = Regex("^\\s*24/7").containsMatchIn(name) || "24/7" in cat
        val isEvent = EVENT.matcher(name).find() && !hasEpg && !is247
        val isSport = SPORT.matcher(name).find() || SPORT.matcher(cat).find()
        if (lang.isNotEmpty()) {
            if (is247) return "loop247" to lang
            if (isEvent && lang != "lt") return "event" to lang
            return (if (hasEpg || lang == "lt") "main" else "main_noguide") to lang
        }
        if (isSport) return (if (isEvent) "event" else "foreign_sport") to "other"
        return "skip" to ""
    }
}

/**
 * Downloads the channel list and guide and loads them into the database (port of refresh.py): from an Xtream login
 * (player_api.php + xmltv.php) or from a playlist link (M3U) with its guide (XMLTV, plain or gzipped).
 */
class Guide(private val db: Db, private val log: (String) -> Unit) {
    private val dir get() = Files.dir

    private fun auth(): String {
        val c = Files.config()
        return "username=" + URLEncoder.encode(c.getString("username"), "UTF-8") +
               "&password=" + URLEncoder.encode(c.getString("password"), "UTF-8")
    }

    private fun fresh(f: File, force: Boolean) = !force && f.exists() && System.currentTimeMillis() - f.lastModified() < 6 * 3600_000L

    fun refresh(force: Boolean = false) {
        val c = Files.config()
        Pool.setCountries(Files.mainProfile().strList("countries"))
        if (c.optString("type") == "m3u") fetchPlaylist(c, force) else fetchXtream(c, force)
        loadProgrammes()
        if (!BuildConfig.PRODUCT) LtGuide(db, log).fill()          // tv3.lt is only used for the home box
        db.setMeta("refreshed", T.now().toString())
        log("guide refreshed")
    }

    private fun fetchXtream(c: JSONObject, force: Boolean) {
        val base = c.getString("server").trimEnd('/')
        val targets = mapOf(
            "get_live_categories.json" to "$base/player_api.php?${auth()}&action=get_live_categories",
            "get_live_streams.json" to "$base/player_api.php?${auth()}&action=get_live_streams",
            "epg.xml" to "$base/xmltv.php?${auth()}",
        )
        for ((name, url) in targets) {
            val f = File(dir, name)
            if (fresh(f, force)) continue
            log("downloading $name")
            Net.toFile(url, f)
        }
        loadChannels()
    }

    private fun fetchPlaylist(c: JSONObject, force: Boolean) {
        val list = File(dir, "playlist.m3u")
        if (!fresh(list, force)) { log("downloading the playlist"); Net.toFile(c.getString("playlist"), list) }
        val epgUrl = c.optString("epg").ifBlank { playlistGuideLink(list) }     // many playlists name their guide in the header
        val epg = File(dir, "epg.xml")
        if (epgUrl.isNotBlank() && !fresh(epg, force)) { log("downloading the guide"); Net.toFile(epgUrl, epg) }
        loadPlaylist(list)
    }

    private fun playlistGuideLink(f: File): String {
        val head = f.bufferedReader().use { it.readLine() ?: "" }
        return Regex("(?:url-tvg|x-tvg-url)=\"([^\"]+)\"").find(head)?.groupValues?.get(1)?.split(',')?.first()?.trim() ?: ""
    }

    private val ATTR = Regex("([A-Za-z0-9-]+)=\"([^\"]*)\"")

    /** A playlist channel's id: the same link always gets the same number, so history and skips survive a refresh. */
    private fun stableId(url: String): Long {
        val d = java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        var v = 0L
        for (i in 0 until 6) v = (v shl 8) or (d[i].toLong() and 0xff)
        return v
    }

    private fun loadPlaylist(f: File) {
        fixes = WrongShows.fixes(db)
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.delete("channels", null, null)
            var kept = 0; var total = 0
            var info: String? = null
            f.bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.startsWith("#EXTINF", ignoreCase = true)) { info = line; continue }
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val inf = info ?: continue
                    info = null; total++
                    val attrs = ATTR.findAll(inf).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    // the name follows the first comma after the attributes (attribute values may contain commas)
                    val q = inf.lastIndexOf('"'); val comma = inf.indexOf(',', if (q >= 0) q else 0)
                    val name = (if (comma >= 0) inf.substring(comma + 1).trim() else "").ifEmpty { attrs["tvg-name"] ?: "" }
                    val catchup = (attrs["catchup-days"] ?: attrs["timeshift"])?.toIntOrNull() ?: 0
                    if (store(w, stableId(line), name, attrs["group-title"] ?: "", attrs["tvg-id"] ?: "", catchup, line, attrs["tvg-country"] ?: "")) kept++
                }
            }
            w.setTransactionSuccessful()
            log("channels kept: $kept of $total")
        } finally { w.endTransaction() }
    }

    /** Sorts one channel into a bucket and stores it; false if it's not one we'd ever play. */
    private fun store(w: SQLiteDatabase, streamId: Long, name0: String, cat: String, epgId: String, catchup: Int, url: String?, hint: String): Boolean {
        val name = name0.trim()
        val key = Names.channelKey(name)
        // a guide fix from the wrong-show log (WrongShows) wins over the provider's own link
        val epg = fixes[key] ?: trustedGuide(name, epgId)
        val (bucket, lang) = Pool.bucket(name, cat, epg.isNotEmpty(), hint)
        if (bucket == "skip") return false
        w.insertWithOnConflict("channels", null, ContentValues().apply {
            put("stream_id", streamId); put("name", name); put("category", cat); put("epg_id", epg)
            put("bucket", bucket); put("lang", lang); put("catchup_days", catchup); put("chan_key", key)
            put("quality", Names.qualityRank(name)); if (url != null) put("url", url)
            put("guide_key", if (epg.isNotEmpty()) "epg:$epg" else if (lang == "lt") "lt:$key" else "")
            if (bucket == "loop247" || bucket == "main_noguide")   // what the channel's name says it plays
                put("name_key", Names.titleKey(Names.PREFIX.matcher(name).replaceFirst("").replace(LOOP_PREFIX, "")))
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    private fun loadChannels() {
        val cats = JSONArray(File(dir, "get_live_categories.json").readText()).let { a ->
            (0 until a.length()).associate { a.getJSONObject(it).getString("category_id") to a.getJSONObject(it).optString("category_name") }
        }
        fixes = WrongShows.fixes(db)
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.delete("channels", null, null)
            var kept = 0; var total = 0
            // read the 19 MB list one channel at a time; loading it whole runs the box out of memory
            JsonReader(File(dir, "get_live_streams.json").bufferedReader()).use { jr ->
                jr.beginArray()
                while (jr.hasNext()) {
                    total++
                    val s = HashMap<String, String>()
                    jr.beginObject()
                    while (jr.hasNext()) {
                        val k = jr.nextName()
                        if (jr.peek() == JsonToken.NULL) { jr.nextNull(); continue }
                        when {
                            k !in WANTED_FIELDS -> jr.skipValue()
                            jr.peek() == JsonToken.BOOLEAN -> s[k] = jr.nextBoolean().toString()
                            jr.peek() == JsonToken.STRING || jr.peek() == JsonToken.NUMBER -> s[k] = jr.nextString()
                            else -> jr.skipValue()
                        }
                    }
                    jr.endObject()
                    val streamId = s["stream_id"]?.toLongOrNull() ?: continue
                    val catchup = if (s["tv_archive"] == "1") s["tv_archive_duration"]?.toIntOrNull() ?: 0 else 0
                    if (store(w, streamId, s["name"] ?: "", cats[s["category_id"]] ?: "", s["epg_channel_id"] ?: "", catchup, null, "")) kept++
                }
                jr.endArray()
            }
            w.setTransactionSuccessful()
            log("channels kept: $kept of $total")
        } finally { w.endTransaction() }
    }

    private val FREE_STREAMING = Regex("fast|pluto|samsung|roku|stirr|xumo|freevee", RegexOption.IGNORE_CASE)
    private val WEST = Regex("\\b(west|pacific)\\b", RegexOption.IGNORE_CASE)
    private var fixes: Map<String, String> = emptyMap()

    /**
     * The provider sometimes wires a channel to another channel's guide. Ignore the guide when:
     *  - it's a free-streaming channel's guide (e.g. "MotorTrend FAST TV") on a normal channel,
     *  - a West Coast feed uses what looks like the East Coast guide (3 hours out).
     * (A channel reported as showing the wrong thing keeps its guide; see WrongShows for the log and for guide fixes.)
     */
    private fun trustedGuide(name: String, epg: String): String {
        if (epg.isEmpty()) return ""
        if (FREE_STREAMING.containsMatchIn(epg) && !FREE_STREAMING.containsMatchIn(name)) return ""
        if (WEST.containsMatchIn(name) && !WEST.containsMatchIn(epg)) return ""
        return epg
    }

    private val LOOP_PREFIX = Regex("^\\s*24/7\\s*")
    private val WANTED_FIELDS = setOf("name", "stream_id", "category_id", "epg_channel_id", "tv_archive", "tv_archive_duration")

    private val XMLTV = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    private val XMLTV_NOZ = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private fun ts(v: String): Long = try { XMLTV.parse(v.trim())!!.time / 1000 } catch (e: Exception) {
        XMLTV_NOZ.parse(v.trim().take(14))!!.time / 1000
    }

    /** Guide files are often served gzipped (.xml.gz); tell by the first two bytes. */
    private fun openMaybeGzipped(f: File): java.io.InputStream {
        val bin = f.inputStream().buffered(1 shl 16)
        bin.mark(2); val a = bin.read(); val b = bin.read(); bin.reset()
        return if (a == 0x1f && b == 0x8b) java.util.zip.GZIPInputStream(bin, 1 shl 16).buffered(1 shl 16) else bin
    }

    private fun loadProgrammes() {
        val wanted = db.keys("SELECT DISTINCT epg_id FROM channels WHERE epg_id != '' AND bucket IN ('main','foreign_sport')")
        val now = T.now(); val lo = now - 6 * 3600; val hi = now + 48 * 3600
        val w = db.writableDatabase
        w.beginTransaction()
        var n = 0
        try {
            w.delete("programmes", "source='provider'", null)
            w.delete("programmes", "stop < ?", arrayOf((now - 86400).toString()))
            val epg = File(dir, "epg.xml")
            if (!epg.exists()) { w.setTransactionSuccessful(); log("no guide for these channels"); return }
            val p = Xml.newPullParser()
            openMaybeGzipped(epg).use { input ->
                p.setInput(input, null)
                var cid: String? = null; var st = 0L; var sp = 0L
                var title = ""; var desc = ""; var cat = ""; var field: String? = null
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    when (ev) {
                        XmlPullParser.START_TAG -> when (p.name) {
                            "programme" -> {
                                val c = p.getAttributeValue(null, "channel")
                                if (c != null && c in wanted) {
                                    st = ts(p.getAttributeValue(null, "start")); sp = ts(p.getAttributeValue(null, "stop"))
                                    cid = if (sp > lo && st < hi) c else null
                                    title = ""; desc = ""; cat = ""
                                } else cid = null
                            }
                            "title", "desc", "category" -> if (cid != null) field = p.name
                        }
                        XmlPullParser.TEXT -> if (cid != null && field != null) when (field) {
                            "title" -> title += p.text; "desc" -> desc += p.text; "category" -> if (cat.isEmpty()) cat = p.text
                        }
                        XmlPullParser.END_TAG -> {
                            if (p.name == "title" || p.name == "desc" || p.name == "category") field = null
                            if (p.name == "programme" && cid != null) {
                                w.insertWithOnConflict("programmes", null, ContentValues().apply {
                                    put("guide_key", "epg:$cid"); put("start", st); put("stop", sp); put("title", title.trim())
                                    put("descr", desc.trim()); put("genre", cat.trim()); put("season", ""); put("episode", "")
                                    put("orig_title", ""); put("source", "provider")
                                }, SQLiteDatabase.CONFLICT_REPLACE)
                                n++; cid = null
                            }
                        }
                    }
                    ev = p.next()
                }
            }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
        log("guide programmes loaded: $n")
    }
}

/** Fills Lithuanian guide gaps from tv3.lt (port of lt_guide.py; the AI step comes later). */
class LtGuide(private val db: Db, private val log: (String) -> Unit) {
    companion object { }
    private val slugs = mapOf(
        "lrt" to "lrt", "lrt plius" to "lrt_plius", "lnk" to "lnk", "btv" to "btv", "tv8" to "tv8",
        "rytas" to "lietuvos_rytas_tv", "lietuvos rytas tv" to "lietuvos_rytas_tv",
        "viasat nature" to "viasat_nature_cee", "viasat explore" to "viasat_explore_cee",
        "national geographics" to "national_geographic_channel_rrf", "sport 1 baltic" to "sport_1",
        "tv1000 action" to "viasat_kino_action", "3plus" to "tv3plus", "3 sport" to "go3_sport_1", "3 sport 2" to "go3_sport_2",
    )
    data class P(val start: Long, var stop: Long, val title: String, val descr: String, val genre: String,
                         val season: String, val episode: String, val orig: String)

    fun coverage(gk: String, lo: Long, hi: Long): Double {
        var got = 0L
        db.readableDatabase.rawQuery("SELECT start, stop FROM programmes WHERE guide_key=? AND stop>? AND start<?",
            arrayOf(gk, lo.toString(), hi.toString())).use { c ->
            while (c.moveToNext()) got += maxOf(0L, minOf(c.getLong(1), hi) - maxOf(c.getLong(0), lo))
        }
        return minOf(1.0, got.toDouble() / (hi - lo))
    }

    fun merge(gk: String, progs: List<P>, source: String) {
        val existing = mutableListOf<Pair<Long, Long>>()
        db.readableDatabase.rawQuery("SELECT start, stop FROM programmes WHERE guide_key=?", arrayOf(gk)).use { c ->
            while (c.moveToNext()) existing += c.getLong(0) to c.getLong(1)
        }
        val w = db.writableDatabase
        for (p in progs) {
            if (existing.any { (s, e) -> minOf(p.stop, e) - maxOf(p.start, s) > 300 }) continue
            w.insertWithOnConflict("programmes", null, ContentValues().apply {
                put("guide_key", gk); put("start", p.start); put("stop", p.stop); put("title", p.title); put("descr", p.descr)
                put("genre", p.genre); put("season", p.season); put("episode", p.episode); put("orig_title", p.orig); put("source", source)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            existing += p.start to p.stop
        }
    }

    private fun unescape(s: String) = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim()
    private fun field(block: String, label: String): String =
        Regex(Regex.escape(label) + "\\s*</span>\\s*<span class=\"b-font\">\\s*([^<]*)").find(block)?.let { unescape(it.groupValues[1]) } ?: ""

    private fun tv3Day(slug: String, day: LocalDate): List<P> {
        val page = Net.text("https://www.tv3.lt/programos/$slug?d=$day", Net.WEB_UA)
        val out = mutableListOf<P>()
        var date = day; var prev = -1
        val blocks = Regex("<div class=\"program-item-block\"[\\s\\S]*?(?=<div class=\"program-item-block\"|<footer|$)").findAll(page)
        for (m in blocks) {
            val b = m.value
            val t = Regex("<div class=\"time\">\\s*(\\d{1,2}):(\\d\\d)\\s*</div>").find(b) ?: continue
            val title = Regex("<div class=\"title\">\\s*([^<]+?)\\s*</div>").find(b) ?: continue
            val hm = t.groupValues[1].toInt() * 60 + t.groupValues[2].toInt()
            if (prev >= 0 && hm < prev) date = date.plusDays(1)
            prev = hm
            val start = LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hm / 60, hm % 60).atZone(T.LT).toEpochSecond()
            val desc = Regex("<div class=\"text-block\">\\s*([\\s\\S]*?)\\s*</div>").find(b)?.groupValues?.get(1)?.let {
                unescape(it.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").take(600) } ?: ""
            out += P(start, start + 3600, unescape(title.groupValues[1]), desc, field(b, "Žanras:"), field(b, "Sezonas:"),
                field(b, "Serija:"), field(b, "Pavadinimas originalo kalba:"))
        }
        return out
    }

    /** Lithuanian channels whose next 24 hours are still under 90% covered: (guide key, channel name). */
    fun gaps(): List<Pair<String, String>> {
        val now = T.now(); val out = mutableListOf<Pair<String, String>>(); val seen = mutableSetOf<String>()
        db.readableDatabase.rawQuery("SELECT guide_key, name FROM channels WHERE lang='lt' AND bucket='main' ORDER BY quality", null).use { c ->
            while (c.moveToNext()) { val gk = c.getString(0); if (seen.add(gk) && coverage(gk, now - 1800, now + 86400) < 0.9) out += gk to c.getString(1) }
        }
        return out
    }

    fun fill() {
        val now = T.now(); val lo = now - 1800; val hi = now + 86400
        val groups = linkedMapOf<String, Pair<String, String>>()
        db.readableDatabase.rawQuery("SELECT guide_key, chan_key, name FROM channels WHERE lang='lt' AND bucket='main' ORDER BY quality", null).use { c ->
            while (c.moveToNext()) groups.putIfAbsent(c.getString(0), c.getString(1) to c.getString(2))
        }
        val today = LocalDate.now(T.LT)
        for ((gk, kn) in groups) {
            val (key, name) = kn
            if (coverage(gk, lo, hi) >= 0.9) continue
            val slug = slugs[key] ?: continue
            try {
                val progs = (tv3Day(slug, today) + tv3Day(slug, today.plusDays(1))).sortedBy { it.start }.toMutableList()
                for (i in 0 until progs.size - 1) progs[i].stop = progs[i + 1].start
                merge(gk, progs.filter { it.stop > it.start }, "tv3.lt")
                log("tv3.lt filled $name: ${(coverage(gk, lo, hi) * 100).toInt()}%")
            } catch (e: Exception) {
                Log.w("SmartChannel", "tv3.lt $slug failed", e)
            }
        }
    }
}

fun JSONObject.optMap(k: String): Map<String, JSONObject> =
    optJSONObject(k)?.let { o -> o.keys().asSequence().associateWith { o.optJSONObject(it) ?: JSONObject() } } ?: emptyMap()
