package de.devteck.aeroxchat.crypto

import de.devteck.aeroxchat.model.Contact
import java.security.MessageDigest
import java.security.PublicKey

/**
 * Aerox ID: "AER-" + die ersten 6 Byte von SHA-256 des öffentlichen Schlüssels (X.509/DER),
 * Hex in Großbuchstaben, in Dreiergruppen zu 4 Zeichen. Reine JVM-Klasse (testbar);
 * der Server verwendet exakt dieselbe Ableitung.
 *
 * Diese kurze Form (48 Bit) ist der interne Name eines Kontakts. Angezeigt und eingetippt wird ab 2.5.0 die lange Form:
 * dieselben Zeichen, fortgesetzt auf 112 Bit, dazu eine Gruppe Prüfziffern. Ab 2.6.0 ist sie auch die Adresse beim Server,
 * ab 2.7.0 die einzige (network/WireId.kt). Siehe docs/long-id.md.
 */
object AeroxId {
    fun fromPublicKeyBytes(der: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(der)
        val hex = digest.take(6).joinToString("") { "%02X".format(it) }
        return "AER-${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}"
    }

    fun fromPublicKey(publicKey: PublicKey): String = fromPublicKeyBytes(publicKey.encoded)

    private const val FULL_BYTES = 14
    private val FULL = Regex("AER(-[0-9A-F]{4}){8}")

    fun fullFromPublicKeyBytes(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).copyOf(FULL_BYTES).let { groups(it + check(it)) }

    /** Lange ID zu einem Schlüssel (X.509, Base64), leer ohne lesbaren Schlüssel. */
    fun full(keyB64: String): String = try {
        if (keyB64.isBlank()) "" else fullFromPublicKeyBytes(java.util.Base64.getDecoder().decode(keyB64))
    } catch (_: IllegalArgumentException) {
        ""
    }

    /** Lange ID in Großbuchstaben mit Strichen, bei der auch die Prüfziffern stimmen. */
    fun isFull(id: String): Boolean {
        if (!FULL.matches(id)) return false
        val bytes = id.drop(4).replace("-", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return check(bytes.copyOf(FULL_BYTES)).contentEquals(bytes.copyOfRange(FULL_BYTES, FULL_BYTES + 2))
    }

    /** Die kurze ID ist der Anfang der langen. */
    fun short(fullId: String): String = fullId.take(18)

    /**
     * Darf dieser Schlüssel für den Kontakt gespeichert werden? Ein bekannter wird nie ersetzt, und wurde der Kontakt mit
     * seiner langen ID hinzugefügt, muss schon der erste Schlüssel dazu passen.
     */
    fun accepts(contact: Contact, keyB64: String): Boolean =
        (contact.publicKeyBase64.isBlank() || contact.publicKeyBase64 == keyB64) && fits(contact.fullId, keyB64)

    /** Leere [fullId]: nichts zu prüfen. */
    fun fits(fullId: String, keyB64: String): Boolean = fullId.isBlank() || full(keyB64) == fullId

    /** Die ID, die dem Nutzer gezeigt wird: lang, sobald sie bekannt ist. */
    fun shown(contact: Contact): String = full(contact.publicKeyBase64).ifBlank { contact.fullId.ifBlank { contact.trivorId } }

    /** Für die Anzeige: lange IDs in zwei Zeilen zu vier Gruppen. */
    fun twoLines(id: String): String = if (id.length > 24) id.take(23) + "\n" + id.drop(24) else id

    private fun check(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("AEROX-ID-v2\n".toByteArray(Charsets.US_ASCII) + bytes).copyOf(2)

    private fun groups(bytes: ByteArray): String =
        "AER-" + bytes.joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
}
