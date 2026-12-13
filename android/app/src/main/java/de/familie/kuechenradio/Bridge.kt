package de.familie.kuechenradio

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Bietet dieselbe HTTP-Schnittstelle wie die Python-Bridge (bridge.py),
 * damit die Web-Oberflächen (index.html, kueche.html) unverändert laufen.
 */
class Bridge(private val context: Context, private val store: StationStore, private val port: Int) {
    private val tag = "Bridge"
    @Volatile private var speakerCache: List<Speaker> = emptyList()
    @Volatile private var speakerCacheTime = 0L

    class HlsStream : Exception()

    fun handle(req: Request, out: OutputStream) {
        try {
            val stream = Regex("^/stream/([0-9a-f]+)(?:\\.\\w+)?$").find(req.path)
            when {
                stream != null -> handleStream(req, stream.groupValues[1], out)
                req.path == "/" || req.path == "/index.html" -> asset(out, "index.html")
                req.path == "/kueche" || req.path == "/kueche.html" -> asset(out, "kueche.html")
                req.path.startsWith("/api/") -> api(req, out)
                else -> json(out, 404, JSONObject().put("error", "Nicht gefunden"))
            }
        } catch (e: Exception) {
            // Auch Netzwerkfehler (Sonos/Senderverzeichnis nicht erreichbar) als verständliche Meldung zurückgeben
            Log.w(tag, "Fehler bei ${req.method} ${req.path}: ${e.message}")
            try { json(out, 500, JSONObject().put("error", e.message ?: e.toString())) } catch (_: Exception) {}
        }
    }

    // ---------- API ----------
    private fun api(req: Request, out: OutputStream) {
        val body = if (req.body.isNotBlank()) JSONObject(req.body) else JSONObject()
        val stationId = Regex("^/api/stations/([0-9a-f]+)$").find(req.path)?.groupValues?.get(1)
        when {
            req.method == "GET" && req.path == "/api/speakers" ->
                json(out, 200, JSONArray(speakers(req.query["refresh"] == "1").map { speakerJson(it) }))

            req.method == "GET" && req.path == "/api/stations" -> {
                val data = store.listing()
                val host = linkHost(req)
                for (key in listOf("favorites", "recent")) {
                    val arr = data.getJSONArray(key)
                    for (i in 0 until arr.length()) {
                        val s = arr.getJSONObject(i)
                        s.put("bridge_url", streamUrl(host, s.getString("id")))
                    }
                }
                json(out, 200, data)
            }

            req.method == "GET" && req.path == "/api/search" -> {
                val q = req.query["q"]?.trim().orEmpty()
                json(out, 200, if (q.isEmpty()) JSONArray() else search(q, req.query["country"].orEmpty()))
            }

            req.method == "GET" && req.path == "/api/status" -> json(out, 200, status(req.query["ip"].orEmpty()))

            req.method == "GET" && req.path == "/api/settings" ->
                json(out, 200, JSONObject().put("sonos_ip", store.sonosIp))

            req.method == "POST" && req.path == "/api/settings" -> {
                store.sonosIp = body.optString("sonos_ip", "")
                speakerCacheTime = 0
                json(out, 200, JSONObject().put("ok", true))
            }

            req.method == "POST" && req.path == "/api/stations" -> {
                val url = body.optString("url").trim()
                if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(url)) {
                    json(out, 400, JSONObject().put("error", "Bitte eine gültige http(s)-Adresse angeben"))
                } else {
                    json(out, 200, store.add(body.optString("name").trim(), url, body.optString("favicon"), favorite = true))
                }
            }

            req.method == "POST" && req.path == "/api/stations/order" -> {
                val ids = body.optJSONArray("ids") ?: JSONArray()
                store.reorder((0 until ids.length()).map { ids.getString(it) })
                json(out, 200, JSONObject().put("ok", true))
            }

            req.method == "POST" && stationId != null -> {
                val fav = if (body.has("favorite")) body.getBoolean("favorite") else null
                val st = store.update(stationId, fav, body.optString("name", ""))
                if (st != null) json(out, 200, st) else json(out, 404, JSONObject().put("error", "Unbekannter Sender"))
            }

            req.method == "DELETE" && stationId != null ->
                if (store.delete(stationId)) json(out, 200, JSONObject().put("ok", true))
                else json(out, 404, JSONObject().put("error", "Unbekannter Sender"))

            req.method == "POST" && req.path == "/api/play" -> play(body, out)

            req.method == "POST" && req.path == "/api/stop" -> { Sonos.stop(coordinator(body.getString("ip"))); ok(out) }
            req.method == "POST" && req.path == "/api/pause" -> { Sonos.pause(coordinator(body.getString("ip"))); ok(out) }
            req.method == "POST" && req.path == "/api/resume" -> { Sonos.play(coordinator(body.getString("ip"))); ok(out) }
            req.method == "POST" && req.path == "/api/volume" -> {
                val vol = body.getInt("volume").coerceIn(0, 100)
                Sonos.setVolume(body.getString("ip"), vol)
                json(out, 200, JSONObject().put("ok", true).put("volume", vol))
            }

            else -> json(out, 404, JSONObject().put("error", "Nicht gefunden"))
        }
    }

    private fun ok(out: OutputStream) = json(out, 200, JSONObject().put("ok", true))

    // ---------- Lautsprecher ----------
    @Synchronized
    private fun speakers(refresh: Boolean): List<Speaker> {
        if (!refresh && speakerCache.isNotEmpty() && System.currentTimeMillis() - speakerCacheTime < 120_000) return speakerCache
        val candidates = LinkedHashSet<String>()
        store.sonosIp.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { candidates.add(it) }
        candidates.addAll(Sonos.discover())
        speakerCache.forEach { candidates.add(it.ip) }
        for (ip in candidates) {
            try {
                val list = Sonos.topology(ip)
                if (list.isNotEmpty()) {
                    speakerCache = list
                    speakerCacheTime = System.currentTimeMillis()
                    return list
                }
            } catch (e: Exception) {
                Log.w(tag, "Lautsprecher $ip nicht erreichbar: ${e.message}")
            }
        }
        speakerCache = emptyList()
        return emptyList()
    }

    private fun speakerJson(s: Speaker) = JSONObject()
        .put("name", s.name).put("ip", s.ip).put("is_coordinator", s.isCoordinator)
        .put("coordinator_ip", s.coordinatorIp).put("group", s.group)

    private fun coordinator(ip: String): String {
        val cached = speakerCache.firstOrNull { it.ip == ip } ?: speakers(false).firstOrNull { it.ip == ip }
        return cached?.coordinatorIp?.ifEmpty { ip } ?: ip
    }

    private fun play(body: JSONObject, out: OutputStream) {
        val ip = body.optString("ip")
        if (ip.isEmpty()) return json(out, 400, JSONObject().put("error", "Kein Lautsprecher gewählt"))
        val st = if (body.optString("id").isNotEmpty()) {
            store.get(body.getString("id")) ?: return json(out, 404, JSONObject().put("error", "Unbekannter Sender"))
        } else {
            store.add(body.optString("name"), body.getString("url"), body.optString("favicon"))
        }
        val coord = coordinator(ip)
        val uri = streamUrl(Sonos.localIpFor(coord), st.getString("id"))
            .replaceFirst("http://", "x-rincon-mp3radio://")
        Log.i(tag, "Spiele '${st.getString("name")}' auf $coord -> $uri")
        Sonos.playRadio(coord, uri, st.getString("name"))
        store.touch(st.getString("id"))
        json(out, 200, JSONObject().put("ok", true).put("station", st).put("uri", uri))
    }

    private fun status(ip: String): JSONObject {
        if (ip.isEmpty()) return JSONObject()
        val s = Sonos.status(coordinator(ip), ip)
        return JSONObject().put("state", s.state).put("station", s.station).put("title", s.title)
            .put("artist", "").put("volume", s.volume ?: JSONObject.NULL)
    }

    // ---------- Senderverzeichnis ----------
    private fun search(q: String, country: String): JSONArray {
        val params = StringBuilder("name=").append(URLEncoder.encode(q, "UTF-8"))
            .append("&limit=60&hidebroken=true&order=clickcount&reverse=true")
        if (country.isNotEmpty()) params.append("&countrycode=").append(URLEncoder.encode(country, "UTF-8"))
        var lastError: Exception? = null
        for (base in RB_SERVERS) {
            try {
                val conn = URL("$base/json/stations/search?$params").openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 10000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                val text = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                conn.disconnect()
                val data = JSONArray(text)
                val result = JSONArray()
                val seen = HashSet<String>()
                for (i in 0 until data.length()) {
                    val s = data.getJSONObject(i)
                    val url = s.optString("url_resolved").ifBlank { s.optString("url") }.trim()
                    if (url.isEmpty() || !seen.add(url)) continue
                    result.put(JSONObject()
                        .put("name", s.optString("name").trim())
                        .put("url", url)
                        .put("favicon", s.optString("favicon"))
                        .put("country", s.optString("countrycode"))
                        .put("codec", s.optString("codec"))
                        .put("bitrate", s.optInt("bitrate"))
                        .put("tags", s.optString("tags"))
                        .put("https", url.startsWith("https://", ignoreCase = true)))
                }
                return result
            } catch (e: Exception) {
                lastError = e
                Log.w(tag, "radio-browser $base: ${e.message}")
            }
        }
        throw IOException("Senderverzeichnis nicht erreichbar: ${lastError?.message}")
    }

    // ---------- Stream-Proxy ----------
    private fun handleStream(req: Request, id: String, out: OutputStream) {
        val st = store.get(id)
        if (st == null) { HttpServer.writeHead(out, 404, emptyList()); return }
        if (req.method == "HEAD") {
            HttpServer.writeHead(out, 200, listOf("Content-Type" to "audio/mpeg")); return
        }
        val name = st.getString("name")
        Log.i(tag, "Stream-Anfrage von ${req.remote} für '$name'")
        val conn = try {
            openUpstream(st.getString("url"), req.headers["icy-metadata"] == "1", 0)
        } catch (e: HlsStream) {
            Log.w(tag, "'$name' ist ein HLS-Stream – wird in der App nicht unterstützt")
            HttpServer.writeHead(out, 502, emptyList()); return
        } catch (e: Exception) {
            Log.w(tag, "'$name' nicht erreichbar: ${e.message}")
            HttpServer.writeHead(out, 502, emptyList()); return
        }
        try {
            var ctype = conn.contentType ?: "audio/mpeg"
            if (ctype.substringBefore(';').trim().lowercase() in listOf("application/octet-stream", "text/plain", "")) ctype = "audio/mpeg"
            val headers = ArrayList<Pair<String, String>>()
            headers.add("Content-Type" to ctype)
            var hasName = false
            for ((key, values) in conn.headerFields) {
                if (key == null || !key.lowercase().startsWith("icy-")) continue
                if (key.equals("icy-name", true)) hasName = true
                values.firstOrNull()?.let { headers.add(key to it) }
            }
            if (!hasName) headers.add("icy-name" to HttpServer.latin1(name))
            headers.add("Cache-Control" to "no-cache")
            HttpServer.writeHead(out, 200, headers)
            out.flush()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    out.flush()
                }
            }
        } finally {
            conn.disconnect()
            Log.i(tag, "Stream '$name' beendet")
        }
    }

    /** Öffnet den Sender – folgt auch Weiterleitungen von http auf https und löst Playlists auf. */
    private fun openUpstream(url: String, wantMeta: Boolean, depth: Int): HttpURLConnection {
        if (depth > 4) throw IOException("Zu viele verschachtelte Playlists")
        var current = url
        var redirects = 0
        while (true) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("Icy-MetaData", if (wantMeta) "1" else "0")
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location") ?: throw IOException("Weiterleitung ohne Ziel")
                conn.disconnect()
                current = URL(URL(current), location).toString()
                if (++redirects > 8) throw IOException("Zu viele Weiterleitungen")
                continue
            }
            if (code >= 400) { conn.disconnect(); throw IOException("Sender antwortet mit Fehler $code") }
            val ctype = (conn.contentType ?: "").substringBefore(';').trim().lowercase()
            val path = conn.url.path.lowercase()
            if (ctype in PLAYLIST_TYPES || path.endsWith(".pls") || path.endsWith(".m3u") || path.endsWith(".m3u8")) {
                val text = conn.inputStream.use { input ->
                    val buf = ByteArray(256 * 1024)
                    var total = 0
                    while (total < buf.size) {
                        val n = input.read(buf, total, buf.size - total)
                        if (n < 0) break
                        total += n
                    }
                    String(buf, 0, total, Charsets.UTF_8)
                }
                conn.disconnect()
                if (text.contains("#EXT-X-")) throw HlsStream()
                val target = Regex("(?im)^\\s*(?:File\\d+\\s*=\\s*)?(https?://\\S+)").find(text)?.groupValues?.get(1)
                    ?: throw IOException("Playlist enthält keine Stream-Adresse")
                Log.i(tag, "Playlist aufgelöst: $current -> $target")
                return openUpstream(target, wantMeta, depth + 1)
            }
            return conn
        }
    }

    // ---------- Hilfsfunktionen ----------
    private fun streamUrl(host: String, id: String) = "http://$host:$port/stream/$id.mp3"

    private fun linkHost(req: Request): String {
        val host = req.headers["host"]?.substringBeforeLast(':')?.trim('[', ']').orEmpty()
        if (host.isNotEmpty() && host != "localhost" && host != "127.0.0.1") return host
        val target = speakerCache.firstOrNull()?.ip ?: store.sonosIp.ifEmpty { "192.168.0.1" }
        return try { Sonos.localIpFor(target) } catch (_: Exception) { "127.0.0.1" }
    }

    private fun asset(out: OutputStream, name: String) {
        val bytes = context.assets.open(name).use { it.readBytes() }
        HttpServer.writeBody(out, 200, "text/html; charset=utf-8", bytes)
    }

    private fun json(out: OutputStream, status: Int, obj: Any) {
        HttpServer.writeBody(out, status, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))
    }

    companion object {
        const val USER_AGENT = "Kuechenradio/1.0"
        val RB_SERVERS = listOf(
            "https://de1.api.radio-browser.info",
            "https://fi1.api.radio-browser.info",
            "https://de2.api.radio-browser.info",
            "https://all.api.radio-browser.info",
        )
        val PLAYLIST_TYPES = setOf(
            "audio/x-scpls", "audio/scpls", "audio/x-mpegurl", "audio/mpegurl",
            "application/x-mpegurl", "application/vnd.apple.mpegurl", "application/pls+xml",
        )
    }
}
