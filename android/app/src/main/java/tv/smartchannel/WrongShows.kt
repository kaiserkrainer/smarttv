package tv.smartchannel

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The wrong-show log. "Wrong show?" notes the channel, what its guide said was on and when, so that channel's guide can
 * be looked into and fixed later. Nothing is blocked for good: the channel is only skipped until the reported programme
 * ends, and the show itself stays available (on another channel, or here once the guide is right).
 *
 * A guide fix points a channel (every copy of it: HD, FHD...) at another guide from the provider, or at none. Fixes are
 * kept on the box and survive guide refreshes, so fixing a channel needs no update to the app.
 */
object WrongShows {
    private val WHEN = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.UK)
    private fun local(epoch: Long) = Instant.ofEpochSecond(epoch).atZone(T.LT).format(WHEN)

    fun record(db: Db, streamId: Long, channel: String, title: String, genre: String, start: Long, stop: Long) {
        var chanKey = ""; var guideKey = ""; var epgId = ""
        db.readableDatabase.rawQuery("SELECT chan_key, guide_key, epg_id FROM channels WHERE stream_id=?", arrayOf(streamId.toString())).use {
            if (it.moveToFirst()) { chanKey = it.getString(0) ?: ""; guideKey = it.getString(1) ?: ""; epgId = it.getString(2) ?: "" }
        }
        var descr = ""
        if (guideKey.isNotEmpty()) db.readableDatabase.rawQuery("SELECT descr FROM programmes WHERE guide_key=? AND start=?",
            arrayOf(guideKey, start.toString())).use { if (it.moveToFirst()) descr = it.getString(0) ?: "" }
        db.writableDatabase.insert("wrong_reports", null, ContentValues().apply {
            put("reported", T.now()); put("stream_id", streamId); put("channel", channel); put("chan_key", chanKey)
            put("guide_key", guideKey); put("epg_id", epgId); put("title", title); put("descr", descr); put("genre", genre)
            put("start", start); put("stop", stop); put("status", "open"); put("note", "")
        })
    }

    /** Guide keys to leave out of the picks for now: channels reported wrong whose reported programme hasn't ended yet. */
    fun skippedKeys(db: Db): Set<String> =
        db.keys("SELECT guide_key FROM wrong_reports WHERE status='open' AND guide_key != '' AND stop > ?", T.now().toString())

    /** The log, newest first: for the app's Settings and for looking into the guides. */
    fun log(db: Db, limit: Int = 200): JSONObject {
        val items = JSONArray()
        var open = 0
        db.readableDatabase.rawQuery("""SELECT id, reported, stream_id, channel, chan_key, guide_key, epg_id, title, descr, genre,
                start, stop, status, note FROM wrong_reports ORDER BY id DESC LIMIT ?""", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                val st = c.getLong(10); val sp = c.getLong(11); val status = c.getString(12) ?: "open"
                if (status == "open") open++
                items.put(JSONObject().put("id", c.getLong(0)).put("reported", c.getLong(1)).put("when", local(c.getLong(1)))
                    .put("stream_id", c.getLong(2)).put("channel", c.getString(3) ?: "").put("chan_key", c.getString(4) ?: "")
                    .put("guide_key", c.getString(5) ?: "").put("epg_id", c.getString(6) ?: "").put("title", c.getString(7) ?: "")
                    .put("descr", c.getString(8) ?: "").put("genre", c.getString(9) ?: "")
                    .put("start", st).put("stop", sp).put("range", if (st > 0 && sp > 0) "${T.hm(st)}–${T.hm(sp)}" else "")
                    .put("status", status).put("note", c.getString(13) ?: ""))
            }
        }
        val fixes = JSONArray()
        db.readableDatabase.rawQuery("SELECT chan_key, epg_id, note, created FROM guide_fixes ORDER BY created DESC", null).use { c ->
            while (c.moveToNext()) fixes.put(JSONObject().put("chan_key", c.getString(0)).put("epg_id", c.getString(1) ?: "")
                .put("note", c.getString(2) ?: "").put("when", local(c.getLong(3))))
        }
        return JSONObject().put("open", open).put("reports", items).put("fixes", fixes)
    }

    /** {id, status: open|fixed|dismissed, note?}: e.g. a report was a mistake, or its channel's guide has been fixed. */
    fun setStatus(db: Db, p: JSONObject): JSONObject {
        val status = p.optString("status")
        if (status !in setOf("open", "fixed", "dismissed")) return JSONObject().put("ok", false).put("message", "Unknown status.")
        val v = ContentValues().apply { put("status", status); if (p.has("note")) put("note", p.optString("note")) }
        val n = db.writableDatabase.update("wrong_reports", v, "id=?", arrayOf(p.optLong("id").toString()))
        Engine.requestRank()
        return JSONObject().put("ok", n > 0).put("message", if (n > 0) "" else "No such report.").put("log", log(db))
    }

    /** chan_key → the guide to use instead ("" for none). */
    fun fixes(db: Db): Map<String, String> {
        val out = mutableMapOf<String, String>()
        db.readableDatabase.rawQuery("SELECT chan_key, epg_id FROM guide_fixes", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1) ?: ""
        }
        return out
    }

    /**
     * {chan_key, epg_id, note?, reports?: [ids]}: point a channel at another guide ("" for none, null/"remove" to undo the
     * fix). Applied at once to every copy of the channel, kept through guide refreshes; the listed reports become "fixed".
     * Returns whether the guide needs reloading (a guide the box hasn't loaded programmes for).
     */
    fun fix(db: Db, p: JSONObject): JSONObject {
        val chanKey = p.optString("chan_key").trim()
        if (chanKey.isEmpty()) return JSONObject().put("ok", false).put("message", "Which channel? (chan_key)")
        val w = db.writableDatabase
        if (!p.has("epg_id") || p.isNull("epg_id") || p.optString("epg_id") == "remove") {
            w.delete("guide_fixes", "chan_key=?", arrayOf(chanKey))
            return JSONObject().put("ok", true).put("message", "Guide fix removed; the provider's guide is used again after the next refresh.").put("reload", true)
        }
        val epg = p.optString("epg_id").trim()
        w.insertWithOnConflict("guide_fixes", null, ContentValues().apply {
            put("chan_key", chanKey); put("epg_id", epg); put("note", p.optString("note")); put("created", T.now()) }, SQLiteDatabase.CONFLICT_REPLACE)
        w.execSQL("UPDATE channels SET epg_id=?, guide_key=? WHERE chan_key=?", arrayOf<Any>(epg, if (epg.isEmpty()) "" else "epg:$epg", chanKey))
        p.optJSONArray("reports")?.let { ids ->
            for (i in 0 until ids.length()) w.execSQL("UPDATE wrong_reports SET status='fixed' WHERE id=?", arrayOf<Any>(ids.getLong(i)))
        }
        val loaded = epg.isEmpty() || db.keys("SELECT guide_key FROM programmes WHERE guide_key=? LIMIT 1", "epg:$epg").isNotEmpty()
        Engine.requestRank()
        return JSONObject().put("ok", true).put("reload", !loaded)
            .put("message", if (epg.isEmpty()) "That channel now has no guide." else "Guide fixed for that channel." + if (loaded) "" else " Loading its programmes…")
    }
}
