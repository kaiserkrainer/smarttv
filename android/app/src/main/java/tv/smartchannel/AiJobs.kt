package tv.smartchannel

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The three AI jobs (ports of enrich.py, weekly_scan.py and the AI step of lt_guide.py). */
object AiJobs {
    @Volatile var busy = ""

    /**
     * Runs whatever is due. Called after each guide refresh and when a key is saved.
     * The Lithuanian guide filler ([ltFill]) is switched off: it web-researched every Lithuanian channel without a guide
     * each night, mostly finding nothing, and was most of the API bill. tv3.lt's guide still fills what it can.
     */
    fun runDue(forceWeekly: Boolean = false) {
        if (!Ai.configured() || busy.isNotEmpty()) return
        try {
            busy = "title details"; titleDetails()
            val last = Engine.db.meta("weekly_scan")?.toLongOrNull() ?: 0
            if (forceWeekly || T.now() - last >= 7 * 86400) { busy = "weekly highlights"; weeklyScan() }
        } finally { busy = "" }
    }

    private fun obj(vararg kv: Pair<String, Any>) = JSONObject().apply { kv.forEach { put(it.first, it.second) } }
    private fun str(desc: String = "") = obj("type" to "string").apply { if (desc.isNotEmpty()) put("description", desc) }
    private fun enumOf(vararg v: String) = obj("type" to "string", "enum" to JSONArray(v.toList()))

    // ---------- 1. title details for titles TVmaze/TMDB didn't know ----------

    private val GENRES = listOf("drama", "period drama", "comedy", "sitcom", "reality", "competition", "quiz/game show",
        "property/building/renovation", "lifestyle", "cooking", "documentary", "nature", "history", "sci-fi", "fantasy", "crime",
        "thriller", "horror", "action", "romance", "family", "kids", "animation", "sport", "news/current affairs", "talk show",
        "music", "religion", "shopping", "soap", "other")

    fun titleDetails(maxTitles: Int = 240) {
        val now = T.now()
        data class T2(val tk: String, val title: String, val hint: String)
        val todo = mutableListOf<T2>(); val seen = mutableSetOf<String>()
        Engine.db.readableDatabase.rawQuery("""SELECT p.title, p.descr, p.genre, p.orig_title, c.name FROM programmes p
                JOIN channels c ON c.guide_key=p.guide_key WHERE c.bucket='main' AND p.stop>? AND p.start<? GROUP BY p.title""",
            arrayOf(now.toString(), (now + 86400).toString())).use { c ->
            val known = Engine.db.keys("SELECT title_key FROM title_info")
            while (c.moveToNext() && todo.size < maxTitles) {
                val t = c.getString(0) ?: continue; val tk = Names.titleKey(t)
                if (tk.isEmpty() || tk in known || !seen.add(tk)) continue
                todo += T2(tk, t, "${c.getString(3) ?: ""} | ${c.getString(4)} | ${c.getString(2) ?: ""} | ${(c.getString(1) ?: "").take(140)}")
            }
        }
        if (todo.isEmpty()) return
        Engine.note("AI: describing ${todo.size} new titles")
        val schema = obj("type" to "object", "additionalProperties" to false, "required" to JSONArray(listOf("titles")),
            "properties" to obj("titles" to obj("type" to "array", "items" to obj("type" to "object", "additionalProperties" to false,
                "required" to JSONArray(listOf("id", "kind", "first_year", "genres", "christmas", "quality")),
                "properties" to obj("id" to obj("type" to "integer"), "kind" to enumOf("movie", "series", "sport", "news", "other"),
                    "first_year" to obj("type" to "integer", "description" to "Year first released/aired; 0 if unknown"),
                    "genres" to obj("type" to "array", "items" to enumOf(*GENRES.toTypedArray())),
                    "christmas" to obj("type" to "boolean"),
                    "quality" to obj("type" to "integer", "description" to "1-5 how well regarded; 0 if unknown"))))))
        for (chunk in todo.chunked(120)) {
            val listing = chunk.mapIndexed { i, t -> "$i. ${t.title}  [${t.hint}]" }.joinToString("\n")
            val prompt = "These are TV programme titles from tonight's and tomorrow's TV guides (UK, US, Canada, Australia, NZ, Ireland, " +
                "Lithuania). Each line has an id, the title, then hints in brackets: original title, channel, genre, start of description.\n" +
                "For each, say from your own knowledge: movie, series, sport, news or other; the year it was first released or first aired " +
                "(for a long-running series, its first season); its genres; whether it is a Christmas title; and how well regarded it is, 1-5. " +
                "Use 0 when you don't know. Don't guess a year for something you don't recognise.\n\n$listing"
            val res = Ai.structured(prompt, schema) ?: break
            val arr = res.optJSONArray("titles") ?: break
            val w = Engine.db.writableDatabase
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i); val t = chunk.getOrNull(o.optInt("id", -1)) ?: continue
                w.insertWithOnConflict("title_info", null, ContentValues().apply {
                    put("title_key", t.tk); put("title", t.title); put("kind", o.optString("kind")); put("first_year", o.optInt("first_year"))
                    put("genres", o.optJSONArray("genres")?.strings()?.joinToString(",") ?: ""); put("christmas", if (o.optBoolean("christmas")) 1 else 0)
                    put("quality", o.optInt("quality")); put("updated", T.now())
                }, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
    }

    // ---------- 2. weekly highlights from TV magazines ----------

    fun weeklyScan() {
        val prof = Files.mainProfile()
        val teams = prof.optJSONObject("sports_teams")?.keys()?.asSequence()?.toList() ?: emptyList()
        val today = LocalDate.now(T.LT); val end = today.plusDays(7)
        val sportsLine = "for these sports and teams: ${teams.joinToString(", ").ifEmpty { "none" }}"
        val prompt = if (BuildConfig.PRODUCT) {
            // the product edition: whichever countries the household chose in setup
            val countries = prof.strList("countries").map { java.util.Locale("", it).displayCountry.ifBlank { it } }.ifEmpty { listOf("their country") }
            "You help a household decide what to watch. They watch TV from: ${countries.joinToString(", ")}. Their time zone is ${T.LT.id}.\n" +
            "Look through TV magazines and listings for $today to $end and find:\n" +
            "1. Premieres and first-run episodes worth knowing about: new series, returning series, finales, big one-off dramas or documentaries. Not repeats.\n" +
            "2. National favourites airing this week: the shows a lot of people in those countries will be talking about.\n" +
            "3. Every live match, event and highlights programme this week $sportsLine. Give the broadcaster and the start time.\n" +
            "Good sources include each country's main TV listings magazines and websites, broadcasters' schedules, and the clubs', " +
            "leagues' and sports' fixture pages. Search the web to find the current pages.\n"
        } else "You help a household in Lithuania decide what to watch. They watch British, Irish, American, Canadian, " +
            "Australian/New Zealand and Lithuanian TV.\nLook through TV magazines and listings for $today to $end and find:\n" +
            "1. Premieres and first-run episodes worth knowing about: new series, returning series, finales, big one-off dramas or documentaries. Not repeats.\n" +
            "2. National favourites airing this week: the shows a lot of the UK or Lithuania will be talking about (for example I'm a Celebrity, " +
            "Strictly Come Dancing, The Great British Bake Off, Gogglebox, The Block, big Lithuanian entertainment shows).\n" +
            "3. Every live match, event and highlights programme this week $sportsLine. Give the UK broadcaster and the start time.\n" +
            "Good sources include Radio Times, TV Times / What's on TV, The Guardian's TV guide, Digital Spy, the clubs', leagues' and sports' fixture pages, " +
            "tv3.lt and lrt.lt. Search the web to find the current pages.\n"
        val promptEnd =
            "The household's favourites, for context: ${prof.strList("favourite_titles").joinToString(", ")}; " +
            "top priority: ${prof.optJSONObject("priority_titles")?.keys()?.asSequence()?.joinToString(", ") ?: ""}.\n" +
            "Only include items you found on a page; never guess. Use the title as it appears in TV listings. Keep the list to the 40 most useful items. " +
            "When done, call submit_highlights once."
        val item = obj("type" to "object", "additionalProperties" to false,
            "required" to JSONArray(listOf("title", "kind", "channel", "country", "date", "time", "tz", "why")),
            "properties" to obj("title" to str("Programme title as it appears in TV listings"),
                "kind" to enumOf("premiere", "first_run", "national_favourite", "sport"), "channel" to str("Broadcaster/channel"),
                "country" to enumOf("UK", "IE", "US", "CA", "AU", "NZ", "LT", "other"), "date" to str("YYYY-MM-DD, or empty"),
                "time" to str("HH:MM 24h start time, or empty"), "tz" to enumOf("UK", "LT", "local", "UTC", "unknown"),
                "why" to str("Short reason, e.g. 'series final', 'Arsenal v Chelsea, live'")))
        val schema = obj("type" to "object", "required" to JSONArray(listOf("items", "note")),
            "properties" to obj("items" to obj("type" to "array", "items" to item), "note" to str()))
        Engine.note("AI: reading this week's TV magazines")
        val res = Ai.research(prompt + promptEnd, "submit_highlights", "Submit this week's highlights. Call exactly once, at the end.", schema,
            searches = 10, fetches = 8) ?: return
        val weekOf = T.now(); val w = Engine.db.writableDatabase
        val items = res.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i); val tk = Names.titleKey(o.optString("title")); if (tk.isEmpty()) continue
            val zone = when (o.optString("tz")) { "UK" -> ZoneId.of("Europe/London"); "LT" -> ZoneId.of("Europe/Vilnius"); "local" -> T.LT; "UTC" -> ZoneId.of("UTC"); else -> null }
            val start = runCatching { LocalDateTime.parse("${o.getString("date")}T${o.getString("time")}").atZone(zone!!).toEpochSecond() }.getOrDefault(0L)
            w.insertWithOnConflict("priorities", null, ContentValues().apply {
                put("title_key", tk); put("title", o.optString("title")); put("kind", o.optString("kind")); put("channel", o.optString("channel"))
                put("country", o.optString("country")); put("start", start); put("why", o.optString("why")); put("week_of", weekOf)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        Engine.db.setMeta("weekly_scan", weekOf.toString())
        Engine.say("Weekly highlights: ${items.length()} found.")
    }

    // ---------- 3. Lithuanian channels still missing guide data after tv3.lt ----------

    fun ltFill() {
        val lt = LtGuide(Engine.db) { Engine.note(it) }
        val today = LocalDate.now(T.LT)
        for ((gk, name) in lt.gaps()) {
            val cacheKey = "ai_lt_${Names.channelKey(name)}_$today"
            if (Engine.db.meta(cacheKey) != null) continue
            val nowHm = T.localHm()
            val prompt = "Find today's TV schedule for the channel \"$name\" as broadcast in Lithuania.\n" +
                "Today is $today and it is $nowHm Lithuanian time. I need everything from now until ${today.plusDays(1)} 06:00.\n" +
                "The channel name comes from an IPTV provider's list, so it may be abbreviated or slightly off; work out which real channel it is. " +
                "Useful places to look (fetch them directly if helpful):\n" +
                "- https://www.tv3.lt/programos/lietuviski-kanalai?d=$today\n- https://www.tv3.lt/programos/filmu-kanalai?d=$today\n" +
                "- the channel's own website, or another Lithuanian or Baltic TV guide you find by searching.\n" +
                "Give times in Lithuanian local time. Only include listings you actually found on a page; never invent a schedule. " +
                "When you are done, call submit_schedule once with the result."
            val prog = obj("type" to "object", "additionalProperties" to false,
                "required" to JSONArray(listOf("date", "start", "title", "genre", "description")),
                "properties" to obj("date" to str("YYYY-MM-DD, Lithuanian local date"), "start" to str("HH:MM, Lithuanian local time"),
                    "title" to str(), "genre" to str("Short genre in English, or empty"), "description" to str("One sentence, or empty")))
            val schema = obj("type" to "object", "required" to JSONArray(listOf("found", "source_url", "programmes", "note")),
                "properties" to obj("found" to obj("type" to "boolean"), "source_url" to str(),
                    "programmes" to obj("type" to "array", "items" to prog), "note" to str()))
            Engine.note("AI: finding the schedule for $name")
            val res = Ai.research(prompt, "submit_schedule", "Submit the TV schedule you found. Call exactly once, at the end.", schema) ?: continue
            Engine.db.setMeta(cacheKey, "done")
            val arr = res.optJSONArray("programmes") ?: continue
            val progs = (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                runCatching { LocalDateTime.parse("${o.getString("date")}T${o.getString("start")}").atZone(T.LT).toEpochSecond() }.getOrNull()
                    ?.let { LtGuide.P(it, it + 3600, o.optString("title"), o.optString("description"), o.optString("genre"), "", "", "") }
            }.sortedBy { it.start }.toMutableList()
            for (i in 0 until progs.size - 1) progs[i].stop = progs[i + 1].start
            lt.merge(gk, progs.filter { it.stop > it.start }, "ai")
            Engine.note("AI filled $name: ${progs.size} programmes")
        }
    }
}
