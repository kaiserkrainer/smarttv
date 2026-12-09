package tv.smartchannel

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.util.regex.Pattern
import kotlin.random.Random

data class Candidate(
    val score: Double, val why: List<String>, val title: String, val titleKey: String, val genre: String,
    val descr: String, val channel: String, val streamId: Long, val guideKey: String, val start: Long, val stop: Long,
    val region: String, val team: String,
    val origKey: String = "",   // the original-language title (Lithuanian guides give it): "Vienas namuose" -> "home alone"
)

/** Rule-based picker: a straight port of picker.py so the box behaves exactly like the PC version. */
object Picker {
    private const val I = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    private fun rx(s: String) = Pattern.compile(s, I)
    private val KIDS_CHANNEL = rx("kids|cbeebies|cbbc|nick|cartoon|disney ?jr|junior|boomerang|baby|pbs kids|treehouse|kidzone|duo ?[36]|vaikams|cocomelon")
    private val NEWS_TITLE = rx("\\bnews|žinios|panorama|\\bweather\\b|\\borai\\b|\\bbriefing\\b|newsnight|newsday|\\bheadlines\\b|labas rytas|" +
        "\\bthe briefing\\b|good morning (britain|america)|\\btoday\\b$|\\bbreakfast\\b|politics|question time|\\bdienos tema\\b|\\bkas vyksta\\b")
    private val NEWS_CHANNEL = rx("news|cnn|msnbc|cnbc|bloomberg|euronews|al ?jazeera|gb news|talk ?tv|parliament|c-span|sky news|newsmax|\\bcpac\\b|weather")
    private val CLASSIC_CHANNEL = rx("\\bgold\\b|talking pictures|antenna tv|\\bmetv\\b|\\bcozi\\b|decades|\\bh&i\\b|forces|retro|classic|rewind|that'?s tv|grit|\\bstart tv\\b|catchy comedy|\\bdrama\\b uk")
    private val MOVIE_CHANNEL = rx("movie|cinema|film|kino|tv1000|hallmark|\\bamc\\b|\\btcm\\b|\\btmc\\b|\\bmgm\\b|lifetime movies|\\bhbo\\b|showtime|starz|cinemax|sony movies|great! movies|\\bepix\\b")
    private val KNOWN_OLD = setOf("dad s army", "minder", "only fools and horses", "airwolf", "maude", "m a s h", "columbo",
        "the a team", "knight rider", "cheers", "the jeffersons", "all in the family", "sanford and son", "happy days", "bonanza",
        "gunsmoke", "the brady bunch", "i love lucy", "the waltons", "adam 12", "hart to hart", "rising damp", "porridge",
        "steptoe and son", "are you being served", "last of the summer wine", "the good life", "open all hours", "allo allo",
        "on the buses", "the professionals", "the sweeney", "bergerac", "juliet bravo", "the golden girls", "taxi",
        "three s company", "little house on the prairie", "the dukes of hazzard", "quincy m e", "murder she wrote", "the love boat",
        "alfred hitchcock presents", "bewitched", "i dream of jeannie", "gilligan s island", "the andy griffith show",
        "leave it to beaver", "the rockford files", "kojak", "the streets of san francisco")
    private val FIRST_RUN = rx("\\bnew series\\b|\\bnew episode\\b|\\bseries premiere\\b|\\bseason premiere\\b|\\bpremiere\\b|\\bbrand new\\b|^new:|\\bnaujas sezonas\\b|\\bpremjera\\b|\\bnauja serija\\b")
    private val CHRISTMAS = rx("christmas|xmas|\\bsanta\\b(?! (barbara|maria|monica|clara|ana|fe|cruz|rosa|anita))|holiday movie|kalėd|grinch|\\belf\\b|home alone|nutcracker|\\bnoel\\b|mistletoe|snowman|jingle|scrooge|polar express|kalėdinis")
    private val LIVE = rx("\\blive\\b|\\btiesiogiai\\b|\\btiesioginė\\b")
    private val EVENT_DONE = rx("^\\s*(end|ended|next)\\b|\\|\\s*(end|ended|next)\\s*\\|")
    // a kids profile (Profiles.kt): children's programmes only
    private val KIDS_GENRE = rx("child|kids|\\bfamily\\b|pre-?school|cartoon|vaik")
    private val NOT_FOR_KIDS = rx("18\\+|\\bxxx\\b|\\badults? only\\b|\\bfor adults\\b|\\berotic|\\bplayboy\\b|\\bporn|\\buncensored\\b|\\bafter dark\\b")
    private val GROWN_UP_GENRES = setOf("horror", "thriller", "crime", "news/current affairs", "sport", "talk show", "shopping", "religion", "soap")
    // grown-up cartoons, which kids' channels can carry late at night
    private val ADULT_CARTOON = rx("^(family guy|american dad|south park|rick and morty|robot chicken|archer|bojack|beavis|aqua teen|" +
        "squidbillies|metalocalypse|the venture bros|venture bros|harley quinn|big mouth|f is for family|solar opposites|the boondocks|" +
        "smiling friends|the cleveland show|mr pickles|momma named me sheriff|hazbin hotel|helluva boss|krapopolis|digman|praise petey)\\b")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private fun Pattern.hit(s: String) = matcher(s).find()

    /** Same show: exact match, or the title starts with the favourite ("I'm a Celebrity... Get Me Out"). */
    fun contains(title: String, fav: String) = title.isNotEmpty() && fav.isNotEmpty() && (title == fav || title.startsWith("$fav "))

    private fun kidsTime(prof: JSONObject, at: Long): Boolean {
        val kw = prof.optJSONObject("kids_windows")
        val arr = kw?.optJSONArray(if (T.localDow(at) >= 6) "weekend" else "weekday")
        val hm = T.localHm(at)
        if (arr == null) return hm >= "07:00" && hm < "19:30"
        return (0 until arr.length()).any { val w = arr.getJSONArray(it); hm >= w.getString(0) && hm < w.getString(1) }
    }

    private fun inSeason(prof: JSONObject, name: String, at: Long): Boolean {
        val w = prof.optJSONObject("seasons")?.optJSONArray(name) ?: return false
        val md = T.localMd(at); val a = w.getString(0); val b = w.getString(1)
        return if (a <= b) md in a..b else (md >= a || md <= b)
    }

    /**
     * A match stream named with a date: today's counts; yesterday's only before 08:00 (an evening game in the US can still
     * be on here then); tomorrow's only from 16:00 (a game dated in a time zone ahead of ours). Any other day is over or
     * hasn't started.
     */
    private fun dateOk(d: LocalDate, today: LocalDate, at: Long): Boolean {
        val hour = Instant.ofEpochSecond(at).atZone(T.LT).hour
        return when (d.toEpochDay() - today.toEpochDay()) {
            0L -> true
            -1L -> hour < 8
            1L -> hour >= 16
            else -> false
        }
    }

    private fun eventIsToday(name: String, at: Long): Boolean {
        val today = Instant.ofEpochSecond(at).atZone(T.LT).toLocalDate()
        Regex("(20\\d\\d)-(\\d\\d)-(\\d\\d)").find(name)?.let {
            val d = runCatching { LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }.getOrNull() ?: return false
            return dateOk(d, today, at)
        }
        val m = Regex("\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?\\s+(\\d{1,2})\\b", RegexOption.IGNORE_CASE).find(name)
            ?: Regex("\\b(\\d{1,2})\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\b", RegexOption.IGNORE_CASE).find(name)
        if (m != null) {
            val (a, b) = m.groupValues[1] to m.groupValues[2]
            val (mon, day) = if (a[0].isDigit()) MONTHS.indexOf(b.take(3).lowercase()) + 1 to a.toInt() else MONTHS.indexOf(a.take(3).lowercase()) + 1 to b.toInt()
            val d = runCatching { LocalDate.of(today.year, mon, day) }.getOrNull() ?: return false
            return dateOk(d, today, at)
        }
        return true
    }

    /** One prepared pattern per sport or team you follow (built once per ranking, not once per channel). */
    private fun teamPatterns(teams: Map<String, List<String>>): List<Pair<String, Regex>> = teams.map { (team, aliases) ->
        team to Regex("\\b(" + (listOf(team) + aliases).joinToString("|") { Regex.escape(it.lowercase()) } + ")\\b") }

    private fun teamHit(text: String, pats: List<Pair<String, Regex>>): String = pats.firstOrNull { it.second.containsMatchIn(text) }?.first ?: ""

    /** True when two title keys name the same show (exactly, or one contains the other as whole words). */
    fun sameShow(a: String, b: String) = a.isNotEmpty() && b.isNotEmpty() && (a == b || contains(a, b) || contains(b, a))

    private class Res(var score: Double, val why: MutableList<String>, val tk: String, val region: String, val team: String, val otk: String = "")

    /**
     * Whether a programme suits a kids profile: a kids' title or favourite of that profile, a programme described as for
     * children or families, or anything on a children's channel that isn't known to be something else. Never news,
     * sport, horror, thrillers, crime, grown-up cartoons or adult channels, whatever the channel.
     */
    private fun forKids(title: String, tk: String, otk: String, genre: String, name: String, category: String,
                        bucket: String, genres: Set<String>?, kids: List<String>, favs: List<String>, prio: Set<String>): Boolean {
        if (bucket == "foreign_sport" || bucket == "event") return false
        if (NOT_FOR_KIDS.hit("$name $category $title") || ADULT_CARTOON.hit(tk) || (otk.isNotEmpty() && ADULT_CARTOON.hit(otk))) return false
        if (NEWS_TITLE.hit(title) || NEWS_CHANNEL.hit(name)) return false
        val g = genres ?: emptySet()
        if (g.any { it in GROWN_UP_GENRES }) return false
        val named = (kids + favs + prio).any { contains(tk, it) || (otk.isNotEmpty() && contains(otk, it)) }
        if (named) return true
        val kidsByInfo = "kids" in g || "family" in g
        if (kidsByInfo || KIDS_GENRE.hit(genre)) return true
        // a children's channel: fine unless what's on is known to be something else (late-night grown-up blocks)
        return KIDS_CHANNEL.hit("$name $category") && (g.isEmpty() || "animation" in g)
    }

    /**
     * Everything worth playing at [at] (default now), best first. With [boundary], [at] is when the programme on now ends,
     * and "just starting" means starting as it ends (within 2 minutes before, 5 after), so the pick lines up with it.
     * With [window], it's programmes starting in that time instead (for "Coming up"), each judged at its own start.
     */
    fun candidates(db: Db, excludeTitles: Set<String> = emptySet(), excludeKeys: Set<String> = emptySet(),
                   rng: Random = Random.Default, at: Long? = null, boundary: Boolean = false, window: LongRange? = null): List<Candidate> {
        val prof = Files.profile()
        val realNow = T.now()
        val now = at ?: realNow
        val future = (at != null && at > realNow + 300) || window != null
        val kidsOnly = Profiles.isKids()               // a kids profile: children's programmes only, at any hour
        val kidsOk = kidsOnly || kidsTime(prof, now)
        val xmas = inSeason(prof, "christmas", now)
        val minLeft = prof.optInt("min_minutes_left", 10) * 60L
        val minYear = prof.optInt("min_year", 0)
        val avoidNews = prof.optBoolean("avoid_news", false)
        val movieMinQ = prof.optJSONObject("movies")?.optInt("min_quality", 4) ?: 4

        val prio = prof.optJSONObject("priority_titles")?.let { o -> o.keys().asSequence().associate { Names.titleKey(it) to o.getString(it) } } ?: emptyMap()
        val favs = prof.strList("favourite_titles").map(Names::titleKey)
        val kids = prof.strList("kids_titles").map(Names::titleKey)
        val likedGenres = prof.strList("liked_genres").toSet()
        val likesW = prof.strList("like_words").map { it.lowercase() }
        val dislikesW = prof.strList("dislike_words").map { it.lowercase() }
        val sportsW = prof.strList("sports").map { it.lowercase() }
        val teams = prof.optJSONObject("sports_teams")?.let { o -> o.keys().asSequence().associateWith { o.getJSONArray(it).strings() } } ?: emptyMap()
        val teamPats = teamPatterns(teams)
        val regionW = prof.optJSONObject("region_weight")?.let { o -> o.keys().asSequence().associate { it.uppercase() to o.getDouble(it) } } ?: emptyMap()

        val r = db.readableDatabase
        val pf = Profiles.activeId()
        val bans = db.keys("SELECT title_key FROM bans WHERE profile=?", pf)
        val learned = Learner.model(db)                   // habits learned from watching (by kind of show and time of week)
        // channels the player has heard carrying an English soundtrack (foreign sports feeds often have one)
        val englishAudio = HashSet<Long>()
        r.rawQuery("SELECT stream_id FROM channel_audio WHERE ',' || langs || ',' LIKE '%,en,%' OR ',' || langs || ',' LIKE '%,eng,%'", null).use {
            while (it.moveToNext()) englishAudio += it.getLong(0)
        }
        val liked = db.keys("SELECT title_key FROM likes WHERE profile=?", pf)
        val rejected = mutableMapOf<String, Int>()
        r.rawQuery("SELECT title_key, COUNT(*) FROM history WHERE profile=? AND outcome='next' AND started>? GROUP BY title_key", arrayOf(pf, (now - 7 * 86400).toString())).use {
            while (it.moveToNext()) rejected[it.getString(0)] = it.getInt(1)
        }
        val watched = db.keys("SELECT title_key FROM history WHERE profile=? AND outcome IN ('watched','like','stopped') AND ended - started >= 1200", pf)
        data class Prio(val tk: String, val kind: String, val why: String)
        val priorities = mutableListOf<Prio>()
        r.rawQuery("SELECT title_key, kind, why FROM priorities WHERE week_of >= ?", arrayOf((now - 8 * 86400).toString())).use {
            while (it.moveToNext()) priorities += Prio(it.getString(0), it.getString(1), it.getString(2) ?: "")
        }
        val airs = HashMap<String, Pair<Long, Long>>()   // TVmaze: when the latest / next episode airs
        r.rawQuery("SELECT title_key, prev_air, next_air FROM show_info WHERE found=1", null).use {
            while (it.moveToNext()) airs[it.getString(0)] = it.getLong(1) to it.getLong(2)
        }
        data class Info(val kind: String, val year: Int, val genres: Set<String>, val christmas: Boolean, val quality: Int)
        val info = mutableMapOf<String, Info>()
        r.rawQuery("SELECT title_key, kind, first_year, genres, christmas, quality FROM title_info", null).use {
            while (it.moveToNext()) info[it.getString(0)] = Info(it.getString(1) ?: "", it.getInt(2), (it.getString(3) ?: "").split(",").filter { g -> g.isNotEmpty() }.toSet(), it.getInt(4) == 1, it.getInt(5))
        }

        fun scoreItem(title: String, descr: String, genre: String, orig: String, category: String, name: String, bucket: String,
                      source: String, start: Long?, stop: Long?, extraWhy: List<String> = emptyList(), streamId: Long = 0L): Res? {
            val tk = Names.titleKey(title); val otk = Names.titleKey(orig)
            val text = listOf(title, descr, genre, orig, category, name).joinToString(" ").lowercase()
            val ti = info[tk] ?: (if (otk.isNotEmpty()) info[otk] else null)
            val tiGenres = ti?.genres ?: emptySet()
            val team = teamHit(text, teamPats)     // a sport or team you follow ("Arsenal", "snooker", "darts")
            if (team.isNotEmpty() && "team:${team.lowercase()}" in excludeTitles) return null
            if (bucket == "foreign_sport" && team.isEmpty() && sportsW.none { it in text }) return null
            // only a sport named in the title gets past the news filter: sports-news descriptions mention every sport going
            val teamInTitle = team.isNotEmpty() && teamHit("$title $orig".lowercase(), teamPats).isNotEmpty()
            if (avoidNews && !teamInTitle && (NEWS_TITLE.hit(title) || NEWS_CHANNEL.hit(name) || ti?.kind == "news" || "news/current affairs" in tiGenres)) return null
            if (kidsOnly && !forKids(title, tk, otk, genre, name, category, bucket, ti?.genres, kids, favs, prio.keys)) return null
            val isMovie = ti?.kind == "movie" || (ti == null && MOVIE_CHANNEL.hit("$name $category"))
            val year = ti?.year ?: 0
            if (minYear > 0 && !isMovie && year > 0 && year < minYear) return null
            if (minYear > 0 && !isMovie && (tk in KNOWN_OLD || KNOWN_OLD.any { contains(tk, it) })) return null

            var score = 0.0; val why = extraWhy.toMutableList()
            val region = Names.prefix(name)
            score += 2 * (regionW[region] ?: 0.2)
            if (team.isNotEmpty()) {
                score += 15; why += "$team!"
                if (LIVE.hit(text)) { score += 3; why += "live" }
            } else if (sportsW.any { it in text }) { score += 3; why += "your sport" }
            if (bucket == "foreign_sport") {
                if (streamId in englishAudio) why += "English commentary" else { score -= 3; why += "foreign commentary" }
            }
            prio.entries.firstOrNull { contains(tk, it.key) || (otk.isNotEmpty() && contains(otk, it.key)) }?.let { score += 12; why += it.value }
            priorities.firstOrNull { contains(tk, it.tk) || contains(it.tk, tk) || (otk.isNotEmpty() && contains(otk, it.tk)) }?.let {
                score += when (it.kind) { "sport" -> 8.0; "national_favourite" -> 5.0; "premiere", "first_run" -> 4.0; else -> 3.0 }
                why += if (it.why.isNotEmpty()) "this week: ${it.why.take(60)}" else "this week's ${it.kind.replace('_', ' ')}"
            }
            if (favs.any { contains(tk, it) || contains(otk, it) }) { score += 6; why += "a favourite" }
            val isKidsShow = kids.any { contains(tk, it) || contains(otk, it) }
            val isKids = isKidsShow || KIDS_CHANNEL.hit("$name $category") || "kids" in tiGenres
            val kidsHere = if (window != null && start != null) kidsOnly || kidsTime(prof, start) else kidsOk
            if (isKidsShow && kidsHere) { score += 4; why += "kids' favourite" } else if (isKids && !kidsHere) score -= 6
            if (tk in liked) { score += 5; why += "you liked it" }
            if (tk in watched) { score += 3; why += "you watched it before" }
            rejected[tk]?.let { score -= minOf(8, 4 * it); why += "skipped ${it}x this week" }
            val gHits = (likedGenres intersect tiGenres).sorted()
            val wHits = likesW.filter { it in text }
            if (gHits.isNotEmpty()) { score += minOf(4.0, 2.0 * gHits.size); why += gHits.take(2).joinToString(", ") }
            else if (wHits.isNotEmpty()) { score += minOf(4.0, 1.5 * wHits.size); why += "matches: " + wHits.take(3).joinToString(", ") }
            if (dislikesW.any { it in text } || tiGenres.any { it == "shopping" || it == "religion" }) { score -= 6; why += "disliked type" }
            if (ti == null && CLASSIC_CHANNEL.hit(name)) score -= 4
            val firstRun = FIRST_RUN.hit("$title $descr") || (start != null && airs[tk]?.let { (pa, na) ->
                (pa > 0 && kotlin.math.abs(pa - start) < 3 * 3600) || (na > 0 && kotlin.math.abs(na - start) < 3 * 3600) } == true)
            if (firstRun) { score += 3; why += "new episode" }
            val isXmas = ti?.christmas == true || CHRISTMAS.hit("$title $orig" + if (start == null) " $name" else "")
            if (xmas && isXmas) { score += 5; why += "Christmas season" }
            if (isMovie) {
                val q = ti?.quality ?: 0
                if (q >= movieMinQ) { score += 4; why += "well-regarded film ($q/5)" } else if (!(xmas && isXmas)) score -= 2
            }
            if (start != null && stop != null && stop > start && window == null) {
                val minsIn = (now - start) / 60.0
                val frac = ((now - start).toDouble() / (stop - start)).coerceIn(0.0, 1.0)
                if (minsIn in -5.0..(if (boundary) 2.0 else 10.0)) { score += 2; why += "just starting" }
                else if (isMovie && frac > 0.2) score -= 5
                else if (frac > 0.5 && team.isEmpty()) score -= 2
            }
            Learner.score(learned, tk, name, if (window != null && start != null) start else now).let { v ->
                if (v.points != 0.0) { score += v.points; v.why?.let { why += it } }
            }
            if (source.isNotEmpty() && source != "provider") why += "guide from $source"
            score += rng.nextDouble(-0.75, 0.75)
            return Res(score, why, tk, region, team, otk)
        }

        val out = mutableListOf<Candidate>()
        val showExcl = excludeTitles.filterNot { it.startsWith("team:") }.toSet() + bans
        fun add(res: Res, title: String, genre: String, descr: String, channel: String, streamId: Long, guideKey: String, start: Long, stop: Long) {
            if (res.tk.isEmpty() || guideKey in excludeKeys) return
            // a show counts as the same under its own title or its original-language one (a film dubbed on another channel)
            if (showExcl.any { sameShow(res.tk, it) || (res.otk.isNotEmpty() && sameShow(res.otk, it)) }) return
            out += Candidate(Math.round(res.score * 100) / 100.0, res.why, title, res.tk, genre, descr, channel, streamId, guideKey, start, stop, res.region, res.team, res.otk)
        }

        // 1. channels with a guide
        val best = linkedMapOf<String, Array<Any?>>()
        r.rawQuery("""SELECT p.guide_key, p.start, p.stop, p.title, p.descr, p.genre, p.orig_title, p.source,
                             c.stream_id, c.name, c.category, c.bucket
                      FROM programmes p JOIN channels c ON c.guide_key = p.guide_key
                      WHERE c.bucket IN ('main','foreign_sport') AND """ +
                      (if (window == null) "p.start <= ? AND p.stop > ?" else "p.start >= ? AND p.start <= ? AND p.stop - p.start >= 600") + " ORDER BY c.quality",
            if (window == null) arrayOf((now + 300).toString(), (now + minLeft).toString()) else arrayOf(window.first.toString(), window.last.toString())).use { c ->
            while (c.moveToNext()) {
                // one row per channel's programme (several copies of a channel share its guide); coming up, a channel has several
                val gk = c.getString(0) + if (window != null) " #" + c.getLong(1) else ""
                if (gk !in best) best[gk] = arrayOf(c.getLong(1), c.getLong(2), c.getString(3) ?: "", c.getString(4) ?: "", c.getString(5) ?: "",
                    c.getString(6) ?: "", c.getString(7) ?: "", c.getLong(8), c.getString(9) ?: "", c.getString(10) ?: "", c.getString(11) ?: "")
            }
        }
        for ((gk, v) in best) {
            val st = v[0] as Long; val sp = v[1] as Long
            val res = scoreItem(v[2] as String, v[3] as String, v[4] as String, v[5] as String, v[9] as String, v[8] as String,
                v[10] as String, v[6] as String, st, sp, streamId = v[7] as Long) ?: continue
            add(res, v[2] as String, v[4] as String, v[3] as String, v[8] as String, v[7] as Long, gk.substringBefore(" #"), st, sp)
        }

        // 2. match/PPV/event slots naming one of your sports or teams
        if (teams.isNotEmpty() && !future && !kidsOnly) {
            val aliases = teams.flatMap { (t, a) -> listOf(t) + a }.map { it.lowercase() }
            val where = aliases.joinToString(" OR ") { "lower(name) LIKE ? OR lower(category) LIKE ?" }
            val args = aliases.flatMap { listOf("%$it%", "%$it%") }.toTypedArray()
            r.rawQuery("SELECT stream_id, name, category, lang FROM channels WHERE bucket='event' AND ($where)", args).use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: ""; val cat = c.getString(2) ?: ""; val lang = c.getString(3) ?: ""
                    if (EVENT_DONE.hit(name) || teamHit("$name $cat".lowercase(), teamPats).isEmpty() || !eventIsToday(name, now)) continue
                    val res = scoreItem(name, "", "", "", cat, name, "event", "", null, null,
                        listOf("match stream" + if (Pool.isHome(lang)) "" else ", foreign")) ?: continue
                    res.score -= (if (!Pool.isHome(lang)) 3 else 0) + (if (LIVE.hit(name)) 0 else 6)
                    add(res, name, "sport", "", cat, c.getLong(0), "ev:${c.getLong(0)}", now, now + 7200)
                }
            }
        }

        // 3. 24/7 / no-guide channels whose name matches a priority, a favourite, or Christmas in season
        //    (filtered in SQL on a precomputed name key, so this doesn't touch thousands of rows in Kotlin)
        if (!future) {
            val wanted = (prio.keys + favs + (if (kidsOnly) kids else emptyList())).filter { it.isNotEmpty() }
            val clauses = mutableListOf<String>(); val args = mutableListOf<String>()
            for (w in wanted) { clauses += "name_key = ? OR name_key LIKE ?"; args += w; args += "$w %" }
            if (xmas) clauses += "lower(name) LIKE '%christmas%' OR lower(name) LIKE '%xmas%' OR lower(name) LIKE '%santa%' OR lower(name) LIKE '%grinch%'"
            if (clauses.isNotEmpty()) r.rawQuery("SELECT stream_id, name, category, name_key FROM channels WHERE bucket IN ('loop247','main_noguide') AND (" +
                    clauses.joinToString(" OR ") + ")", args.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: ""; val cat = c.getString(2) ?: ""; val nk = c.getString(3) ?: ""
                    if (wanted.none { contains(nk, it) } && !(xmas && CHRISTMAS.hit(name))) continue
                    val res = scoreItem(name, "", "", "", cat, name, "loop", "", null, null, listOf("24/7 channel")) ?: continue
                    res.score -= 4
                    add(res, name, "", "", cat.ifEmpty { name }, c.getLong(0), "loop:${c.getLong(0)}", now, now + 7200)
                }
            }
        }

        val seen = mutableSetOf<String>()
        // one entry per show: the same film in English and dubbed (or on several channels) keeps only its best copy
        return out.sortedByDescending { it.score }.filter { seen.add(if (it.team.isNotEmpty()) "team:${it.team}" else it.origKey.ifEmpty { it.titleKey }) }
    }
}
