package de.devteck.aeroxchat.crypto

import java.security.MessageDigest
import java.security.PublicKey

/**
 * Aerox ID: "AER-" + die ersten 6 Byte von SHA-256 des öffentlichen Schlüssels (X.509/DER),
 * Hex in Großbuchstaben, in Dreiergruppen zu 4 Zeichen. Reine JVM-Klasse (testbar);
 * der Server verwendet exakt dieselbe Ableitung.
 */
object AeroxId {
    fun fromPublicKeyBytes(der: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(der)
        val hex = digest.take(6).joinToString("") { "%02X".format(it) }
        return "AER-${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}"
    }

    fun fromPublicKey(publicKey: PublicKey): String = fromPublicKeyBytes(publicKey.encoded)
}
