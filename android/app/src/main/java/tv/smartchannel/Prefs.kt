package tv.smartchannel

import org.json.JSONArray
import org.json.JSONObject

/** The preferences of whoever is watching (Profiles.kt), as the tablet/phone app edits them: add or remove an entry. */
object Prefs {
    // simple lists of words or titles in profile.json
    private val LISTS = listOf("favourite_titles", "kids_titles", "like_words", "dislike_words")

    fun view(): JSONObject {
        val p = Files.profile()
        val out = JSONObject()
        out.put("priority_titles", JSONArray(p.optJSONObject("priority_titles")?.keys()?.asSequence()?.toList() ?: emptyList<String>()))
        out.put("sports_teams", JSONArray(p.optJSONObject("sports_teams")?.keys()?.asSequence()?.toList() ?: emptyList<String>()))
        for (k in LISTS) out.put(k, p.optJSONArray(k) ?: JSONArray())
        out.put("profile", Profiles.active().json())         // whose preferences these are
        return out
    }

    private fun JSONObject.removeIgnoringCase(key: String) {
        keys().asSequence().toList().filter { it.equals(key, ignoreCase = true) }.forEach { remove(it) }
    }

    @Synchronized fun change(req: JSONObject): JSONObject {
        val field = req.optString("field")
        val add = req.optString("op") == "add"
        val value = req.optString("value").trim().replace(Regex("\\s+"), " ").take(60)
        if (value.isEmpty()) return JSONObject().put("ok", false).put("message", "Type something first.")
        val p = Files.profile()
        when (field) {
            "priority_titles" -> {
                val o = p.optJSONObject(field) ?: JSONObject().also { p.put(field, it) }
                o.removeIgnoringCase(value)
                if (add) o.put(value, "★ top favourite")
            }
            "sports_teams" -> {                     // "Sports" in the app: sports and teams you follow
                val o = p.optJSONObject(field) ?: JSONObject().also { p.put(field, it) }
                o.removeIgnoringCase(value)
                if (add) o.put(value, JSONArray(listOf(value.lowercase())))
            }
            in LISTS -> {
                val list = (p.optJSONArray(field)?.strings() ?: emptyList()).filterNot { it.equals(value, ignoreCase = true) }.toMutableList()
                if (add) list += value
                p.put(field, JSONArray(list))
            }
            else -> return JSONObject().put("ok", false).put("message", "Unknown preference.")
        }
        Profiles.saveTaste(field, p.get(field))
        Engine.requestRank()                       // picks reflect the change within a second or two
        return view().put("ok", true).put("message", if (add) "Added \"$value\"." else "Removed \"$value\".")
    }
}
