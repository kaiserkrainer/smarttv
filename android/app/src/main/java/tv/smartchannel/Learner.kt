package tv.smartchannel

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * Learns the household's habits from what it actually watches, so nobody has to set them.
 *
 * Every play is a vote about the kind of show it was (its genres, film or series, sport, Christmas),
 * at that time of the week (weekday or weekend; morning, afternoon, evening, late evening or night):
 *   for:     watched 15 minutes or more (longer counts a bit more), chosen by hand and watched a while, liked
 *   against: skipped (a skip within 10 seconds counts less: that's usually hopping through), never again (counts double)
 * Votes fade with a three-week half-life, so it follows changing habits.
 *
 * For each kind of show it compares how often it's kept at that time with how often anything is kept at that time.
 * Thin evidence is shrunk towards the show type's overall record, and that towards "no opinion", so a couple of
 * skips don't swing anything. The result is at most ±3 points: enough to sort the ordinary picks, never enough to beat
 * the household's own rules (a team or sport you follow +15, top priority +12, favourites +6, liked genres up to +4).
 */
object Learner {
    private const val HALF_LIFE = 21 * 86400.0
    private const val K = 6.0                // pseudo-votes: how much evidence a pattern needs before it counts
    private const val ROOT_K = 4.0
    private const val MAX_POINTS = 3.0
    private const val MIN_VOTES = 5
    private val XMAS = Regex("christmas|xmas|santa|noel|grinch|kalėd", RegexOption.IGNORE_CASE)
    private val FILM_CHANNEL = Regex("cinema|movie|film|hbo|\\bfx\\b|\\bamc\\b", RegexOption.IGNORE_CASE)
    private val ORDER = listOf("weekday morning", "weekday afternoon", "weekday evening", "weekday late", "weekday night",
        "weekend morning", "weekend afternoon", "weekend evening", "weekend late", "weekend night")

    class Model(val pos: Map<String, Double>, val neg: Map<String, Double>,
                val labels: Map<String, Pair<String, List<String>>>, val xmas: Set<String>,
                val votes: Int, val built: Long, val lastId: Long, val profile: String = Profiles.MAIN)

    class Verdict(val points: Double, val why: String?)
    private val NONE = Verdict(0.0, null)

    @Volatile private var cached: Model? = null

    /**
     * The current model for whoever is watching (each profile learns only from its own watching); rebuilt (it takes
     * milliseconds) when a play has finished, the profile changed, or every ten minutes.
     */
    fun model(db: Db): Model {
        val pf = Profiles.activeId()
        val lastId = db.readableDatabase.rawQuery("SELECT COALESCE(MAX(id), 0) FROM history WHERE profile=? AND ended IS NOT NULL", arrayOf(pf))
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }
        val m = cached
        if (m != null && m.profile == pf && m.lastId == lastId && T.now() - m.built < 600) return m
        return build(db, lastId, pf).also { cached = it }
    }

    private fun build(db: Db, lastId: Long, pf: String): Model {
        val r = db.readableDatabase
        val labels = HashMap<String, Pair<String, List<String>>>()
        val xmas = HashSet<String>()
        r.rawQuery("SELECT title_key, kind, genres, christmas FROM title_info", null).use {
            while (it.moveToNext()) {
                val tk = it.getString(0) ?: continue
                labels[tk] = (it.getString(1) ?: "") to (it.getString(2) ?: "").split(",").filter { g -> g.isNotBlank() }
                if (it.getInt(3) == 1) xmas += tk
            }
        }
        val pos = HashMap<String, Double>(); val neg = HashMap<String, Double>()
        val now = T.now(); var votes = 0
        r.rawQuery("SELECT started, ended, outcome, title_key, channel, reason FROM history WHERE profile=? AND ended IS NOT NULL AND started > ?",
            arrayOf(pf, (now - 120 * 86400L).toString())).use { c ->
            while (c.moveToNext()) {
                val started = c.getLong(0)
                val v = vote(started, c.getLong(1), c.getString(2) ?: "", c.getString(5) ?: "")
                if (v == 0.0) continue
                votes++
                val w = Math.pow(0.5, (now - started) / HALF_LIFE) * abs(v)
                val s = slot(started)
                val fs = features(c.getString(3) ?: "", c.getString(4) ?: "", labels, xmas)
                val keys = fs + "*where" + (if (fs.any(::isWhat)) setOf("*what") else emptySet())
                val into = if (v > 0) pos else neg
                for (f in keys) for (k in arrayOf("$f|$s", "$f|")) into[k] = (into[k] ?: 0.0) + w
            }
        }
        return Model(pos, neg, labels, xmas, votes, now, lastId, pf)
    }

    private fun vote(started: Long, ended: Long, outcome: String, reason: String): Double {
        val d = min(ended - started, 3 * 3600L)          // a TV left on all night counts as one long watch, no more
        return when (outcome) {
            "never" -> -2.0
            "next" -> if (d < 10) -0.3 else -0.6
            "like" -> 2.0
            "watched", "stopped" -> when {
                d >= 900 -> 1.0 + 0.5 * min(1.0, (d - 900) / 2700.0)
                "you chose it" in reason && d >= 300 -> 1.0
                else -> 0.0                               // a few minutes: an undone skip, or the show just ended
            }
            else -> 0.0
        }
    }

    private fun isWhat(f: String) = !f.startsWith("r:")

    /** What kind of show it is, as far as we know. */
    private fun features(tk: String, channel: String, labels: Map<String, Pair<String, List<String>>>, xmas: Set<String>): Set<String> {
        val f = HashSet<String>()
        val (kind, genres) = labels[tk] ?: ("" to emptyList())
        if (kind.isNotEmpty()) f += "k:$kind"
        for (g in genres) f += "g:$g"
        if (kind.isEmpty() && genres.isEmpty()) {         // clues for shows nobody has described yet
            val name = channel.lowercase()
            when {
                "sport" in name -> f += "k:sport"
                FILM_CHANNEL.containsMatchIn(name) -> f += "k:movie"
                "food" in name -> f += "g:cooking"
            }
        }
        if (tk in xmas || XMAS.containsMatchIn(tk)) f += "x:christmas"
        // (the channel's country is left out on purpose: the profile's region weights already cover it, and it was noisy)
        return f
    }

    fun slot(t: Long): String {
        val z = Instant.ofEpochSecond(t).atZone(T.LT)
        val weekend = z.dayOfWeek == DayOfWeek.SATURDAY || z.dayOfWeek == DayOfWeek.SUNDAY
        val part = when (z.hour) { in 6..11 -> "morning"; in 12..16 -> "afternoon"; in 17..20 -> "evening"; in 2..5 -> "night"; else -> "late" }
        return (if (weekend) "weekend " else "weekday ") + part
    }

    private fun g(m: Map<String, Double>, k: String) = m[k] ?: 0.0
    private fun rate(p: Double, n: Double, prior: Double, k: Double) = (p + k * prior) / (p + n + k)
    private fun logit(p: Double) = ln(p / (1 - p))
    private fun sigmoid(x: Double) = 1 / (1 + exp(-x))

    /** How much more (or less) often this kind of show is kept at this time than anything else is, in log-odds. */
    private fun lift(m: Model, f: String, s: String): Double {
        val root = if (isWhat(f)) "*what" else "*where"
        val bAll = rate(g(m.pos, "$root|"), g(m.neg, "$root|"), 0.5, ROOT_K)
        val bSlot = rate(g(m.pos, "$root|$s"), g(m.neg, "$root|$s"), bAll, ROOT_K)
        val lAll = logit(rate(g(m.pos, "$f|"), g(m.neg, "$f|"), bAll, K)) - logit(bAll)
        val rs = rate(g(m.pos, "$f|$s"), g(m.neg, "$f|$s"), sigmoid(logit(bSlot) + lAll), K)
        return logit(rs) - logit(bSlot)
    }

    private fun points(m: Model, f: String, s: String) = (2.0 * lift(m, f, s)).coerceIn(-MAX_POINTS, MAX_POINTS)

    /** Points for a programme airing at [at]: its strongest liked trait plus its strongest skipped one. */
    fun score(m: Model, tk: String, channel: String, at: Long): Verdict {
        if (m.votes < MIN_VOTES) return NONE
        val s = slot(at)
        var best = 0.0; var bestF = ""; var worst = 0.0
        for (f in features(tk, channel, m.labels, m.xmas)) {
            val p = points(m, f, s)
            if (p > best) { best = p; bestF = f }
            if (p < worst) worst = p
        }
        val total = (best + worst).coerceIn(-MAX_POINTS, MAX_POINTS)
        // only the good news is spelled out: a skipped trait just quietly lowers the score
        // (the app's "Learned from watching" panel lists both)
        val why = if (best >= 1.0 && total >= 0.5) "you often watch ${name(bestF)} ${phrase(s)}" else null
        return Verdict(Math.round(total * 100) / 100.0, why)
    }

    /** What it has learned, for the app: per time of the week, the kinds of show kept and skipped. */
    fun summary(db: Db): JSONObject {
        val m = model(db)
        val slots = JSONArray()
        for (s in ORDER) {
            if (g(m.pos, "*where|$s") + g(m.neg, "*where|$s") < 2.0) continue
            val feats = (m.pos.keys + m.neg.keys).filter { it.endsWith("|$s") && !it.startsWith("*") }.map { it.substringBefore('|') }.distinct()
            val scored = feats.map { it to points(m, it, s) }
            val likes = scored.filter { it.second >= 0.8 }.sortedByDescending { it.second }.take(4).map { name(it.first) }
            val skips = scored.filter { it.second <= -0.8 }.sortedBy { it.second }.take(4).map { name(it.first) }
            if (likes.isEmpty() && skips.isEmpty()) continue
            slots.put(JSONObject().put("when", phrase(s).removePrefix("on ").replaceFirstChar { it.uppercase() })
                .put("likes", JSONArray(likes)).put("skips", JSONArray(skips)))
        }
        return JSONObject().put("votes", m.votes).put("ready", m.votes >= MIN_VOTES).put("slots", slots)
    }

    private fun phrase(s: String): String {
        val day = s.substringBefore(' ')
        val part = when (s.substringAfter(' ')) {
            "morning" -> "mornings"; "afternoon" -> "afternoons"; "evening" -> "evenings"; "night" -> "nights"; else -> "late evenings"
        }
        return "on $day $part"
    }

    private val GENRE_NAMES = mapOf(
        "property/building/renovation" to "renovation shows", "quiz/game show" to "quiz shows", "talk show" to "talk shows",
        "period drama" to "period dramas", "documentary" to "documentaries", "sitcom" to "sitcoms", "reality" to "reality TV",
        "competition" to "competitions", "cooking" to "cooking shows", "kids" to "kids' shows", "animation" to "animation")

    private fun name(f: String): String {
        val v = f.substringAfter(':')
        return when {
            f.startsWith("r:") -> "$v channels"
            f == "k:movie" -> "films"
            f == "k:series" -> "series"
            f == "k:other" -> "this kind of show"
            f == "x:christmas" -> "Christmas shows"
            f.startsWith("k:") -> v
            else -> GENRE_NAMES[v] ?: v
        }
    }
}
