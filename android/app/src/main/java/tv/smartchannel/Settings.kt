package tv.smartchannel

import org.json.JSONObject
import java.io.File

/**
 * Keys and choices entered in the tablet app's Settings panel. Kept in the app's private folder on the box;
 * the values are never sent back out (the tablet only learns whether each one is set and working).
 */
object Settings {
    val MODELS = linkedMapOf(
        "claude-opus-5-5" to "Claude Opus 5.5 (best)",
        "claude-sonnet-5-5" to "Claude Sonnet 5.5 (cheaper)",
        "claude-haiku-5-5" to "Claude Haiku 5.5 (cheapest)",
    )
    private val file get() = File(Files.dir, "secrets.json")
    private val checks = JSONObject()          // last test result per key: "ok" or an error message

    private fun load(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
    fun tmdb(): String = load().optString("tmdb")
    fun anthropic(): String = load().optString("anthropic")
    fun model(): String = load().optString("model").takeIf { it in MODELS } ?: "claude-opus-5-5"

    /** The look for the TV and every app: "black" (black and gold, the default), "white" (white and gold), "retro" or
     *  "freakshake" (pearly pinks, clouds and sprinkles, far too much of everything). */
    val THEMES = listOf("black", "white", "retro", "freakshake")
    fun theme(): String = load().optString("theme").takeIf { it in THEMES } ?: "black"

    /** Saves whichever fields were filled in; returns what changed. */
    @Synchronized fun save(p: JSONObject): Set<String> {
        val o = load(); val changed = mutableSetOf<String>()
        for (k in listOf("tmdb", "anthropic", "model", "theme")) {
            val v = p.optString(k).trim()
            if (k == "theme" && v !in THEMES) continue
            if (v.isNotEmpty() && v != o.optString(k)) { o.put(k, v); changed += k }
        }
        if (p.optBoolean("clear_tmdb")) { o.remove("tmdb"); changed += "tmdb" }
        if (p.optBoolean("clear_anthropic")) { o.remove("anthropic"); changed += "anthropic" }
        file.writeText(o.toString())
        return changed
    }

    fun setCheck(k: String, result: String) = synchronized(checks) { checks.put(k, result) }

    fun status(): JSONObject = JSONObject()
        .put("tmdb_set", tmdb().isNotEmpty()).put("anthropic_set", anthropic().isNotEmpty())
        .put("tmdb_check", synchronized(checks) { checks.optString("tmdb") })
        .put("anthropic_check", synchronized(checks) { checks.optString("anthropic") })
        .put("model", model()).put("models", JSONObject(MODELS as Map<*, *>)).put("theme", theme())
        .put("weekly_scan", Engine.db.meta("weekly_scan")?.toLongOrNull()?.let { T.hm(it) + " " + java.time.Instant.ofEpochSecond(it).atZone(T.LT).toLocalDate() } ?: "")
        .put("ai_busy", AiJobs.busy)
}
