package de.familie.kuechenradio

import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/** Eingehende Anfrage. Header-Namen sind klein geschrieben. */
class Request(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: String,
    val remote: String,
)

/**
 * Minimaler HTTP/1.0-Server.
 *
 * Bewusst HTTP/1.0 ohne Chunked-Encoding: Die Verbindung endet mit dem Stream,
 * genau wie bei klassischen Internetradio-Servern. Damit kommen auch alte
 * Sonos-Geräte zurecht.
 */
class HttpServer(private val port: Int, private val handler: (Request, OutputStream) -> Unit) {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        server = s
        Thread({
            while (!s.isClosed) {
                try {
                    val client = s.accept()
                    pool.execute { serve(client) }
                } catch (e: IOException) {
                    if (s.isClosed) break
                }
            }
        }, "http-accept").apply { isDaemon = true }.start()
        Log.i(TAG, "Server läuft auf Port $port")
    }

    fun stop() {
        try { server?.close() } catch (_: IOException) {}
        pool.shutdownNow()
    }

    private fun serve(sock: Socket) {
        try {
            sock.use {
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                val body = if (length > 0) readBytes(input, length).toString(Charsets.UTF_8) else ""
                val target = parts[1]
                val path = target.substringBefore('?')
                val query = parseQuery(target.substringAfter('?', ""))
                sock.soTimeout = 0  // Streams laufen beliebig lange
                val req = Request(parts[0].uppercase(), URLDecoder.decode(path, "UTF-8"), query, headers, body,
                    sock.inetAddress?.hostAddress ?: "?")
                handler(req, sock.getOutputStream())
            }
        } catch (e: IOException) {
            // Client hat die Verbindung beendet – normal bei Streams
        } catch (e: Exception) {
            Log.w(TAG, "Fehler bei Anfrage", e)
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 16_384) throw IOException("Zeile zu lang")
        }
        return buf.toString("ISO-8859-1")
    }

    private fun readBytes(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r == -1) break
            off += r
        }
        return out.copyOf(off)
    }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    companion object {
        private const val TAG = "HttpServer"

        fun writeHead(out: OutputStream, status: Int, headers: List<Pair<String, String>>) {
            val reason = when (status) {
                200 -> "OK"; 400 -> "Bad Request"; 404 -> "Not Found"
                500 -> "Internal Server Error"; 502 -> "Bad Gateway"; else -> "Status"
            }
            val sb = StringBuilder("HTTP/1.0 $status $reason\r\n")
            sb.append("Server: Kuechenradio/1.0\r\n")
            for ((k, v) in headers) sb.append(k).append(": ").append(v.replace("\r", "").replace("\n", " ")).append("\r\n")
            sb.append("Connection: close\r\n\r\n")
            // ISO-8859-1: Header-Bytes der Sender werden unverändert durchgereicht
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        }

        /** Eigener Text (Unicode) als UTF-8-Bytes für einen Header vorbereiten. */
        fun latin1(s: String) = String(s.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)

        fun writeBody(out: OutputStream, status: Int, contentType: String, body: ByteArray) {
            writeHead(out, status, listOf(
                "Content-Type" to contentType,
                "Content-Length" to body.size.toString(),
                "Cache-Control" to "no-store",
            ))
            out.write(body)
            out.flush()
        }
    }
}
