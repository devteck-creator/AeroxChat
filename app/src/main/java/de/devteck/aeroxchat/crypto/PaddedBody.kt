package de.devteck.aeroxchat.crypto

import java.nio.ByteBuffer
import java.util.Base64

/**
 * Klartext im Format "AX4": Art, Dauer und Inhalt der Nachricht, aufgefüllt auf feste Größenstufen.
 * Erst danach wird verschlüsselt. Der Server sieht dadurch weder Art noch Dauer und nur noch eine grobe Größe.
 *
 * Aufbau: Kennung(1) | Länge der Art(1) | Art | Dauer in ms(8) | Länge des Inhalts(4) | Inhalt | [1(1) | Schreibzeit(8)] | Nullen
 * Die Schreibzeit gibt es ab 2.5.0. Ältere Versionen lesen nur bis zum Ende des Inhalts und bemerken sie nicht.
 *
 * Reine Funktionen, per Unit-Test geprüft.
 */
object PaddedBody {
    /** Inhalt war Base64 und steht als rohe Bytes darin (spart ein Viertel), oder unverändert als Text. */
    private const val RAW: Byte = 1
    private const val TEXT: Byte = 0

    private const val MIN = 1024
    private const val POWERS_UP_TO = 64 * 1024

    /** Nur diese Art bleibt auf dem Umschlag sichtbar, alles andere heißt dort "text". */
    private const val SILENT = "receipt"

    data class Body(val payloadB64: String, val msgType: String, val durationMs: Long, val sentAt: Long = 0L)

    /**
     * Größenstufe für [size] Bytes: mindestens 1 KB, bis 64 KB Zweierpotenzen, darüber feinere Stufen (Padmé),
     * damit große Medien nur um wenige Prozent wachsen.
     */
    fun paddedSize(size: Int): Int {
        if (size <= MIN) return MIN
        if (size <= POWERS_UP_TO) return Integer.highestOneBit(size - 1) shl 1
        val e = 31 - Integer.numberOfLeadingZeros(size)
        val s = 32 - Integer.numberOfLeadingZeros(e)
        val mask = (1 shl (e - s)) - 1
        return Math.addExact(size, mask) and mask.inv()
    }

    /**
     * Art auf dem Umschlag. Stille Nachrichten (Empfangsbestätigungen) bleiben erkennbar, weil die App bei gesperrtem
     * Tresor sonst für jede davon "Neue Nachricht" melden würde.
     */
    fun outerType(msgType: String): String = if (msgType == SILENT) SILENT else "text"

    fun encode(body: Body): ByteArray {
        val raw = rawOrNull(body.payloadB64)
        val content = raw ?: body.payloadB64.toByteArray(Charsets.UTF_8)
        val type = body.msgType.toByteArray(Charsets.UTF_8)
        require(type.size < 256)
        val used = 1 + 1 + type.size + 8 + 4 + content.size + (if (body.sentAt > 0L) 9 else 0)
        val buf = ByteBuffer.allocate(paddedSize(used))
        buf.put(if (raw != null) RAW else TEXT).put(type.size.toByte()).put(type).putLong(body.durationMs).putInt(content.size).put(content)
        if (body.sentAt > 0L) buf.put(1).putLong(body.sentAt)
        return buf.array()
    }

    fun decode(data: ByteArray): Body {
        try {
            val buf = ByteBuffer.wrap(data)
            val kind = buf.get()
            require(kind == RAW || kind == TEXT)
            val type = ByteArray(buf.get().toInt() and 0xFF).also { buf.get(it) }
            val duration = buf.getLong()
            val size = buf.getInt()
            require(size >= 0 && size <= buf.remaining())
            val content = buf.slice().also { it.limit(size) }
            val rest = buf.duplicate().also { it.position(buf.position() + size) }
            val sentAt = if (rest.remaining() >= 9 && rest.get() == 1.toByte()) rest.getLong().coerceAtLeast(0L) else 0L
            return Body(
                if (kind == RAW) Base64.getEncoder().encode(content).let { String(it.array(), it.arrayOffset(), it.remaining(), Charsets.ISO_8859_1) }
                else String(data, buf.position(), size, Charsets.UTF_8),
                String(type, Charsets.UTF_8),
                duration,
                sentAt
            )
        } catch (_: Exception) {
            throw MessageCrypto.DecryptException("ungültiger Inhalt")
        }
    }

    /** Rohe Bytes, wenn sie beim Empfänger wieder genau denselben Base64-Text ergeben, sonst null. */
    private fun rawOrNull(b64: String): ByteArray? {
        if (b64.length % 4 != 0) return null
        val raw = try { Base64.getDecoder().decode(b64) } catch (_: IllegalArgumentException) { return null }
        if (raw.isEmpty()) return raw
        // Nur die letzten vier Zeichen können bei gleichem Inhalt verschieden geschrieben sein.
        val tail = raw.copyOfRange((raw.size - 1) / 3 * 3, raw.size)
        return if (b64.endsWith(Base64.getEncoder().encodeToString(tail))) raw else null
    }
}
