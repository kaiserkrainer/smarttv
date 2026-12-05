package tv.smartchannel

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Film (and fallback TV) details and artwork from TMDB. Needs the household's own TMDB key, entered in Settings.
 * "This product uses the TMDB API but is not endorsed or certified by TMDB."
 */
object Tmdb {
    private const val IMG = "https://image.tmdb.org/t/p/"
    private var genreNames: Map<Int, String>? = null
    private val CHRISTMAS = Regex("christmas|xmas|santa claus|holiday season|north pole|grinch|nutcracker|scrooge", RegexOption.IGNORE_CASE)

    fun configured() = Settings.tmdb().isNotEmpty()

    private fun get(path: String, params: Map<String, String> = emptyMap()): JSONObject {
        val tok = Settings.tmdb()
        val bearer = tok.length > 60          // a v4 "API Read Access Token" (long) rather than a v3 "API key"
        val q = params.map { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }.toMutableList()
        if (!bearer) q += "api_key=" + URLEncoder.encode(tok, "UTF-8")
        val c = Net.open("https://api.themoviedb.org/3$path?" + q.joinToString("&"))
        if (bearer) c.setRequestProperty("Authorization", "Bearer $tok")
        c.setRequestProperty("Accept", "application/json")
        if (c.responseCode == 401) throw IllegalStateException("TMDB didn't accept the key")
        return JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    /** null when the key works, otherwise a short reason. */
    fun test(): String? = runCatching { get("/configuration"); null }.getOrElse { it.message ?: "failed" }

    private fun genres(): Map<Int, String> = genreNames ?: run {
        val m = mutableMapOf<Int, String>()
        for (kind in listOf("movie", "tv")) runCatching {
            val a = get("/genre/$kind/list", mapOf("language" to "en-GB")).getJSONArray("genres")
            for (i in 0 until a.length()) m[a.getJSONObject(i).getInt("id")] = a.getJSONObject(i).getString("name")
        }
        m.also { genreNames = it }
    }

    /** Look up a film (or a TV show TVmaze didn't know). Returns true if found and stored. */
    fun lookup(title: String, query: String, film: Boolean): Boolean {
        val tk = Names.titleKey(title); val qk = Names.titleKey(query)
        val res = get(if (film) "/search/movie" else "/search/tv", mapOf("query" to query, "language" to "en-GB", "include_adult" to "false"))
            .optJSONArray("results") ?: return false
        var best: JSONObject? = null; var bestScore = -1.0
        for (i in 0 until minOf(res.length(), 10)) {
            val r = res.getJSONObject(i)
            val names = listOf(r.optString(if (film) "title" else "name"), r.optString(if (film) "original_title" else "original_name"))
            val exact = names.any { Names.titleKey(it) == qk }
            val close = names.any { val nk = Names.titleKey(it); nk.length >= 4 && (qk.startsWith("$nk ") || nk.startsWith("$qk ")) }
            if (!exact && !close) continue
            if (' ' !in qk && !exact) continue
            val score = (if (exact) 2.0 else 0.0) + kotlin.math.ln(1.0 + r.optDouble("popularity", 0.0)) + kotlin.math.ln(1.0 + r.optDouble("vote_count", 0.0)) / 3
            if (score > bestScore) { bestScore = score; best = r }
        }
        val r = best ?: return false
        val date = r.optString(if (film) "release_date" else "first_air_date")
        val year = date.take(4).toIntOrNull() ?: 0
        val votes = r.optInt("vote_count"); val vote = r.optDouble("vote_average", 0.0)
        val gs = r.optJSONArray("genre_ids")?.let { a -> (0 until a.length()).mapNotNull { genres()[a.getInt(it)] } } ?: emptyList()
        val overview = r.optString("overview")
        val poster = r.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" }
        val w = Engine.db.writableDatabase
        w.insertWithOnConflict("show_info", null, ContentValues().apply {
            put("title_key", tk); put("found", 1); put("fetched", T.now()); put("name", r.optString(if (film) "title" else "name"))
            put("year", year); put("rating", if (votes >= 20) vote else 0.0); put("genres", gs.joinToString(",")); put("type", if (film) "Movie" else "TV")
            put("poster", poster?.let { IMG + "w500" + it } ?: ""); put("poster_small", poster?.let { IMG + "w185" + it } ?: "")
            put("summary", overview.take(600)); put("prev_air", 0); put("next_air", 0); put("tvmaze_id", 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        val ours = mutableSetOf<String>()
        for (g in gs) when (g) {
            "Science Fiction", "Sci-Fi & Fantasy" -> { ours += "sci-fi"; if (g == "Sci-Fi & Fantasy") ours += "fantasy" }
            "Fantasy" -> ours += "fantasy"; "Comedy" -> ours += "comedy"; "Drama" -> ours += "drama"; "Romance" -> ours += "romance"
            "Crime", "Mystery" -> ours += "crime"; "Thriller" -> ours += "thriller"; "Horror" -> ours += "horror"
            "Action", "Adventure", "Action & Adventure" -> ours += "action"; "Family" -> ours += "family"; "Kids" -> ours += "kids"
            "Animation" -> ours += "animation"; "History", "War", "War & Politics" -> ours += "history"; "Documentary" -> ours += "documentary"
            "Music" -> ours += "music"; "Reality" -> ours += "reality"; "News" -> ours += "news/current affairs"; "Talk" -> ours += "talk show"
        }
        if ("drama" in ours && "history" in ours) ours += "period drama"
        val xmas = CHRISTMAS.containsMatchIn("$query $overview")
        w.insertWithOnConflict("title_info", null, ContentValues().apply {
            put("title_key", tk); put("title", r.optString(if (film) "title" else "name")); put("kind", if (film) "movie" else "series")
            put("first_year", year); put("genres", ours.joinToString(",")); put("christmas", if (xmas) 1 else 0)
            put("quality", if (votes >= 50) Math.round(vote / 2).toInt() else 0); put("updated", T.now())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }
}
