package de.devteck.aeroxchat.security

import org.json.JSONObject

/** Die gespeicherte App-PIN und Notfall-PIN. Ab 2.14.1 sind die Hashes an [PinKey] gebunden (Kennzeichen "ks" und "emKs"). */
class PinRecord(val json: JSONObject = JSONObject()) {

    enum class Check { OK, WRONG, UNAVAILABLE }

    /** Die Namen der Felder einer PIN in der Datei. */
    enum class Slot(val salt: String, val hash: String, val iter: String, val len: String, val bound: String) {
        NORMAL("salt", "hash", "iter", "len", "ks"),
        EMERGENCY("emSalt", "emHash", "emIter", "emLen", "emKs");

        val fields get() = listOf(salt, hash, iter, len, bound)
    }

    fun has(slot: Slot): Boolean = json.optString(slot.hash, "").isNotBlank()

    fun set(slot: Slot, pin: String, iterations: Int = PinHasher.DEFAULT_ITERATIONS) {
        val h = PinHasher.hash(pin, iterations)
        clear(slot)
        json.put(slot.salt, h.saltB64)
        json.put(slot.hash, h.hashB64)
        json.put(slot.iter, h.iterations)
        json.put(slot.len, pin.length)
        bindAll()
    }

    fun clear(slot: Slot) = slot.fields.forEach { json.remove(it) }

    fun copy(slot: Slot, to: PinRecord) = slot.fields.forEach { k -> if (json.has(k)) to.json.put(k, json.get(k)) }

    /**
     * Bindet Hashes früherer Versionen, die PIN selbst ist dafür nicht nötig. true: etwas geändert, also speichern.
     * Geht es gerade nicht, bleibt alles wie bisher gültig und der nächste Start versucht es wieder.
     */
    fun bindAll(): Boolean {
        val open = Slot.entries.filter { has(it) && !json.optBoolean(it.bound) }
        if (open.isEmpty()) return false
        return try {
            val create = Slot.entries.none { has(it) && json.optBoolean(it.bound) }
            val bound = open.associateWith { PinKey.bind(json.getString(it.hash), create) }
            // Gegenprobe mit dem neu geladenen Schlüssel: Danach ist der alte Hash weg.
            if (bound.any { (slot, value) -> PinKey.bind(json.getString(slot.hash)) != value }) return false
            bound.forEach { (slot, value) -> json.put(slot.hash, value).put(slot.bound, true) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun check(slot: Slot, entered: String): Check {
        if (!has(slot)) return Check.WRONG
        val stored = PinHasher.Hashed(json.optString(slot.salt, ""), json.optString(slot.hash, ""), json.optInt(slot.iter, PinHasher.DEFAULT_ITERATIONS))
        val ok = if (!json.optBoolean(slot.bound)) PinHasher.verify(entered, stored) else {
            // Außerhalb des try: Kaputte Angaben sind eine falsche PIN, nur ein stummer Keystore nicht.
            val hash = PinHasher.rehash(entered, stored) ?: return Check.WRONG
            val value = try { PinKey.bind(hash) } catch (_: Exception) { return Check.UNAVAILABLE }
            java.security.MessageDigest.isEqual(value.toByteArray(), stored.hashB64.toByteArray())
        }
        return if (ok) Check.OK else Check.WRONG
    }
}
