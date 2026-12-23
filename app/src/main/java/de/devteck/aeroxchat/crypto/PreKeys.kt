package de.devteck.aeroxchat.crypto

import org.json.JSONArray
import org.json.JSONObject

/**
 * Rotierende Empfangsschlüssel (Forward Secrecy, Stufe 1).
 *
 * Alle [ROTATE_MS] entsteht ein neuer Schlüssel. Seine Nummer ist der Erstellzeitpunkt. Absender dürfen ihn
 * [VALID_MS] lang benutzen. Den privaten Teil löscht die App nach [RETAIN_MS]: Gültigkeit plus 7 Tage
 * Warteschlange auf dem Server plus 24 Stunden Outbox plus Reserve. Danach sind mitgeschnittene Nachrichten
 * an diesen Schlüssel auch mit dem Handy in der Hand nicht mehr zu lesen.
 *
 * Reine Funktionen ohne Android, per Unit-Test geprüft.
 */
object PreKeys {
    private const val DAY = 24L * 60 * 60 * 1000
    const val ROTATE_MS = 7 * DAY
    const val VALID_MS = 14 * DAY
    const val RETAIN_MS = 23 * DAY

    /** So lange nach der Umstellung wird der alte feste Schlüssel noch zum Lesen behalten. */
    const val LEGACY_RETAIN_MS = 30 * DAY

    data class PreKey(val id: Long, val publicB64: String, val privateB64: String)

    /**
     * @param since wann die Umstellung auf rotierende Schlüssel war (für das Löschen des alten festen Schlüssels)
     * @param announcedId Nummer des Schlüssels, der allen Kontakten schon geschickt wurde
     */
    data class Ring(val keys: List<PreKey> = emptyList(), val since: Long = 0L, val announcedId: Long = 0L) {
        val current: PreKey? get() = keys.maxByOrNull { it.id }
        fun find(id: Long): PreKey? = keys.firstOrNull { it.id == id }
    }

    /** Wirft zu alte Schlüssel weg und legt bei Bedarf einen neuen an. */
    fun maintain(ring: Ring, now: Long, generate: (Long) -> PreKey): Ring {
        var keys = ring.keys.filter { now - it.id < RETAIN_MS }
        val newest = keys.maxByOrNull { it.id }
        // newest.id > now: Uhr wurde zurückgestellt. Dann nicht bei jedem Aufruf neu erzeugen.
        if (newest == null || now - newest.id >= ROTATE_MS) {
            val id = maxOf(now, (ring.current?.id ?: 0L) + 1)
            keys = keys + generate(id)
        }
        return ring.copy(keys = keys, since = if (ring.since == 0L) now else ring.since)
    }

    /** Darf an den Schlüssel eines Kontakts mit dieser Nummer noch verschlüsselt werden? */
    fun isUsable(preKeyId: Long, now: Long): Boolean = preKeyId > 0L && now < preKeyId + VALID_MS

    fun legacyExpired(ring: Ring, now: Long): Boolean = ring.since > 0L && now - ring.since >= LEGACY_RETAIN_MS

    fun toJson(ring: Ring): String {
        val arr = JSONArray()
        ring.keys.forEach { arr.put(JSONObject().put("id", it.id).put("pub", it.publicB64).put("priv", it.privateB64)) }
        return JSONObject().put("keys", arr).put("since", ring.since).put("announcedId", ring.announcedId).toString()
    }

    fun fromJson(json: String): Ring {
        val o = JSONObject(json)
        val arr = o.getJSONArray("keys")
        val keys = (0 until arr.length()).map {
            val k = arr.getJSONObject(it)
            PreKey(k.getLong("id"), k.getString("pub"), k.getString("priv"))
        }
        return Ring(keys, o.optLong("since", 0L), o.optLong("announcedId", 0L))
    }
}
