package tv.smartchannel

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** What the player screen must do for the engine. */
interface PlayerUi {
    fun play(url: String, c: Candidate)
    fun stopPlayback()
    fun isPlaying(): Boolean
    fun notify(msg: String)
    fun refreshInfo()
    /** Turn subtitles on/off; returns the new setting. */
    fun toggleSubtitles(): Boolean
    /** {on, available}: whether subtitles are switched on, and whether this channel sends any. */
    fun subtitles(): JSONObject
    /** The look was changed in Settings: restyle the screen. */
    fun themeChanged() {}
}

/** Everything the smart channel can do (port of actions.py), shared by the remote, the TV screen and the tablet. */
object Engine {
    private const val WATCHED = 15 * 60L
    private const val RECENT = 3 * 3600L
    lateinit var db: Db
    lateinit var app: Context
    lateinit var platform: Platform           // the box or the desktop app
    @Volatile var ui: PlayerUi? = null
    @Volatile private var pending: Candidate? = null          // a play waiting for the player screen to open
    private var tries: MutableList<Candidate> = mutableListOf()
    var lastMessage = ""; var lastMessageAt = 0L
    val log = ArrayDeque<String>()

    fun init(ctx: Context, p: Platform) {
        if (::db.isInitialized) return
        app = ctx.applicationContext
        platform = p
        Files.init(app)
        db = Db(app)
    }

    fun say(msg: String) {
        lastMessage = msg; lastMessageAt = T.now(); note(msg); ui?.notify(msg)
    }
    fun note(msg: String) {
        Log.i("SmartChannel", msg)
        synchronized(log) { log.addLast("${T.localHm()} $msg"); while (log.size > 200) log.removeFirst() }
    }

    // ---------- history ----------

    data class Current(val id: Long, val started: Long, val streamId: Long, val channel: String, val title: String,
                       val titleKey: String, val genre: String, val reason: String, val origKey: String = "")

    @Synchronized fun current(): Current? {
        val cid = db.meta("current") ?: return null
        return db.readableDatabase.rawQuery("SELECT id, started, stream_id, channel, title, title_key, genre, reason, orig_key FROM history WHERE id=? AND ended IS NULL",
            arrayOf(cid)).use { c ->
            if (c.moveToFirst()) Current(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3) ?: "", c.getString(4) ?: "",
                c.getString(5) ?: "", c.getString(6) ?: "", c.getString(7) ?: "", c.getString(8) ?: "") else null
        }
    }

    @Synchronized fun close(outcome0: String): Current? {
        val cur = current() ?: return null
        val now = T.now()
        val outcome = if (outcome0 == "next" && now - cur.started >= WATCHED) "watched" else outcome0
        db.writableDatabase.execSQL("UPDATE history SET ended=?, outcome=? WHERE id=?", arrayOf<Any>(now, outcome, cur.id))
        for (k in listOf("current", "current_stop", "current_start", "current_key", "current_grace")) db.setMeta(k, null)
        requestRank()
        return cur
    }

    // ---------- picks: ranked in the background so Next / Back / taps never wait ----------

    @Volatile private var ranked: List<Candidate> = emptyList()
    @Volatile private var sched: List<Slot> = emptyList()
    @Volatile var lastRankMs = 0L
    private val rankSignal = java.util.concurrent.LinkedBlockingQueue<Int>(1)

    /** Ask the ranker to re-rank soon (after anything that changes what should be picked). */
    fun requestRank() { rankSignal.offer(1) }

    /** Runs forever on its own thread: re-ranks after every change, and every 30 s anyway. */
    fun ranker() {
        while (true) {
            rankSignal.poll(30, java.util.concurrent.TimeUnit.SECONDS)
            try {
                val t0 = SystemClock.elapsedRealtime()
                val (t, k) = exclusions()
                ranked = Picker.candidates(db, t, k, rng())
                lastRankMs = SystemClock.elapsedRealtime() - t0
                val key = schedKey()
                val s = computeSchedule(3)
                sched = s; schedFor = key
            } catch (e: Exception) { Log.w("SmartChannel", "ranking failed", e) }
        }
    }

    private fun exclusions(): Pair<MutableSet<String>, Set<String>> {
        val since = (T.now() - RECENT).toString()
        val titles = db.keys("SELECT title_key FROM history WHERE started>? AND outcome IN ('next','never','watched')", since)
        val keys = db.keys("SELECT c.guide_key FROM history h JOIN channels c ON c.stream_id=h.stream_id WHERE h.started>? AND h.outcome='failed'", since)
        keys += WrongShows.skippedKeys(db)        // reported as showing the wrong thing: skipped until that programme ends
        current()?.let { titles += it.titleKey; if (it.origKey.isNotEmpty()) titles += it.origKey }
        // and the original-language titles of what was played or skipped lately (so its dubbed copy isn't offered next)
        db.keys("SELECT orig_key FROM history WHERE started>? AND outcome IN ('next','never','watched') AND orig_key != ''", since).forEach { titles += it }
        val teams = Files.profile().optJSONObject("sports_teams")?.keys()?.asSequence()?.toList() ?: emptyList()
        db.readableDatabase.rawQuery("SELECT reason FROM history WHERE started>? AND outcome IN ('next','never')", arrayOf(since)).use { c ->
            while (c.moveToNext()) for (t in teams) if ("$t!" in (c.getString(0) ?: "")) titles += "team:${t.lowercase()}"
        }
        db.keys("SELECT title_key FROM bans").forEach { titles += it }
        return titles to keys
    }
    private fun rng() = Random(T.now() / 600)

    /** The ranked list, minus anything skipped / played / banned since it was ranked. Takes milliseconds. */
    fun picks(n: Int = 10): List<Candidate> {
        var r = ranked
        if (r.isEmpty()) { val (t, k) = exclusions(); r = Picker.candidates(db, t, k, rng()); ranked = r }
        val (titles, keys) = exclusions()
        val shows = titles.filterNot { it.startsWith("team:") }
        val now = T.now()
        return r.asSequence().filter { c ->
            c.guideKey !in keys && c.stop > now + 300 &&
                (c.team.isEmpty() || "team:${c.team.lowercase()}" !in titles) &&
                shows.none { e -> Picker.sameShow(c.titleKey, e) || Picker.sameShow(c.origKey, e) }
        }.take(n).toList()
    }

    data class Slot(val at: Long, val c: Candidate)

    // which programme (and end time) the kept schedule was worked out for: a background re-rank that started before a
    // switch can finish after it, and its schedule (for the old programme) mustn't be shown for the new one
    @Volatile private var schedFor = ""
    private fun schedKey() = "${db.meta("current")}:${db.meta("current_stop")}"

    fun schedule(n: Int = 3): List<Slot> {
        val key = schedKey()
        val s = sched
        if (s.isNotEmpty() && schedFor == key) return s.take(n)
        return computeSchedule(3).also { sched = it; schedFor = key }.take(n)
    }

    private fun computeSchedule(n: Int): List<Slot> {
        val now = T.now()
        val cur = current()
        // the next pick follows when this one is allowed to finish (its guide end plus the overrun allowance)
        var t = if (cur != null) maxOf((db.meta("current_stop")?.toLongOrNull() ?: now) + (db.meta("current_grace")?.toLongOrNull() ?: 0), now) else now
        var (titles, keys) = exclusions()
        val out = mutableListOf<Slot>(); val r = rng()
        repeat(n) {
            if (t > now + 86400) return@repeat
            val c = Picker.candidates(db, titles, keys, r, t).firstOrNull() ?: return@repeat
            out += Slot(t, c)
            titles = (titles + c.titleKey + (if (c.origKey.isNotEmpty()) setOf(c.origKey) else emptySet()) +
                (if (c.team.isNotEmpty()) setOf("team:${c.team.lowercase()}") else emptySet())).toMutableSet()
            t = maxOf(c.stop, t + 900)
        }
        return out
    }

    fun findPick(key: String): Candidate? = picks(40).firstOrNull { it.guideKey == key }

    /** Remembers which soundtrack languages a channel carries, so foreign sports feeds that also have English
     *  commentary stop being marked down as "foreign commentary". */
    fun rememberAudio(streamId: Long, channel: String, langs: List<String>, chosen: String?) {
        val norm = langs.map { it.lowercase() }.distinct()
        if (norm.isEmpty()) return
        runCatching {
            db.writableDatabase.execSQL("INSERT OR REPLACE INTO channel_audio (stream_id, langs, seen) VALUES (?, ?, ?)",
                arrayOf<Any>(streamId, norm.joinToString(","), T.now()))
        }
        if (norm.size > 1) note("soundtracks on $channel: ${norm.joinToString(", ")}; playing ${chosen ?: "the default"}")
    }

    private fun chosenWhy(text: String): List<String> {
        val teams = Files.profile().optJSONObject("sports_teams")?.keys()?.asSequence()?.toList() ?: emptyList()
        return teams.filter { it.lowercase() in text.lowercase() }.map { "$it!" } + "you chose it"
    }

    /** Play a channel the household chose by hand, even if it was skipped earlier (choosing it lifts the skip). */
    @Synchronized fun watch(guideKey: String): JSONObject {
        findPick(guideKey)?.let { close("next"); return start(it) }
        val now = T.now()
        var c: Candidate? = null
        db.readableDatabase.rawQuery("""SELECT p.title, p.descr, p.genre, p.start, p.stop, c.stream_id, c.name FROM programmes p
                JOIN channels c ON c.guide_key=p.guide_key WHERE p.guide_key=? AND p.start<=? AND p.stop>? ORDER BY c.quality LIMIT 1""",
            arrayOf(guideKey, now.toString(), now.toString())).use {
            if (it.moveToFirst()) c = Candidate(0.0, chosenWhy("${it.getString(0)} ${it.getString(1)}"), it.getString(0) ?: "", Names.titleKey(it.getString(0) ?: ""),
                it.getString(2) ?: "", it.getString(1) ?: "", it.getString(6) ?: "", it.getLong(5), guideKey, it.getLong(3), it.getLong(4), "", "")
        }
        val pick = c ?: return msg(false, "Nothing is on that channel right now.")
        db.writableDatabase.execSQL("UPDATE history SET outcome='watched' WHERE outcome='next' AND started>? AND (title_key=? OR channel=?)",
            arrayOf<Any>(now - RECENT, pick.titleKey, pick.channel))
        val teams = Files.profile().optJSONObject("sports_teams")?.keys()?.asSequence()?.toList() ?: emptyList()
        val text = "${pick.title} ${pick.descr}".lowercase()
        for (t in teams) if (t.lowercase() in text) db.writableDatabase.execSQL(
            "UPDATE history SET outcome='watched' WHERE outcome='next' AND started>? AND reason LIKE ?", arrayOf<Any>(now - RECENT, "%$t!%"))
        close("next")
        return start(pick)
    }

    // ---------- playing ----------

    @Synchronized fun start(choice: Candidate? = null): JSONObject {
        tries = if (choice != null) mutableListOf(choice) else picks(4).toMutableList()
        if (tries.isEmpty()) return msg(false, "Nothing suitable on right now.")
        val first = tries.first()
        playNext()
        return msg(true, "Playing ${first.title}")
    }

    @Synchronized private fun playNext() {
        val c = tries.removeFirstOrNull() ?: run { say("Couldn't get a stream to start. Another device may be using the one stream."); return }
        val id = db.writableDatabase.insert("history", null, ContentValues().apply {
            put("started", T.now()); put("stream_id", c.streamId); put("channel", c.channel); put("title", c.title)
            put("title_key", c.titleKey); put("genre", c.genre); put("outcome", "playing"); put("reason", c.why.joinToString("; "))
            put("orig_key", c.origKey)
        })
        db.setMeta("current", id.toString()); db.setMeta("current_stop", c.stop.toString())
        db.setMeta("current_start", c.start.toString()); db.setMeta("current_key", c.guideKey)
        db.setMeta("current_grace", overrun(c).toString())
        sched = emptyList()                 // "Up next" is worked out afresh for this show, not left over from the last one
        switchAskedAt = SystemClock.elapsedRealtime()
        requestRank()
        val u = ui
        if (u != null) u.play(Net.streamUrl(c.streamId), c)
        else {
            pending = c
            platform.openPlayer()
        }
        note("playing ${c.title} on ${c.channel}")
    }

    /** The player screen opened: hand it any play that was waiting. */
    fun takePending(): Candidate? = pending.also { pending = null }

    @Synchronized fun onPlaybackFailed() {
        note("stream failed to start"); close("failed"); playNext()
    }

    @Volatile var switchAskedAt = 0L

    @Synchronized fun skip(): JSONObject {
        val t0 = SystemClock.elapsedRealtime()
        // nothing else worth switching to: stay on this one (closing it would leave the screen and the record out of step)
        if (current() != null && picks(1).isEmpty()) return msg(false, "Nothing else worth switching to right now.")
        close("next"); val r = start()
        note("next picked in ${SystemClock.elapsedRealtime() - t0} ms")
        return r
    }

    @Synchronized fun never(): JSONObject {
        val cur = current()
        if (cur != null) db.writableDatabase.insertWithOnConflict("bans", null, ContentValues().apply {
            put("title_key", cur.titleKey); put("title", cur.title); put("created", T.now()) }, SQLiteDatabase.CONFLICT_REPLACE)
        if (cur != null && cur.origKey.isNotEmpty() && cur.origKey != cur.titleKey)      // ban its original-language title too
            db.writableDatabase.insertWithOnConflict("bans", null, ContentValues().apply {
                put("title_key", cur.origKey); put("title", cur.title); put("created", T.now()) }, SQLiteDatabase.CONFLICT_REPLACE)
        close("never")
        val r = start()
        if (!r.optBoolean("ok")) ui?.stopPlayback()     // banned, and nothing else on: don't leave it playing
        if (cur != null) r.put("message", "Won't show ${cur.title} again. " + r.optString("message"))
        return r
    }

    /**
     * The picked show isn't what the channel is showing: note it in the wrong-show log (to look into that channel's guide
     * later), skip that channel until the programme ends, and move on. Nothing is blocked for good, and it doesn't count
     * against the show.
     */
    @Synchronized fun wrongGuide(): JSONObject {
        val cur = current() ?: return msg(false, "Nothing is playing.")
        val st = db.meta("current_start")?.toLongOrNull() ?: 0; val sp = db.meta("current_stop")?.toLongOrNull() ?: 0
        WrongShows.record(db, cur.streamId, cur.channel, cur.title, cur.genre, st, sp)
        close("wrong")
        val r = start()
        r.put("message", "Noted in the wrong-show log: ${cur.channel.substringAfter("| ")} wasn't showing ${cur.title}. " +
            "That channel is skipped until the programme ends. " + r.optString("message"))
        return r
    }

    @Synchronized fun like(): JSONObject {
        val cur = current() ?: return msg(false, "Nothing is playing.")
        db.writableDatabase.insertWithOnConflict("likes", null, ContentValues().apply {
            put("title_key", cur.titleKey); put("title", cur.title); put("created", T.now()) }, SQLiteDatabase.CONFLICT_REPLACE)
        requestRank()
        return msg(true, "Noted: you like ${cur.title}.")
    }

    /** Back to the last *different* programme. */
    /** What CH− (back) would switch to, without switching: (title, channel), or null if there's nothing to go back to. */
    fun backPreview(): Pair<String, String>? {
        val cur = current()
        db.readableDatabase.rawQuery("SELECT title, title_key, channel FROM history WHERE ended IS NOT NULL " +
            "AND outcome IN ('next','watched','stopped') AND started>? ORDER BY id DESC", arrayOf((T.now() - RECENT).toString())).use { c ->
            while (c.moveToNext()) if (cur == null || (c.getString(1) ?: "") != cur.titleKey) return (c.getString(0) ?: "") to (c.getString(2) ?: "")
        }
        return null
    }

    @Synchronized fun back(): JSONObject {
        val cur = current(); val now = T.now()
        data class H(val id: Long, val streamId: Long, val title: String, val tk: String, val genre: String, val channel: String, val reason: String)
        val rows = mutableListOf<H>()
        db.readableDatabase.rawQuery("SELECT id, stream_id, title, title_key, genre, channel, reason FROM history WHERE ended IS NOT NULL " +
            "AND outcome IN ('next','watched','stopped') AND started>? ORDER BY id DESC", arrayOf((now - RECENT).toString())).use { c ->
            while (c.moveToNext()) rows += H(c.getLong(0), c.getLong(1), c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4) ?: "", c.getString(5) ?: "", c.getString(6) ?: "")
        }
        val prev = (if (cur != null) rows.firstOrNull { it.tk != cur.titleKey } else rows.firstOrNull()) ?: return msg(false, "Nothing to go back to.")
        val gk = db.readableDatabase.rawQuery("SELECT guide_key FROM channels WHERE stream_id=?", arrayOf(prev.streamId.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null } ?: return msg(false, "That channel is gone from the list.")
        if (cur != null) close("next")
        db.writableDatabase.execSQL("UPDATE history SET outcome='watched' WHERE title_key=? AND outcome='next' AND started>?", arrayOf<Any>(prev.tk, now - RECENT))
        var st = now; var sp = now + 1800
        db.readableDatabase.rawQuery("SELECT start, stop FROM programmes WHERE guide_key=? AND start<=? AND stop>?", arrayOf(gk, now.toString(), now.toString())).use {
            if (it.moveToFirst()) { st = it.getLong(0); sp = it.getLong(1) }
        }
        val why = prev.reason.split("; ").filter { it.isNotEmpty() && it != "you went back to it" } + "you went back to it"
        tries = mutableListOf(Candidate(0.0, why, prev.title, prev.tk, prev.genre, "", prev.channel, prev.streamId, gk, st, sp, "", ""))
        playNext()
        return msg(true, "Back to ${prev.title}")
    }

    // ---------- history (the ☰ menu button): what's been on lately, to find a show again ----------

    /** A show from the history: when it was on, and whether it's still on now (and till when) on that channel. */
    data class Past(val title: String, val titleKey: String, val genre: String, val channel: String, val streamId: Long,
                    val guideKey: String, val seenAt: Long, val onNow: Boolean, val start: Long, val stop: Long)

    /**
     * The last [n] different shows watched (newest first, over the last two days), leaving out the one on now and
     * moments spent flicking past something. For each: whether it's still on, so it can be gone back to.
     */
    fun history(n: Int = 8): List<Past> {
        val now = T.now()
        val curKey = current()?.titleKey
        val out = mutableListOf<Past>(); val seen = HashSet<String>()
        db.readableDatabase.rawQuery("""SELECT h.title, h.title_key, h.genre, h.channel, h.stream_id, h.started, COALESCE(h.ended, ?), COALESCE(c.guide_key, '')
                FROM history h LEFT JOIN channels c ON c.stream_id = h.stream_id
                WHERE h.started > ? AND h.outcome NOT IN ('failed', 'wrong') ORDER BY h.id DESC LIMIT 300""",
            arrayOf(now.toString(), (now - 2 * 86400).toString())).use { c ->
            while (c.moveToNext() && out.size < n) {
                val tk = c.getString(1) ?: ""
                if (tk.isEmpty() || tk == curKey || tk in seen) continue
                if (c.getLong(6) - c.getLong(5) < 45) continue           // a moment's look while flicking through doesn't count
                seen += tk
                val gk = c.getString(7) ?: ""
                var onNow = false; var st = now; var sp = now + 1800
                if (gk.isEmpty() || gk.startsWith("ev:")) onNow = true   // a channel without a guide: it's still there to go back to
                else db.readableDatabase.rawQuery("SELECT title, start, stop FROM programmes WHERE guide_key=? AND start<=? AND stop>?",
                    arrayOf(gk, now.toString(), now.toString())).use { p ->
                    if (p.moveToFirst() && Names.titleKey(p.getString(0) ?: "") == tk) { onNow = true; st = p.getLong(1); sp = p.getLong(2) }
                }
                out += Past(c.getString(0) ?: "", tk, c.getString(2) ?: "", c.getString(3) ?: "", c.getLong(4), gk, c.getLong(5), onNow, st, sp)
            }
        }
        return out
    }

    /** When each of these shows (that have ended) is next on, and on which channel: lower-case title → (start, channel). */
    fun nextAirings(past: List<Past>): Map<String, Pair<Long, String>> {
        val titles = past.filter { !it.onNow }.map { it.title.lowercase() }.distinct()
        if (titles.isEmpty()) return emptyMap()
        val next = HashMap<String, Pair<Long, String>>()
        db.readableDatabase.rawQuery("""SELECT lower(p.title), p.start, c.name FROM programmes p JOIN channels c ON c.guide_key = p.guide_key
                WHERE p.start > ? AND lower(p.title) IN (${titles.joinToString(",") { "?" }}) AND c.bucket IN ('main','foreign_sport')
                ORDER BY p.start, c.quality""", arrayOf(T.now().toString()) + titles.toTypedArray()).use { c ->
            while (c.moveToNext()) next.putIfAbsent(c.getString(0) ?: "", c.getLong(1) to (c.getString(2) ?: ""))
        }
        return next
    }

    /** Back to a show from the history that's still on. */
    @Synchronized fun returnTo(p: Past): JSONObject {
        if (!p.onNow) return msg(false, "${p.title} isn't on now.")
        val now = T.now()
        if (current() != null) close("next")
        db.writableDatabase.execSQL("UPDATE history SET outcome='watched' WHERE title_key=? AND outcome='next' AND started>?", arrayOf<Any>(p.titleKey, now - RECENT))
        tries = mutableListOf(Candidate(0.0, listOf("from your history"), p.title, p.titleKey, p.genre, "", p.channel, p.streamId, p.guideKey, p.start, p.stop, "", ""))
        playNext()
        return msg(true, "Back to ${p.title}")
    }

    @Synchronized fun stop(openMyTvOnline: Boolean = false): JSONObject {
        close("stopped"); tries.clear()
        ui?.stopPlayback()
        platform.afterStop(openMyTvOnline)
        return msg(true, "Stopped.")
    }

    /**
     * How long past its guide end a programme is left to run before moving on. Broadcasts often run a few minutes behind
     * the guide (films and live sport most of all), and the ending matters more than the first minutes of the next pick.
     */
    private fun overrun(c: Candidate): Long {
        val sport = c.team.isNotEmpty() || c.guideKey.startsWith("ev:") || c.why.any { it == "live" || it == "your sport" }
        if (sport) return 20 * 60L
        val film = c.why.any { it.startsWith("well-regarded film") } || runCatching {
            db.readableDatabase.rawQuery("SELECT kind FROM title_info WHERE title_key=?", arrayOf(c.titleKey)).use { it.moveToFirst() && it.getString(0) == "movie" }
        }.getOrDefault(false)
        return if (film) 8 * 60L else 3 * 60L
    }

    /**
     * Every 30 s: once the programme is over (its guide end plus the overrun allowance, so a late-running ending isn't
     * cut off), move on to the next pick. If the best next pick starts in the next few minutes, wait for it, so it's
     * seen from the start rather than joined part-way.
     */
    @Synchronized fun advanceIfEnded() {
        val cur = current() ?: return
        val u = ui
        if (u == null || !u.isPlaying()) return
        val stopAt = db.meta("current_stop")?.toLongOrNull() ?: return
        val grace = db.meta("current_grace")?.toLongOrNull() ?: 3 * 60L
        val now = T.now()
        if (now < stopAt + grace) return
        val next = picks(1).firstOrNull()
        if (next != null && next.start > now && now < stopAt + grace + 10 * 60) return
        close("watched"); say("${cur.title} ended."); start()
    }

    private fun msg(ok: Boolean, m: String) = JSONObject().put("ok", ok).put("message", m)

    // ---------- the tablet app's view of things ----------

    fun state(): JSONObject {
        val out = JSONObject().put("now", T.now()).put("refreshed", db.meta("refreshed") ?: JSONObject.NULL)
            .put("theme", Settings.theme())      // so every open app follows a change of look straight away
            .put("setup", Setup.status())         // the product edition: whether it still needs setting up, and loading progress
        val cur = current()
        if (cur != null) {
            val st = db.meta("current_start")?.toLongOrNull(); val sp = db.meta("current_stop")?.toLongOrNull()
            out.put("playing", JSONObject().put("title", cur.title).put("channel", cur.channel).put("why", cur.reason)
                .put("since", cur.started)
                .put("prog_start", st?.let { java.time.Instant.ofEpochSecond(it).toString() } ?: JSONObject.NULL)
                .put("prog_stop", sp?.let { java.time.Instant.ofEpochSecond(it).toString() } ?: JSONObject.NULL)
                .put("local_range", if (st != null && sp != null) "${T.hm(st)}-${T.hm(sp)}" else "")
                .put("art", art(cur.title, cur.channel, true, if (st != null && sp != null) (sp - st) / 60 else 0) ?: JSONObject.NULL)
                .put("is_new", ShowInfo.isNewEpisode(ShowInfo.get(cur.titleKey), st ?: 0)))
        } else out.put("playing", JSONObject.NULL)
        val now = T.now()
        out.put("schedule", JSONArray(schedule(3).map { s ->
            JSONObject().put("title", s.c.title).put("channel", s.c.channel).put("why", JSONArray(s.c.why)).put("at", T.hm(s.at))
                .put("local_range", "${T.hm(s.c.start)}-${T.hm(s.c.stop)}").put("joins_late", s.at - s.c.start > 600)
                .put("poster", art(s.c.title, s.c.channel, minutes = (s.c.stop - s.c.start) / 60)?.optString("poster_small") ?: "")
        }))
        out.put("picks", JSONArray(picks(12).mapIndexed { i, c ->
            JSONObject().put("i", i).put("key", c.guideKey).put("title", c.title).put("channel", c.channel).put("why", JSONArray(c.why))
                .put("score", c.score).put("local_range", "${T.hm(c.start)}-${T.hm(c.stop)}")
                .put("progress", if (c.stop > c.start) ((now - c.start).toDouble() / (c.stop - c.start)).coerceIn(0.0, 1.0) else 0.0)
                .put("poster", art(c.title, c.channel, minutes = (c.stop - c.start) / 60)?.optString("poster_small") ?: "")
        }))
        val hl = JSONArray()
        db.readableDatabase.rawQuery("SELECT title, kind, channel, start, why FROM priorities WHERE week_of >= ? AND (start IS NULL OR start = 0 OR start >= ?) ORDER BY start LIMIT 12",
            arrayOf((now - 8 * 86400).toString(), now.toString())).use { c ->
            while (c.moveToNext()) hl.put(JSONObject().put("title", c.getString(0)).put("kind", c.getString(1)).put("channel", c.getString(2))
                .put("why", c.getString(4)).put("when", if (c.getLong(3) > 0) T.hm(c.getLong(3)) else "this week"))
        }
        out.put("highlights", hl)
        out.put("message", if (T.now() - lastMessageAt < 12) lastMessage else "")
        out.put("volume", runCatching { platform.volume() }.getOrNull() ?: JSONObject.NULL)
        out.put("subtitles", ui?.subtitles() ?: JSONObject.NULL)
        return out
    }

    /** TVmaze details for a title if we have them; otherwise ask the background worker to look it up. */
    fun art(title: String, channel: String, urgent: Boolean = false, minutes: Long = 0): JSONObject? {
        val i = ShowInfo.get(Names.titleKey(title))
        if (i == null) ShowInfo.request(title, Names.prefix(channel), urgent, channel, minutes)
        return ShowInfo.toJson(i)
    }

    /** Bring over likes, bans and history from the PC version. */
    @Synchronized fun import(data: JSONObject): JSONObject {
        val w = db.writableDatabase
        var n = 0
        for (table in listOf("likes", "bans")) data.optJSONArray(table)?.let { a ->
            for (i in 0 until a.length()) { val o = a.getJSONObject(i)
                w.insertWithOnConflict(table, null, ContentValues().apply { put("title_key", o.getString("title_key")); put("title", o.optString("title"))
                    put("created", o.optLong("created")) }, SQLiteDatabase.CONFLICT_REPLACE); n++ }
        }
        data.optJSONArray("history")?.let { a ->
            for (i in 0 until a.length()) { val o = a.getJSONObject(i)
                w.insert("history", null, ContentValues().apply { put("started", o.optLong("started")); put("ended", o.optLong("ended"))
                    put("stream_id", o.optLong("stream_id")); put("channel", o.optString("channel")); put("title", o.optString("title"))
                    put("title_key", o.optString("title_key")); put("genre", o.optString("genre")); put("outcome", o.optString("outcome"))
                    put("reason", o.optString("reason")) }); n++ }
        }
        return msg(true, "Imported $n items.")
    }
}
