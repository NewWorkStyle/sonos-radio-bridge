package de.familie.kuechenradio

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Speichert Sender (Favoriten + zuletzt gehört) und Einstellungen
 * in einer JSON-Datei im App-Speicher – gleiches Format wie die Python-Bridge.
 */
class StationStore(private val file: File) {
    private val lock = Any()
    private val stations = LinkedHashMap<String, JSONObject>()
    private var settings = JSONObject()

    init {
        if (file.exists()) {
            try {
                val root = JSONObject(file.readText())
                val st = root.optJSONObject("stations") ?: JSONObject()
                for (key in st.keys()) stations[key] = st.getJSONObject(key)
                settings = root.optJSONObject("settings") ?: JSONObject()
            } catch (_: Exception) {}
        } else {
            add("WDR 2", "http://wdr-wdr2-$DEFAULT_WDR2_REGION.icecast.wdr.de/wdr/wdr2/$DEFAULT_WDR2_REGION/mp3/128/stream.mp3", favorite = true)
            add("Klassik Radio", "http://stream.klassikradio.de/live/mp3-192/stream.klassikradio.de", favorite = true)
        }
    }

    private fun save() {
        val st = JSONObject()
        for ((k, v) in stations) st.put(k, v)
        val root = JSONObject().put("stations", st).put("settings", settings)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(root.toString(2))
        tmp.renameTo(file)
    }

    private fun nextOrder(): Int =
        (stations.values.filter { it.optBoolean("favorite") }.maxOfOrNull { it.optInt("order", 0) } ?: -1) + 1

    fun add(name: String, url: String, favicon: String = "", favorite: Boolean = false): JSONObject = synchronized(lock) {
        val id = makeId(url)
        val st = stations[id] ?: JSONObject()
        if (favorite && !st.optBoolean("favorite")) st.put("order", nextOrder())
        st.put("id", id)
        st.put("name", name.ifBlank { st.optString("name", url) })
        st.put("url", url)
        st.put("favicon", favicon.ifBlank { st.optString("favicon", "") })
        st.put("favorite", favorite || st.optBoolean("favorite"))
        st.put("last_played", st.optLong("last_played", 0))
        stations[id] = st
        save()
        JSONObject(st.toString())
    }

    fun get(id: String): JSONObject? = synchronized(lock) { stations[id]?.let { JSONObject(it.toString()) } }

    fun touch(id: String) = synchronized(lock) {
        stations[id]?.put("last_played", System.currentTimeMillis() / 1000)
        save()
    }

    fun update(id: String, favorite: Boolean?, name: String?): JSONObject? = synchronized(lock) {
        val st = stations[id] ?: return null
        if (favorite != null) {
            if (favorite && !st.optBoolean("favorite")) st.put("order", nextOrder())
            st.put("favorite", favorite)
        }
        if (!name.isNullOrBlank()) st.put("name", name.trim())
        save()
        JSONObject(st.toString())
    }

    fun reorder(ids: List<String>) = synchronized(lock) {
        ids.forEachIndexed { i, id -> stations[id]?.put("order", i) }
        save()
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val removed = stations.remove(id) != null
        if (removed) save()
        removed
    }

    fun listing(): JSONObject = synchronized(lock) {
        val all = stations.values.map { JSONObject(it.toString()) }
        val favs = all.filter { it.optBoolean("favorite") }
            .sortedWith(compareBy({ it.optInt("order", 9999) }, { it.optString("name").lowercase() }))
        val recent = all.filter { !it.optBoolean("favorite") && it.optLong("last_played") > 0 }
            .sortedByDescending { it.optLong("last_played") }.take(15)
        JSONObject().put("favorites", JSONArray(favs)).put("recent", JSONArray(recent))
    }

    var sonosIp: String
        get() = synchronized(lock) { settings.optString("sonos_ip", "") }
        set(value) = synchronized(lock) { settings.put("sonos_ip", value.trim()); save() }

    companion object {
        // Voreingestellte WDR-2-Region (in der App über die Sendersuche änderbar)
        const val DEFAULT_WDR2_REGION = "suedwestfalen"

        fun makeId(url: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(url.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(10)
        }
    }
}
