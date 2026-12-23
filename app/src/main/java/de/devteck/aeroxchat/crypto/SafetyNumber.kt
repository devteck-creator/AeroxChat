package de.devteck.aeroxchat.crypto

import java.security.MessageDigest

/**
 * Sicherheitsnummer zweier Kontakte: 60 Ziffern in 12 Gruppen, berechnet aus beiden Aerox-IDs und
 * beiden Identitätsschlüsseln. Beide Seiten erhalten dieselbe Nummer. Stimmen die Nummern beim
 * Vergleichen (persönlich oder über einen anderen Kanal) überein, hat sich niemand dazwischengeschaltet.
 */
object SafetyNumber {
    private const val GROUPS = 12

    enum class QrResult { MATCH, MISMATCH, INVALID }

    /** Inhalt des QR-Codes: die 60 Ziffern ohne Leerzeichen (Zifferncodes bleiben klein und gut lesbar). */
    fun qrPayload(number: String): String = number.filter { it.isDigit() }

    /** Vergleicht einen gescannten Code mit der eigenen Sicherheitsnummer. */
    fun checkScanned(ownNumber: String, scanned: String): QrResult {
        val text = scanned.trim()
        if (text.length != GROUPS * 5 || !text.all { it in '0'..'9' }) return QrResult.INVALID
        return if (java.security.MessageDigest.isEqual(text.toByteArray(), qrPayload(ownNumber).toByteArray())) QrResult.MATCH else QrResult.MISMATCH
    }

    /** Wie [compute], mit Schlüsseln als Base64. Leere oder kaputte Schlüssel ergeben null. */
    fun computeB64(myId: String, myKeyB64: String, theirId: String, theirKeyB64: String): String? = try {
        val dec = java.util.Base64.getDecoder()
        compute(myId, dec.decode(myKeyB64), theirId, dec.decode(theirKeyB64))
    } catch (_: Exception) {
        null
    }

    /** Hast du diesen Kontakt geprüft (Nummer verglichen oder QR-Code gescannt), und gilt das für den aktuellen Schlüssel? */
    fun isChecked(myId: String, myKeyB64: String, contact: de.devteck.aeroxchat.model.Contact): Boolean =
        contact.verifiedSafetyNumber.isNotBlank() &&
            contact.verifiedSafetyNumber == computeB64(myId, myKeyB64, contact.trivorId, contact.publicKeyBase64)

    /** Gibt null zurück, solange einer der beiden Schlüssel fehlt. */
    fun compute(myId: String, myIdentityKeyDer: ByteArray, theirId: String, theirIdentityKeyDer: ByteArray): String? {
        if (myIdentityKeyDer.isEmpty() || theirIdentityKeyDer.isEmpty()) return null
        // Reihenfolge unabhängig von der Seite: nach ID sortieren
        val a = Pair(myId.trim().uppercase(), myIdentityKeyDer)
        val b = Pair(theirId.trim().uppercase(), theirIdentityKeyDer)
        val (first, second) = if (a.first <= b.first) a to b else b to a

        val md = MessageDigest.getInstance("SHA-512")
        md.update("AXSN1|".toByteArray())
        md.update(first.first.toByteArray()); md.update(0)
        md.update(first.second); md.update(0)
        md.update(second.first.toByteArray()); md.update(0)
        md.update(second.second)
        val digest = md.digest()

        return (0 until GROUPS).joinToString(" ") { i ->
            val v = ((digest[i * 4].toLong() and 0xFF) shl 24) or
                ((digest[i * 4 + 1].toLong() and 0xFF) shl 16) or
                ((digest[i * 4 + 2].toLong() and 0xFF) shl 8) or
                (digest[i * 4 + 3].toLong() and 0xFF)
            (v % 100_000L).toString().padStart(5, '0')
        }
    }
}
