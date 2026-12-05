package tv.smartchannel

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * First-run setup (the product edition): checks the TV service details typed on the setup page, then writes
 * config.json and a starting profile.json from the household's answers. The guide is loaded straight after.
 */
object Setup {
    private fun ok(msg: String) = JSONObject().put("ok", true).put("message", msg)
    private fun fail(msg: String) = JSONObject().put("ok", false).put("message", msg)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** A neutral starting profile, before the household has answered anything. */
    fun defaultProfile(): JSONObject = JSONObject()
        .put("priority_titles", JSONObject()).put("favourite_titles", JSONArray()).put("kids_titles", JSONArray())
        .put("kids_windows", JSONObject().put("weekday", JSONArray()).put("weekend", JSONArray()))
        .put("liked_genres", JSONArray()).put("like_words", JSONArray())
        .put("dislike_words", JSONArray(listOf("teleshopping", "infomercial", "paid programming", "shopping", "lottery", "horoscope")))
        .put("avoid_news", false).put("min_year", 0).put("movies", JSONObject().put("min_quality", 4))
        .put("seasons", JSONObject().put("christmas", JSONArray(listOf("12-01", "12-27"))))
        .put("sports_teams", JSONObject()).put("sports", JSONArray()).put("countries", JSONArray())
        .put("region_weight", JSONObject().put("?", 1.0)).put("min_minutes_left", 10)

    /** "myserver.tv:8080/" or a pasted "http://myserver.tv:8080/player_api.php?..." both become "http://myserver.tv:8080". */
    fun cleanServer(s: String): String {
        var v = s.trim()
        if (v.isEmpty()) return v
        if (!v.contains("://")) v = "http://$v"
        v = v.substringBefore('?')
        for (tail in listOf("/player_api.php", "/get.php", "/xmltv.php", "/panel_api.php")) if (v.endsWith(tail, ignoreCase = true)) v = v.dropLast(tail.length)
        return v.trimEnd('/')
    }

    /** The config.json for what was typed in. Throws IllegalArgumentException (with a readable message) if something's missing. */
    fun configFrom(p: JSONObject): JSONObject {
        if (p.optString("type") == "m3u") {
            val link = p.optString("playlist").trim()
            // a provider's "get.php?username=...&password=..." playlist is really an Xtream login: use that (categories, guide)
            Regex("^(https?://[^/?#]+)/get\\.php\\?(.*)$", RegexOption.IGNORE_CASE).find(link)?.let { m ->
                val q = m.groupValues[2].split('&').associate {
                    it.substringBefore('=').lowercase() to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("") }
                val u = q["username"]; val pw = q["password"]
                if (!u.isNullOrEmpty() && !pw.isNullOrEmpty())
                    return JSONObject().put("type", "xtream").put("server", m.groupValues[1]).put("username", u).put("password", pw)
            }
            require(link.startsWith("http://", true) || link.startsWith("https://", true)) { "The playlist link should start with http:// or https://." }
            val epg = p.optString("epg").trim()
            require(epg.isEmpty() || epg.startsWith("http://", true) || epg.startsWith("https://", true)) { "The guide link should start with http:// or https://." }
            return JSONObject().put("type", "m3u").put("playlist", link).put("epg", epg)
        }
        val server = cleanServer(p.optString("server"))
        val user = p.optString("username").trim()
        var password = p.optString("password")
        // changing other details later: an empty password box keeps the saved one
        if (password.isEmpty() && Files.configured()) password = Files.config().optString("password")
        require(server.isNotEmpty() && user.isNotEmpty() && password.isNotEmpty()) { "Fill in the server, username and password." }
        return JSONObject().put("type", "xtream").put("server", server).put("username", user).put("password", password)
    }

    /** Tries the TV service: {ok, message}. */
    fun check(p: JSONObject): JSONObject = try {
        val c = configFrom(p)
        if (c.optString("type") == "m3u") checkPlaylist(c) else checkXtream(c)
    } catch (e: IllegalArgumentException) { fail(e.message ?: "Something's missing.") }
    catch (e: java.net.UnknownHostException) { fail("Couldn't find that server. Check the address.") }
    catch (e: java.net.SocketTimeoutException) { fail("The server didn't answer. Check the address, or try again.") }
    catch (e: Exception) { fail("Couldn't reach it (${e.message ?: e.javaClass.simpleName}).") }

    private fun checkXtream(c: JSONObject): JSONObject {
        val conn = Net.open(c.getString("server") + "/player_api.php?username=" + enc(c.getString("username")) +
            "&password=" + enc(c.getString("password")), timeoutMs = 20_000)
        val code = conn.responseCode
        if (code == 401 || code == 403) return fail("The username or password wasn't accepted.")
        if (code != 200) return fail("The server answered with an error ($code). Check the server address.")
        val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val info = runCatching { JSONObject(body).optJSONObject("user_info") }.getOrNull()
            ?: return fail("That doesn't look like an IPTV login server. Check the address.")
        if (info.optInt("auth", 0) != 1) return fail("The username or password wasn't accepted.")
        val status = info.optString("status")
        if (status.isNotEmpty() && !status.equals("Active", ignoreCase = true)) return fail("The account isn't active (it says \"$status\").")
        val exp = info.optString("exp_date").toLongOrNull()
        val until = if (exp != null && exp > 0) " It runs until ${java.time.Instant.ofEpochSecond(exp).atZone(T.LT).toLocalDate()}." else ""
        return ok("Logged in.$until")
    }

    private fun firstBytes(url: String, n: Int = 8192): ByteArray? {
        val conn = Net.open(url, timeoutMs = 20_000)
        if (conn.responseCode != 200) return null
        return conn.inputStream.use { s ->
            val b = ByteArray(n); var got = 0
            while (got < n) { val k = s.read(b, got, n - got); if (k < 0) break; got += k }
            b.copyOf(got)
        }
    }

    private fun checkPlaylist(c: JSONObject): JSONObject {
        val head = firstBytes(c.getString("playlist"))?.toString(Charsets.UTF_8) ?: return fail("The playlist link answered with an error.")
        if (!head.contains("#EXTM3U") && !head.contains("#EXTINF")) return fail("That link doesn't look like a playlist (M3U).")
        val epg = c.optString("epg")
        if (epg.isNotEmpty()) {
            val g = firstBytes(epg, 2048) ?: return fail("The guide link answered with an error.")
            val gz = g.size >= 2 && g[0] == 0x1f.toByte() && g[1] == 0x8b.toByte()
            if (!gz && !g.toString(Charsets.UTF_8).contains("<tv")) return fail("The guide link doesn't look like a TV guide (XMLTV).")
        }
        val noGuide = epg.isEmpty() && !Regex("url-tvg|x-tvg-url").containsMatchIn(head)
        return ok("Playlist found." + if (noGuide) " Add a guide link too: Smart Channel needs a guide to know what's on." else "")
    }

    // the setup page's taste choices -> the picker's genres, and words to look for in titles and descriptions
    private val TASTES = mapOf(
        "drama" to (listOf("drama") to listOf("drama")),
        "period" to (listOf("period drama") to listOf("period drama", "costume drama")),
        "comedy" to (listOf("comedy", "sitcom") to listOf("comedy", "sitcom")),
        "reality" to (listOf("reality", "competition") to listOf("reality", "competition")),
        "quiz" to (listOf("quiz/game show") to listOf("quiz", "game show")),
        "property" to (listOf("property/building/renovation") to listOf("renovation", "property", "makeover", "dream home", "self-build")),
        "cooking" to (listOf("cooking") to listOf("cooking", "bake off", "chef")),
        "documentary" to (listOf("documentary") to listOf("documentary")),
        "nature" to (listOf("nature") to listOf("wildlife", "nature")),
        "history" to (listOf("history") to listOf("history")),
        "crime" to (listOf("crime", "thriller") to listOf("crime", "detective", "murder mystery")),
        "scifi" to (listOf("sci-fi", "fantasy") to listOf("sci-fi", "science fiction", "fantasy")),
        "music" to (listOf("music") to listOf("music", "concert")),
        "sport" to (listOf("sport") to emptyList()),
    )

    private fun csv(s: String) = s.split(',', ';', '\n').map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.distinct().take(40)

    /** profile.json from the setup page's answers. */
    fun profileFrom(t: JSONObject): JSONObject {
        val p = defaultProfile()
        val chosen = t.optJSONArray("genres")?.strings() ?: emptyList()
        p.put("liked_genres", JSONArray(chosen.flatMap { TASTES[it]?.first ?: emptyList() }.distinct()))
        p.put("like_words", JSONArray(chosen.flatMap { TASTES[it]?.second ?: emptyList() }.distinct()))
        p.put("favourite_titles", JSONArray(csv(t.optString("favourites"))))
        p.put("sports_teams", JSONObject().apply { for (s in csv(t.optString("sports"))) put(s, JSONArray(listOf(s.lowercase()))) })
        if ("sport" in chosen) p.put("sports", JSONArray(listOf("live", "football", "premier league")))
        p.put("avoid_news", t.optBoolean("avoid_news", true))
        p.put("min_year", t.optInt("min_year", 0))
        if (t.optBoolean("kids")) p.put("kids_windows", JSONObject()
            .put("weekday", JSONArray().put(JSONArray(listOf("07:00", "08:00"))).put(JSONArray(listOf("15:00", "19:30"))))
            .put("weekend", JSONArray().put(JSONArray(listOf("07:00", "19:30")))))
        // countries in the order chosen: the first counts most
        val countries = (t.optJSONArray("countries")?.strings() ?: emptyList()).map { it.uppercase() }.distinct()
        p.put("countries", JSONArray(countries))
        val weights = JSONObject().put("?", 1.0)
        countries.forEachIndexed { i, c -> for (code in Pool.codesFor(c)) weights.put(code, maxOf(0.4, 1.0 - 0.2 * i)) }
        p.put("region_weight", weights)
        return p
    }

    /** Saves the TV service (and, the first time, the household's answers). The caller then loads the guide. */
    fun apply(p: JSONObject): JSONObject {
        val chk = check(p)
        if (!chk.optBoolean("ok")) return chk
        Files.saveConfig(configFrom(p))
        p.optJSONObject("tastes")?.let { Files.saveProfile(profileFrom(it)) }
        // a new service means new channels: the old downloads are of no use
        for (f in listOf("get_live_categories.json", "get_live_streams.json", "epg.xml", "playlist.m3u")) File(Files.dir, f).delete()
        Engine.db.setMeta("refreshed", null)
        return ok("All set. Loading your channels…")
    }

    /** What the setup page and the TV need to show: whether setup is needed, and how loading is going. */
    fun status(): JSONObject {
        val channels = runCatching { Engine.db.readableDatabase.rawQuery("SELECT COUNT(*) FROM channels", null).use { if (it.moveToFirst()) it.getInt(0) else 0 } }.getOrDefault(0)
        val c = if (Files.configured()) runCatching { Files.config() }.getOrNull() else null
        return JSONObject().put("product", BuildConfig.PRODUCT).put("configured", c != null)
            .put("ready", c != null && channels > 0 && Engine.db.meta("refreshed") != null)
            .put("loading", SmartService.refreshing).put("channels", channels).put("address", boxAddress())
            .put("service", c?.let { JSONObject().put("type", it.optString("type", "xtream")).put("server", it.optString("server"))
                .put("username", it.optString("username")).put("playlist", it.optString("playlist")).put("epg", it.optString("epg")) } ?: JSONObject.NULL)
            .put("progress", synchronized(Engine.log) { Engine.log.lastOrNull { "download" in it || "channels kept" in it || "guide" in it } ?: "" })
    }

    /** The address to type on a phone: this box on the home network. */
    fun boxAddress(): String {
        val ip = runCatching {
            val cm = Engine.app.getSystemService(android.net.ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }?.firstOrNull { it is java.net.Inet4Address }?.hostAddress
        }.getOrNull()
        return "http://${ip ?: "this-box"}:${SmartService.port}/"
    }
}
