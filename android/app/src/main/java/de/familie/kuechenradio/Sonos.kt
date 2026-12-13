package de.familie.kuechenradio

import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

data class Speaker(
    val name: String,
    val ip: String,
    val uuid: String,
    val coordinatorIp: String,
    val group: String,
) {
    val isCoordinator get() = ip == coordinatorIp
}

data class SonosStatus(val state: String, val station: String, val title: String, val volume: Int?)

/** Steuerung von Sonos-Lautsprechern über UPnP/SOAP (Port 1400) – funktioniert mit S1-Geräten. */
object Sonos {
    private const val TAG = "Sonos"
    private const val AVT_PATH = "/MediaRenderer/AVTransport/Control"
    private const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RC_PATH = "/MediaRenderer/RenderingControl/Control"
    private const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"
    private const val ZGT_PATH = "/ZoneGroupTopology/Control"
    private const val ZGT = "urn:schemas-upnp-org:service:ZoneGroupTopology:1"

    // ---------- Suche im Netz (SSDP) ----------
    fun discover(timeoutMs: Int = 3000): Set<String> {
        val found = LinkedHashSet<String>()
        val msg = ("M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 1\r\n" +
            "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n").toByteArray()
        try {
            DatagramSocket().use { sock ->
                sock.soTimeout = 500
                val group = InetAddress.getByName("239.255.255.250")
                repeat(3) { sock.send(DatagramPacket(msg, msg.size, group, 1900)) }
                val end = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        sock.receive(p)
                        val text = String(p.data, 0, p.length)
                        if (text.contains("Sonos", ignoreCase = true) || text.contains("ZonePlayer")) {
                            p.address?.hostAddress?.let { found.add(it) }
                        }
                    } catch (_: SocketTimeoutException) {
                        if (found.isNotEmpty()) break
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Suche fehlgeschlagen", e)
        }
        return found
    }

    /** Liest alle Lautsprecher und Gruppen über einen beliebigen erreichbaren Lautsprecher aus. */
    fun topology(ip: String): List<Speaker> {
        val xml = tag(soap(ip, ZGT_PATH, ZGT, "GetZoneGroupState", emptyList()), "ZoneGroupState")
        val result = ArrayList<Speaker>()
        val groupRe = Regex("<ZoneGroup\\s([^>]*)>(.*?)</ZoneGroup>", RegexOption.DOT_MATCHES_ALL)
        val memberRe = Regex("<ZoneGroupMember\\s([^>]*?)/?>")
        for (g in groupRe.findAll(xml)) {
            val coordUuid = attrs(g.groupValues[1])["Coordinator"] ?: ""
            val members = memberRe.findAll(g.groupValues[2]).map { attrs(it.groupValues[1]) }
                .filter { it["Invisible"] != "1" }.toList()
            val ipOf = { m: Map<String, String> -> Regex("//([^:/]+)").find(m["Location"] ?: "")?.groupValues?.get(1) ?: "" }
            val coord = members.firstOrNull { it["UUID"] == coordUuid }
            val coordIp = coord?.let(ipOf) ?: ""
            val groupName = members.joinToString(" + ") { it["ZoneName"] ?: "?" }
            for (m in members) {
                val mip = ipOf(m)
                if (mip.isEmpty()) continue
                result.add(Speaker(m["ZoneName"] ?: mip, mip, m["UUID"] ?: "", coordIp.ifEmpty { mip }, groupName))
            }
        }
        return result.sortedBy { it.name.lowercase() }
    }

    // ---------- Wiedergabe ----------
    fun playRadio(ip: String, uri: String, title: String) {
        val meta = "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" " +
            "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">" +
            "<item id=\"R:0/0/0\" parentID=\"R:0/0\" restricted=\"true\">" +
            "<dc:title>${esc(title)}</dc:title>" +
            "<upnp:class>object.item.audioItem.audioBroadcast</upnp:class>" +
            "<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">SA_RINCON65031_</desc>" +
            "</item></DIDL-Lite>"
        soap(ip, AVT_PATH, AVT, "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURI" to uri, "CurrentURIMetaData" to meta))
        play(ip)
    }

    fun play(ip: String) { soap(ip, AVT_PATH, AVT, "Play", listOf("InstanceID" to "0", "Speed" to "1")) }
    fun pause(ip: String) { soap(ip, AVT_PATH, AVT, "Pause", listOf("InstanceID" to "0")) }
    fun stop(ip: String) { soap(ip, AVT_PATH, AVT, "Stop", listOf("InstanceID" to "0")) }

    fun getVolume(ip: String): Int =
        tag(soap(ip, RC_PATH, RC, "GetVolume", listOf("InstanceID" to "0", "Channel" to "Master")), "CurrentVolume").toIntOrNull() ?: 0

    fun setVolume(ip: String, volume: Int) {
        soap(ip, RC_PATH, RC, "SetVolume",
            listOf("InstanceID" to "0", "Channel" to "Master", "DesiredVolume" to volume.coerceIn(0, 100).toString()))
    }

    fun status(coordIp: String, speakerIp: String): SonosStatus {
        val state = tag(soap(coordIp, AVT_PATH, AVT, "GetTransportInfo", listOf("InstanceID" to "0")), "CurrentTransportState")
        val mediaMeta = tag(soap(coordIp, AVT_PATH, AVT, "GetMediaInfo", listOf("InstanceID" to "0")), "CurrentURIMetaData")
        val trackMeta = tag(soap(coordIp, AVT_PATH, AVT, "GetPositionInfo", listOf("InstanceID" to "0")), "TrackMetaData")
        val station = tag(mediaMeta, "dc:title")
        var title = tag(trackMeta, "r:streamContent")
        if (title.isEmpty()) title = tag(trackMeta, "dc:title")
        if (title.startsWith("x-") || title.startsWith("http") || title.equals(station, true) || title == "NOT_IMPLEMENTED") title = ""
        val volume = try { getVolume(speakerIp) } catch (_: Exception) { null }
        return SonosStatus(state, station, title, volume)
    }

    // ---------- SOAP ----------
    fun soap(ip: String, path: String, service: String, action: String, args: List<Pair<String, String>>): String {
        val body = StringBuilder()
            .append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            .append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            .append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
            .append("<u:$action xmlns:u=\"$service\">")
        for ((k, v) in args) body.append("<$k>").append(esc(v)).append("</$k>")
        body.append("</u:$action></s:Body></s:Envelope>")
        val conn = URL("http://$ip:1400$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 4000
            conn.readTimeout = 8000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPACTION", "\"$service#$action\"")
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            } catch (e: IOException) {
                throw IOException("Sonos ($ip) nicht erreichbar – ist sie eingeschaltet und im selben WLAN?")
            }
            val code = conn.responseCode
            val stream = if (code < 400) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code >= 400) {
                val err = Regex("<errorCode>(\\d+)</errorCode>").find(text)?.groupValues?.get(1) ?: code.toString()
                throw IOException("Sonos meldet Fehler $err bei $action")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    fun tag(xml: String, name: String): String =
        Regex("<$name(?:\\s[^>]*)?>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.let(::unesc) ?: ""

    private fun attrs(s: String): Map<String, String> =
        Regex("([\\w:]+)=\"([^\"]*)\"").findAll(s).associate { it.groupValues[1] to unesc(it.groupValues[2]) }

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun unesc(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")

    /** Eigene IP-Adresse, über die der Lautsprecher dieses Handy erreicht. */
    fun localIpFor(target: String): String = DatagramSocket().use {
        it.connect(InetAddress.getByName(target), 1400)
        it.localAddress.hostAddress ?: "127.0.0.1"
    }
}
