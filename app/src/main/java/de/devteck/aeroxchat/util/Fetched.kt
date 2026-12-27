package de.devteck.aeroxchat.util

import de.devteck.aeroxchat.crypto.SecureFileStore
import org.json.JSONObject
import java.io.File

/**
 * Buch über angekommene Nachrichten. Der Server löscht eine erst, wenn die App sie gespeichert hat und das beim nächsten
 * Abholen mit ihrer Nummer bestätigt. Bis dahin liefert er sie wieder. Die Nummer vergibt der Server, sie sagt nichts aus.
 */
class Fetched(private val dir: File) {
    /** Begonnen und nicht fertig geworden. Steht auch in einer Datei, denn der Grund kann ein Absturz gewesen sein. */
    private val tries: LinkedHashMap<String, Int> by lazy { load() }
    private val done = LinkedHashSet<String>()
    private val open = LinkedHashSet<String>()

    /** false: Nicht verarbeiten, die Nachricht ist schon gespeichert oder scheitert jedes Mal. Bestätigt wird sie trotzdem. */
    @Synchronized
    fun begin(ref: String): Boolean {
        if (ref.isBlank()) return true // Server ohne Bestätigung
        if (ref in done) {
            open.add(ref)
            return false
        }
        val n = (tries[ref] ?: 0) + 1
        if (n > MAX_TRIES) {
            finished(ref)
            return false
        }
        tries[ref] = n
        while (tries.size > MAX_OPEN) tries.remove(tries.keys.first())
        save()
        return true
    }

    /** Nicht an der Nachricht gescheitert, sondern am vollen Speicher: Der Versuch zählt nicht. */
    @Synchronized
    fun postponed(ref: String) {
        val n = tries[ref] ?: return
        if (n > 1) tries[ref] = n - 1 else tries.remove(ref)
        save()
    }

    /** Verarbeitet und gespeichert. */
    @Synchronized
    fun finished(ref: String) {
        if (ref.isBlank()) return
        tries.remove(ref) // In die Datei kommt das mit der nächsten Nachricht. Diese hier liefert der Server nicht mehr.
        done.add(ref)
        while (done.size > MAX_DONE) done.remove(done.first())
        open.add(ref)
    }

    /** Was beim nächsten Abholen zu bestätigen ist. */
    @Synchronized
    fun toConfirm(): List<String> = open.take(PER_REQUEST)

    /** Der Server hat [refs] bekommen. */
    @Synchronized
    fun confirmed(refs: List<String>) {
        open.removeAll(refs.toSet())
    }

    private fun load(): LinkedHashMap<String, Int> {
        val map = LinkedHashMap<String, Int>()
        try {
            val f = File(dir, FILE_NAME)
            if (f.exists()) JSONObject(SecureFileStore.readText(f)).let { o -> o.keys().forEach { map[it] = o.getInt(it) } }
        } catch (_: Exception) {}
        return map
    }

    private fun save() = try {
        SecureFileStore.writeText(File(dir, FILE_NAME), JSONObject(tries as Map<*, *>).toString())
    } catch (_: Exception) {}

    companion object {
        /** Danach gilt die Nachricht als nicht verarbeitbar. Sonst käme sie bis zu sieben Tage lang immer wieder. */
        const val MAX_TRIES = 3
        const val PER_REQUEST = 100
        private const val MAX_OPEN = 50
        private const val MAX_DONE = 1000
        private const val FILE_NAME = "trivor_fetching.json"
    }
}

/**
 * Reißt die Übertragung einer großen Nachricht ab, beginnt sie von vorn. Damit das bei schlechtem Netz nicht laufend Daten
 * und Akku kostet, werden die Abstände länger. Kleine Nachrichten kommen in der Zwischenzeit weiter an.
 */
class LargeRetry {
    private var failures = 0
    private var failedAt = 0L
    private var until = 0L

    @Synchronized
    fun isPaused(now: Long): Boolean = now < until

    @Synchronized
    fun failed(now: Long) {
        failedAt = now
        until = now + WAIT_MIN[minOf(failures, WAIT_MIN.size - 1)] * 60_000L
        failures++
    }

    @Synchronized
    fun succeeded() {
        failures = 0
        until = 0L
    }

    /** Neues Netz, vielleicht ein besseres: bald wieder versuchen, aber nicht bei jedem kurzen Funkloch. */
    @Synchronized
    fun networkBack() {
        until = minOf(until, failedAt + WAIT_MIN[0] * 60_000L)
    }

    private companion object {
        val WAIT_MIN = intArrayOf(1, 5, 15, 60)
    }
}
