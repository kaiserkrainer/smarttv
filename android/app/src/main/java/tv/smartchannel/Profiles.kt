package tv.smartchannel

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Who's watching. Each profile has its own tastes, likes, bans and history, so what one person watches or skips doesn't
 * change the picks for anyone else. A kids profile only ever gets children's programmes (see Picker).
 *
 * "main" is the household profile the app always had: its tastes are profile.json, unchanged. Another profile keeps only
 * its own tastes in profile-<id>.json; anything it doesn't set (countries, regions, seasons...) comes from profile.json.
 * The list and which one is watching are in profiles.json: {"active": "main", "list": [{"id", "name", "kids"}]}.
 */
object Profiles {
    const val MAIN = "main"
    data class P(val id: String, val name: String, val kids: Boolean) {
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("kids", kids)
    }

    /** The tastes that belong to one person; a new profile starts with its own copy. */
    private val PERSONAL = listOf("priority_titles", "favourite_titles", "kids_titles", "liked_genres", "like_words",
        "dislike_words", "sports_teams", "sports")

    private fun file() = File(Files.dir, "profiles.json")
    private fun ownFile(id: String) = File(Files.dir, "profile-$id.json")

    // profiles.json, read once and kept in memory (only this app writes it); every read and change goes through [lock],
    // so a switch made on one thread is never lost to a read on another
    private val lock = Any()
    private var mem: JSONObject? = null

    private fun read(): JSONObject = synchronized(lock) {
        mem?.let { return JSONObject(it.toString()) }
        val f = file()
        val o = if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrElse { JSONObject().put("active", MAIN).put("list", JSONArray().put(P(MAIN, "Everyone", false).json())) }
        else {
            // first run: the household profile, plus a Kids profile ready to use
            createOwn("kids", true)
            JSONObject().put("active", MAIN).put("list", JSONArray().put(P(MAIN, "Everyone", false).json()).put(P("kids", "Kids", true).json()))
                .also { f.writeText(it.toString(2)) }
        }
        mem = o
        JSONObject(o.toString())
    }

    private fun write(o: JSONObject) = synchronized(lock) { file().writeText(o.toString(2)); mem = JSONObject(o.toString()) }

    fun list(): List<P> {
        val a = read().optJSONArray("list") ?: JSONArray()
        val out = (0 until a.length()).map { a.getJSONObject(it) }.map { P(it.getString("id"), it.optString("name", it.getString("id")), it.optBoolean("kids")) }
        return if (out.none { it.id == MAIN }) listOf(P(MAIN, "Everyone", false)) + out else out
    }

    fun find(id: String): P? = list().firstOrNull { it.id == id }
    fun active(): P = read().optString("active", MAIN).let { id -> find(id) } ?: find(MAIN)!!
    fun activeId(): String = active().id
    fun isKids(): Boolean = active().kids

    fun setActive(id: String) = synchronized(lock) { val o = read(); o.put("active", id); write(o) }

    /** The tastes of whoever is watching: their own, with the household's for anything they haven't set. */
    fun tastes(): JSONObject {
        val main = Files.mainProfile()
        val a = active()
        if (a.id == MAIN) return main
        val own = runCatching { JSONObject(ownFile(a.id).readText()) }.getOrDefault(JSONObject())
        for (k in own.keys()) main.put(k, own.get(k))
        if (a.kids) main.put("avoid_news", true)
        return main
    }

    /** Save one of the watching profile's tastes (the tablet app's Preferences edit whoever is watching). */
    fun saveTaste(field: String, value: Any) {
        val a = active()
        if (a.id == MAIN) { val m = Files.mainProfile(); m.put(field, value); Files.saveProfile(m); return }
        val f = ownFile(a.id)
        val own = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        own.put(field, value); f.writeText(own.toString(2))
    }

    /** A new profile's own tastes: a grown-up starts from the household's, a child from the household's kids' shows. */
    private fun createOwn(id: String, kids: Boolean) {
        val main = runCatching { Files.mainProfile() }.getOrDefault(JSONObject())
        val own = JSONObject()
        if (kids) {
            own.put("priority_titles", JSONObject()).put("favourite_titles", JSONArray()).put("liked_genres", JSONArray())
                .put("like_words", JSONArray()).put("sports_teams", JSONObject()).put("sports", JSONArray())
                .put("kids_titles", main.optJSONArray("kids_titles") ?: JSONArray())
                .put("dislike_words", main.optJSONArray("dislike_words") ?: JSONArray())
        } else for (k in PERSONAL) main.opt(k)?.let { own.put(k, JSONObject.wrap(it)) }
        ownFile(id).writeText(own.toString(2))
    }

    private fun msg(ok: Boolean, m: String) = JSONObject().put("ok", ok).put("message", m)

    fun view(): JSONObject = JSONObject().put("active", active().json()).put("list", JSONArray(list().map { it.json() }))

    /** The tablet app's profile changes: add, rename, kids on/off, remove. (Switching goes through Engine.switchProfile.) */
    fun change(p: JSONObject): JSONObject {
        // the list is changed under the lock; the engine is told afterwards, outside it (it takes its own lock)
        var purge: String? = null
        val r = synchronized(lock) { edit(p) { purge = it } }
        if (!r.optBoolean("ok")) return r
        val switched = Engine.profileChanged()       // if the one watching was removed, the household's picks take over
        // a removed profile's history, likes and bans go with it (a new profile of the same name starts fresh)
        purge?.let { gone -> runCatching { for (t in listOf("history", "likes", "bans")) Engine.db.writableDatabase.delete(t, "profile=?", arrayOf(gone)) } }
        val message = listOfNotNull(r.optString("message"), switched?.optString("message")).joinToString(" ")
        return view().put("ok", true).put("message", message)
    }

    private fun edit(p: JSONObject, removed: (String) -> Unit): JSONObject {
        val name = p.optString("name").trim().replace(Regex("\\s+"), " ").take(24)
        val id = p.optString("id")
        val o = read(); val a = o.optJSONArray("list") ?: JSONArray().also { o.put("list", it) }
        fun index(id: String) = (0 until a.length()).firstOrNull { a.getJSONObject(it).getString("id") == id }
        val r = when (p.optString("op")) {
            "add" -> {
                if (name.isEmpty()) return msg(false, "Type a name first.")
                if (list().any { it.name.equals(name, true) }) return msg(false, "There's already a profile called $name.")
                if (list().size >= 8) return msg(false, "That's the most profiles there can be.")
                var nid = Names.titleKey(name).replace(' ', '-').ifEmpty { "p" }.take(16)
                if (nid == MAIN) nid = "main-2"
                var k = 2; val base = nid
                while (index(nid) != null || ownFile(nid).exists()) nid = "$base-${k++}"
                val kids = p.optBoolean("kids")
                createOwn(nid, kids)
                a.put(P(nid, name, kids).json())
                msg(true, "Added $name" + if (kids) " (kids' programmes only)." else ".")
            }
            "rename" -> {
                val i = index(id) ?: return msg(false, "No such profile.")
                if (name.isEmpty()) return msg(false, "Type a name first.")
                a.getJSONObject(i).put("name", name)
                msg(true, "Renamed to $name.")
            }
            "kids" -> {
                if (id == MAIN) return msg(false, "The household profile can't be a kids profile.")
                val i = index(id) ?: return msg(false, "No such profile.")
                val on = p.optBoolean("kids")
                a.getJSONObject(i).put("kids", on)
                msg(true, if (on) "${a.getJSONObject(i).optString("name")} now gets kids' programmes only." else "${a.getJSONObject(i).optString("name")} gets everything again.")
            }
            "remove" -> {
                if (id == MAIN) return msg(false, "The household profile can't be removed.")
                val i = index(id) ?: return msg(false, "No such profile.")
                val gone = a.getJSONObject(i).optString("name")
                a.remove(i)
                if (o.optString("active") == id) o.put("active", MAIN)
                ownFile(id).delete()
                removed(id)
                msg(true, "Removed $gone.")
            }
            else -> return msg(false, "Unknown profile change.")
        }
        write(o)
        return r
    }
}
