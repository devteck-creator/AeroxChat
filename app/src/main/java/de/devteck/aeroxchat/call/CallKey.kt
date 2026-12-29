package de.devteck.aeroxchat.call

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64

/**
 * Schlüssel für Anrufe mit einem Kontakt. Jede Seite schickt der anderen im verschlüsselten Chat (nur AX5) eine zufällige
 * Hälfte. Daraus entsteht der gemeinsame Schlüssel, mit dem sich beide beim Anrufen ausweisen.
 *
 * Er liegt wie der Kontaktname absichtlich nicht im Tresor: Ein Anruf soll auch bei gesperrter App klingeln. Chats lassen sich
 * damit nicht lesen, und das Gespräch selbst schützt jedes Mal ein neuer Schlüssel (siehe [CallCrypto]).
 * Ohne Android-Klassen, per Unit-Test geprüft.
 */
data class CallKey(
    val mine: String,
    val peer: String = "",
    /** Der Kontakt hat bestätigt, dass er die eigene Hälfte hat. */
    val acked: Boolean = false,
    val sentAt: Long = 0L
) {
    val ready: Boolean get() = acked && peer.isNotEmpty()

    /** "[TRIVOR_CALLKEY:1:eigene Hälfte:Prüfwert der fremden Hälfte oder -]" */
    fun text(): String = message(if (peer.isEmpty()) "-" else tag(peer))

    /**
     * Fragt nach, solange die Bestätigung fehlt. Ohne Prüfwert, denn nur darauf antwortet der Kontakt sicher: Mit Prüfwert hielte
     * er alles für erledigt, obwohl seine letzte Mitteilung hier nie ankam.
     */
    fun ask(): String = message("-")

    private fun message(proof: String) = "$PREFIX$VERSION:$mine:$proof]"

    /**
     * Noch nicht bestätigt: höchstens einmal am Tag erneut, oder nach zehn Minuten, wenn der Kontakt sicher schon telefonieren kann.
     * Eine zurückgestellte Uhr zählt als fällig.
     */
    fun isDue(now: Long): Boolean = !acked && (sentAt > now || now - sentAt >= if (peer.isEmpty()) GAP_MS else KNOWN_GAP_MS)

    fun toJson(): JSONObject = JSONObject().put("mine", mine).put("peer", peer).put("acked", acked).put("sentAt", sentAt)

    /** Gemeinsamer Schlüssel, auf beiden Seiten gleich. */
    fun root(myId: String, peerId: String): ByteArray {
        val a = norm(myId)
        val b = norm(peerId)
        val (first, second) = if (a < b) mine to peer else peer to mine
        val halves = Base64.getDecoder().decode(first) + Base64.getDecoder().decode(second)
        return CallCrypto.hkdf("AeroxChat Anruf v1".toByteArray(), halves, "${minOf(a, b)}|${maxOf(a, b)}".toByteArray(), 32)
    }

    companion object {
        const val PREFIX = "[TRIVOR_CALLKEY:"
        private const val VERSION = 1
        private const val GAP_MS = 24L * 60 * 60 * 1000
        private const val KNOWN_GAP_MS = 10L * 60 * 1000

        fun create(random: ByteArray): CallKey {
            require(random.size == 32)
            return CallKey(Base64.getEncoder().encodeToString(random))
        }

        fun fromJson(o: JSONObject?): CallKey? {
            val mine = o?.optString("mine", "").orEmpty()
            if (mine.isEmpty()) return null
            return CallKey(mine, o!!.optString("peer", ""), o.optBoolean("acked", false), o.optLong("sentAt", 0L))
        }

        internal fun norm(id: String) = id.trim().uppercase()

        private fun tag(half: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(half.toByteArray()).copyOf(9))

        /** Neuer Stand und ob die eigene Hälfte (noch einmal) hinaus muss. */
        class Received(val key: CallKey, val answer: Boolean)

        /** Verarbeitet die Mitteilung eines Kontakts. null: ungültig. [own]: bisheriger Stand oder ein frischer. */
        fun receive(own: CallKey, text: String): Received? {
            if (!text.startsWith(PREFIX) || !text.endsWith("]")) return null
            val parts = text.substring(PREFIX.length, text.length - 1).split(":")
            if (parts.size < 3 || (parts[0].toIntOrNull() ?: 0) < VERSION) return null
            val half = try { Base64.getDecoder().decode(parts[1]) } catch (_: IllegalArgumentException) { return null }
            if (half.size != 32 || parts[1] == own.mine) return null
            val changed = own.peer != parts[1]
            val hasMine = parts[2] == tag(own.mine)
            // Einmal bestätigt bleibt bestätigt: Eine verspätete ältere Mitteilung ändert daran nichts, nur eine neue Hälfte.
            val acked = hasMine || (own.acked && !changed)
            // Antworten, solange einer von beiden noch etwas nicht weiß, und einmal, sobald alles bestätigt ist. Danach ist Ruhe.
            return Received(own.copy(peer = parts[1], acked = acked), answer = changed || !hasMine || !own.acked)
        }
    }
}
