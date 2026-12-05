package tv.smartchannel

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection

/**
 * Passes the TV service's streams to the player page. A browser can't fetch them itself (other site, often plain
 * http), and the service usually allows one stream at a time, so exactly one upstream connection is kept open and the
 * old one is closed the moment the channel changes.
 *
 * Playlists (HLS) are fetched here too, with every link in them swapped for a local one (/hls/<seq>/<id>), so the
 * page only ever sees this computer's addresses and nothing else can be fetched through it.
 */
object Relay {
    private var seq = 0
    private val ids = LinkedHashMap<Int, String>()
    private val back = HashMap<String, Int>()
    private var nextId = 1
    @Volatile private var upstream: HttpURLConnection? = null

    /** A new stream: forget the old one's links. */
    @Synchronized fun reset(s: Int, url: String?) {
        seq = s; ids.clear(); back.clear(); nextId = 1
        if (url != null) { ids[0] = url; back[url] = 0 }
    }

    @Synchronized private fun lookup(s: Int, id: Int): String? = if (s == seq) ids[id] else null

    @Synchronized private fun idFor(url: String): Int = back.getOrPut(url) {
        val i = nextId++
        ids[i] = url
        // a live playlist names new pieces every few seconds: keep the last few thousand
        while (ids.size > 3000) { val (k, v) = ids.entries.first { it.key != 0 }; ids.remove(k); back.remove(v) }
        i
    }

    fun closeUpstream() { upstream?.let { upstream = null; runCatching { it.disconnect() } } }

    private fun gone(out: OutputStream) = Host.send(out, 410, "text/plain", "That stream has finished.".toByteArray())

    /** Reads until there are at least [min] bytes (or the stream ends). */
    private fun readAtLeast(inp: InputStream, buf: ByteArray, min: Int): Int {
        var n = 0
        while (n < min) { val k = inp.read(buf, n, buf.size - n); if (k < 0) break; n += k }
        return n
    }

    private fun isPlaylist(type: String?, buf: ByteArray, n: Int): Boolean {
        val t = (type ?: "").lowercase()
        if ("mpegurl" in t) return true
        val head = String(buf, 0, minOf(n, 16), Charsets.ISO_8859_1).trimStart('﻿', ' ', '\r', '\n', 'ï', '»', '¿')
        return head.startsWith("#EXTM3U")
    }

    /** /stream/<seq>: the plain (MPEG-TS) stream, passed through as it arrives. */
    fun ts(s: Int, out: OutputStream) {
        val url = lookup(s, 0) ?: return gone(out)
        closeUpstream()
        val c = try { Net.open(url, timeoutMs = 20_000).also { upstream = it } } catch (e: IOException) { return Host.send(out, 502, "text/plain", "${e.message}".toByteArray()) }
        try {
            val code = c.responseCode
            if (code !in 200..299) return Host.send(out, 502, "text/plain", "The TV service answered $code.".toByteArray())
            val inp = c.inputStream
            val buf = ByteArray(64 * 1024)
            var n = readAtLeast(inp, buf, 188)
            if (isPlaylist(c.contentType, buf, n)) {          // it's a playlist after all: play it through the proxy
                DesktopPlayer.switchToHls(s)
                return Host.json(out, JSONObject().put("kind", "hls"), 409)
            }
            Host.head(out, 200, "video/mp2t")
            while (n >= 0) {
                if (n > 0) { out.write(buf, 0, n); out.flush() }
                if (DesktopPlayer.seq != s) break
                n = inp.read(buf)
            }
        } catch (e: IOException) {
            // the page moved on, or the service dropped it: either way, done
        } finally {
            if (upstream === c) upstream = null
            runCatching { c.disconnect() }
        }
    }

    private val URI_ATTR = Regex("URI=\"([^\"]+)\"")

    /** /hls/<seq>/<id>: a playlist (with its links made local) or one piece of video. */
    fun hls(s: Int, id: Int, out: OutputStream) {
        val url = lookup(s, id) ?: return gone(out)
        val c = try { Net.open(url, timeoutMs = 20_000) } catch (e: IOException) { return Host.send(out, 502, "text/plain", "${e.message}".toByteArray()) }
        try {
            val code = c.responseCode
            if (code !in 200..299) return Host.send(out, 502, "text/plain", "The TV service answered $code.".toByteArray())
            val inp = c.inputStream
            val buf = ByteArray(64 * 1024)
            val n = readAtLeast(inp, buf, 16)
            if (isPlaylist(c.contentType, buf, n)) {
                val bytes = java.io.ByteArrayOutputStream().apply { write(buf, 0, maxOf(n, 0)); inp.copyTo(this) }.toByteArray()
                val base = c.url.toString()              // where it ended up, after any redirects
                val text = String(bytes, Charsets.UTF_8).lines().joinToString("\n") { line ->
                    val t = line.trim()
                    when {
                        t.isEmpty() -> line
                        t.startsWith("#") -> URI_ATTR.replace(line) { m -> "URI=\"${local(s, base, m.groupValues[1])}\"" }
                        else -> local(s, base, t)
                    }
                }
                Host.send(out, 200, "application/vnd.apple.mpegurl", text.toByteArray())
            } else {
                val len = c.contentLengthLong
                Host.head(out, 200, c.contentType ?: "video/mp2t", len)
                if (n > 0) out.write(buf, 0, n)
                inp.copyTo(out, 64 * 1024)
                out.flush()
            }
        } catch (e: IOException) {
        } finally { runCatching { c.disconnect() } }
    }

    private fun local(s: Int, base: String, link: String): String {
        val abs = runCatching { java.net.URI(base).resolve(link.replace(" ", "%20")).toString() }.getOrNull()
            ?: runCatching { java.net.URL(java.net.URL(base), link).toString() }.getOrDefault(link)
        return "/hls/$s/${idFor(abs)}"
    }
}
