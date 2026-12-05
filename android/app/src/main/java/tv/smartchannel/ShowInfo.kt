package tv.smartchannel

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.util.concurrent.LinkedBlockingDeque

/**
 * Show details and artwork from TVmaze (free, no account): poster, summary, premiere year, genres, rating, and
 * the air time of the latest and next episode (so we can tell a new episode from a repeat).
 * Each title is looked up once and kept in the `show_info` table; a background worker does the lookups politely
 * (TVmaze allows about 20 requests per 10 seconds).
 */
object ShowInfo {
    data class Info(val titleKey: String, val found: Boolean, val name: String = "", val year: Int = 0, val rating: Double = 0.0,
                    val genres: List<String> = emptyList(), val type: String = "", val poster: String = "", val posterSmall: String = "",
                    val summary: String = "", val prevAir: Long = 0, val nextAir: Long = 0)

    private data class Req(val title: String, val region: String, val mode: Int)   // mode: 0 TV show, 1 film channel, 2 long programme
    private val queue = LinkedBlockingDeque<Req>()
    private val queued = HashSet<String>()

    fun get(tk: String): Info? = Engine.db.readableDatabase.rawQuery(
        "SELECT found, name, year, rating, genres, type, poster, poster_small, summary, prev_air, next_air FROM show_info WHERE title_key=?",
        arrayOf(tk)).use { c ->
        if (!c.moveToFirst()) null else Info(tk, c.getInt(0) == 1, c.getString(1) ?: "", c.getInt(2), c.getDouble(3),
            (c.getString(4) ?: "").split(",").filter { it.isNotEmpty() }, c.getString(5) ?: "", c.getString(6) ?: "", c.getString(7) ?: "",
            c.getString(8) ?: "", c.getLong(9), c.getLong(10))
    }

    // TVmaze only knows TV series: films (on film channels) would only find wrong matches
    val FILM_CHANNEL = Regex("movie|cinema|film|kino|tv1000|hallmark|\\bamc\\b|\\btcm\\b|\\bhbo\\b|showtime|starz|cinemax|great! (movies|romance)", RegexOption.IGNORE_CASE)
    private const val FILM_MINUTES = 85   // anything this long is probably a film, whatever the channel

    /**
     * Ask for a lookup (front of the queue when it's for something on screen now). `region` is the channel's prefix;
     * `minutes` is the programme's length: 85+ minutes is looked up as a film first, wherever it's on.
     */
    fun request(title: String, region: String, urgent: Boolean = false, channel: String = "", minutes: Long = 0) {
        val mode = when {
            channel.isNotEmpty() && FILM_CHANNEL.containsMatchIn(channel) -> 1
            minutes >= FILM_MINUTES && !SPORT.containsMatchIn("$title $channel") -> 2
            else -> 0
        }
        if (mode == 1 && !Tmdb.configured()) return       // films need TMDB; TVmaze would only find wrong matches
        val tk = Names.titleKey(title); if (Names.titleKey(clean(title)).length < 3) return
        synchronized(queued) {
            if (tk in queued) return
            val fetched = Engine.db.readableDatabase.rawQuery("SELECT fetched, found FROM show_info WHERE title_key=?", arrayOf(tk)).use {
                if (it.moveToFirst()) it.getLong(0) to (it.getInt(1) == 1) else null }
            // found: refresh episode times daily; not found: try again after a week
            if (fetched != null && T.now() - fetched.first < (if (fetched.second) 20 * 3600 else 7 * 86400)) return
            queued += tk
        }
        if (urgent) queue.offerFirst(Req(title, region, mode)) else queue.offerLast(Req(title, region, mode))
    }

    /** Runs forever on a background thread in the service. */
    fun worker() {
        // one-time clean-up of loose one-word matches made by the first version
        if (Engine.db.meta("tvmaze_cleanup_1") == null) {
            Engine.db.writableDatabase.execSQL("DELETE FROM title_info WHERE title_key IN (SELECT title_key FROM show_info WHERE found=1 AND title_key NOT LIKE '% %')")
            Engine.db.writableDatabase.execSQL("DELETE FROM show_info WHERE title_key NOT LIKE '% %'")
            Engine.db.setMeta("tvmaze_cleanup_1", "done")
        }
        // one-time clean-up: long programmes (probably films) that were matched as TV shows get looked up again
        if (Engine.db.meta("film_cleanup_1") == null) {
            val keys = Engine.db.readableDatabase.rawQuery("SELECT title, stop - start FROM programmes WHERE stop - start >= ${FILM_MINUTES * 60} GROUP BY title", null).use { c ->
                val out = mutableSetOf<String>(); while (c.moveToNext()) out += Names.titleKey(c.getString(0) ?: ""); out }
            val w = Engine.db.writableDatabase
            for (k in keys) {
                val wasTv = w.rawQuery("SELECT 1 FROM show_info WHERE title_key=? AND type != 'Movie'", arrayOf(k)).use { it.moveToFirst() }
                if (wasTv) { w.delete("show_info", "title_key=?", arrayOf(k)); w.delete("title_info", "title_key=?", arrayOf(k)) }
            }
            Engine.db.setMeta("film_cleanup_1", "done")
            queueUpcoming()
        }
        while (true) {
            val (title, region, mode) = queue.take()
            try {
                val tmdb = Tmdb.configured()
                val found = when (mode) {
                    1 -> Tmdb.lookup(title, clean(title), true)
                    2 -> (tmdb && Tmdb.lookup(title, clean(title), true)) || lookup(title, region) || (tmdb && Tmdb.lookup(title, clean(title), false))
                    else -> lookup(title, region) || (tmdb && Thread.sleep(300).let { Tmdb.lookup(title, clean(title), false) })
                }
                if (!found) Engine.db.writableDatabase.insertWithOnConflict("show_info", null, ContentValues().apply {
                    put("title_key", Names.titleKey(title)); put("found", 0); put("fetched", T.now()) }, SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) { Log.w("SmartChannel", "show lookup $title: ${e.message}") }
            finally { synchronized(queued) { queued -= Names.titleKey(title) } }
            Thread.sleep(700)
        }
    }

    /** Queue every title on the main channels in the next 24 hours that we know nothing about yet. */
    fun queueUpcoming() {
        val now = T.now()
        Engine.db.readableDatabase.rawQuery("""SELECT p.title, c.name, MAX(p.stop - p.start) FROM programmes p JOIN channels c ON c.guide_key=p.guide_key
                WHERE c.bucket='main' AND p.stop>? AND p.start<? GROUP BY p.title ORDER BY MIN(p.start)""",
            arrayOf(now.toString(), (now + 86400).toString())).use { c ->
            while (c.moveToNext()) request(c.getString(0) ?: "", Names.prefix(c.getString(1) ?: ""), channel = c.getString(1) ?: "", minutes = c.getLong(2) / 60)
        }
    }

    private val SPORT = Regex("\\blive\\b|football|soccer|rugby|cricket|tennis|golf|f1|grand prix|nfl|nba|nhl|ufc|boxing|darts|snooker|efl|premier league|sport", RegexOption.IGNORE_CASE)

    private fun clean(t: String) = t.replace(Regex("^\\s*(new|live|premiere)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\.{3}.*$"), "").replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()

    private val COUNTRY = mapOf("UK" to "GB", "IR" to "IE", "US" to "US", "CA" to "CA", "AU" to "AU", "NZ" to "NZ", "LT" to "LT", "EN" to "GB")

    /** TVmaze lookup; returns true if the show was found and stored. */
    private fun lookup(title: String, region: String): Boolean {
        val q = clean(title)
        val tk = Names.titleKey(title)        // stored under the guide's own title
        val qk = Names.titleKey(q)            // matched against TVmaze names
        val arr = JSONArray(Net.text("https://api.tvmaze.com/search/shows?q=" + URLEncoder.encode(q, "UTF-8")))
        val want = COUNTRY[region]
        var best: JSONObject? = null; var bestScore = -1.0
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i); val s = r.getJSONObject("show")
            val nk = Names.titleKey(s.optString("name"))
            // same show: same name, or one name is the other plus more words ("Grand Designs" / "Grand Designs UK")
            val same = nk == qk || (nk.length >= 4 && (qk.startsWith("$nk ") || nk.startsWith("$qk ")))
            if (!same) continue
            val country = (s.optJSONObject("network") ?: s.optJSONObject("webChannel"))?.optJSONObject("country")?.optString("code")
            // one-word titles ("Air", "Survivor") are too ambiguous unless the name and the country both agree
            if (' ' !in qk && (nk != qk || (want != null && country != want))) continue
            var score = r.optDouble("score", 0.0) + (if (nk == qk) 0.3 else 0.0)
            if (want != null && country == want) score += 0.5
            if (s.optJSONObject("image") != null) score += 0.2
            if (score > bestScore) { bestScore = score; best = s }
        }
        val w = Engine.db.writableDatabase
        val show = best ?: return false
        Thread.sleep(700)
        val full = JSONObject(Net.text("https://api.tvmaze.com/shows/${show.getInt("id")}?embed[]=previousepisode&embed[]=nextepisode"))
        val emb = full.optJSONObject("_embedded")
        fun air(k: String) = emb?.optJSONObject(k)?.optString("airstamp")?.takeIf { it.isNotEmpty() }?.let {
            runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() } ?: 0L
        val img = full.optJSONObject("image")
        val year = full.optString("premiered").take(4).toIntOrNull() ?: 0
        val rating = full.optJSONObject("rating")?.optDouble("average", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val genres = full.optJSONArray("genres")?.strings() ?: emptyList()
        val type = full.optString("type")
        val summary = android.text.Html.fromHtml(full.optString("summary"), android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim()
        w.insertWithOnConflict("show_info", null, ContentValues().apply {
            put("title_key", tk); put("found", 1); put("fetched", T.now()); put("name", full.optString("name")); put("year", year)
            put("rating", rating); put("genres", genres.joinToString(",")); put("type", type)
            put("poster", img?.optString("original") ?: ""); put("poster_small", img?.optString("medium") ?: "")
            put("summary", summary.take(600)); put("prev_air", air("previousepisode")); put("next_air", air("nextepisode"))
            put("tvmaze_id", full.optInt("id"))
        }, SQLiteDatabase.CONFLICT_REPLACE)
        // Fill the picker's title details (year, genres, rating) unless the AI has already described this title.
        val ours = mapGenres(type, genres, summary)
        w.insertWithOnConflict("title_info", null, ContentValues().apply {
            put("title_key", tk); put("title", full.optString("name"))
            put("kind", when (type) { "News" -> "news"; "Sports" -> "sport"; else -> "series" })
            put("first_year", year); put("genres", ours.joinToString(",")); put("christmas", 0)
            put("quality", if (rating > 0) Math.round(rating / 2).toInt() else 0); put("updated", T.now())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        return true
    }

    /** After a TMDB key is added, titles nobody knew get another try straight away. */
    fun retryUnknown() { Engine.db.writableDatabase.delete("show_info", "found=0", null); queueUpcoming() }

    private fun mapGenres(type: String, genres: List<String>, summary: String): Set<String> {
        val out = mutableSetOf<String>()
        when (type) {
            "Reality" -> out += "reality"; "Game Show" -> out += "quiz/game show"; "Documentary" -> out += "documentary"
            "News" -> out += "news/current affairs"; "Sports" -> out += "sport"; "Talk Show" -> out += "talk show"
            "Animation" -> out += "animation"
        }
        for (g in genres) when (g) {
            "Science-Fiction" -> out += "sci-fi"; "Fantasy", "Supernatural" -> out += "fantasy"; "Comedy" -> out += "comedy"
            "Drama", "Medical", "Legal" -> out += "drama"; "Crime", "Mystery" -> out += "crime"; "Thriller", "Espionage" -> out += "thriller"
            "Horror" -> out += "horror"; "Action", "Adventure" -> out += "action"; "Romance" -> out += "romance"; "Family" -> out += "family"
            "Children" -> out += "kids"; "Anime" -> out += "animation"; "History", "War" -> out += "history"; "Nature" -> out += "nature"
            "Food" -> out += "cooking"; "Music" -> out += "music"; "Travel" -> out += "lifestyle"; "DIY" -> out += "property/building/renovation"
            "Sports" -> out += "sport"
        }
        if ("drama" in out && "history" in out) out += "period drama"
        if (Regex("renovat|self-build|building (their|a) |dream home|property|makeover|restor", RegexOption.IGNORE_CASE).containsMatchIn(summary))
            out += "property/building/renovation"
        return out
    }

    /** True when an episode of this show airs within 3 hours of `start` (so it's a first run, not a repeat). */
    fun isNewEpisode(i: Info?, start: Long): Boolean =
        i != null && i.found && ((i.prevAir > 0 && kotlin.math.abs(i.prevAir - start) < 3 * 3600) ||
            (i.nextAir > 0 && kotlin.math.abs(i.nextAir - start) < 3 * 3600))

    fun toJson(i: Info?): JSONObject? = if (i == null || !i.found) null else JSONObject()
        .put("name", i.name).put("year", i.year).put("rating", i.rating).put("genres", JSONArray(i.genres))
        .put("poster", i.poster).put("poster_small", i.posterSmall).put("summary", i.summary)
}
