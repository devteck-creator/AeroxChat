package de.devteck.aeroxchat.crypto

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Nachweise für die sofortige Empfangsbestätigung, siehe [de.devteck.aeroxchat.network.ArrivalWait]. Beide entstehen aus dem
 * Schlüssel, den nur zwei Kontakte teilen (siehe [de.devteck.aeroxchat.call.CallKey]), und der zufälligen Nachrichtennummer, die
 * der Server nicht kennt.
 *
 * [ask] steht verschlüsselt in der Hülle und zeigt dem Empfänger, dass wirklich dieser Kontakt fragt. Sonst könnte ein anderer
 * Kontakt unter fremdem Namen herausfinden, wen der Empfänger kennt. [proof] ist die Antwort.
 *
 * Reine Funktionen, per Unit-Test geprüft.
 */
object ArrivalProof {
    private const val BYTES = 16
    private val random = SecureRandom()

    fun ask(root: ByteArray, messageId: String): String = make(root, "ASK", messageId)
    fun proof(root: ByteArray, messageId: String): String = make(root, "GOT", messageId)

    /** Für alles, worauf keine Antwort kommen soll: Die Hülle bleibt gleich groß. */
    fun none(): String = hex(ByteArray(BYTES).also { random.nextBytes(it) })

    fun same(a: String, b: String): Boolean = a.isNotEmpty() && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun make(root: ByteArray, what: String, messageId: String): String =
        hex(MessageCrypto.hmac(root, "AEROX-ARRIVED-v1|$what|$messageId".toByteArray(Charsets.UTF_8)).copyOf(BYTES))

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
