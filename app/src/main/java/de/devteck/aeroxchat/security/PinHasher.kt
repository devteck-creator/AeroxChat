package de.devteck.aeroxchat.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Hasht die App-PIN mit Salt (PBKDF2-HMAC-SHA256). Reine JVM-Klasse ohne Android-Abhängigkeit,
 * damit sie per Unit-Test geprüft werden kann.
 */
object PinHasher {

    const val DEFAULT_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16

    data class Hashed(val saltB64: String, val hashB64: String, val iterations: Int)

    fun hash(pin: String, iterations: Int = DEFAULT_ITERATIONS, salt: ByteArray = newSalt()): Hashed {
        val bytes = derive(pin, salt, iterations)
        val enc = Base64.getEncoder()
        return Hashed(enc.encodeToString(salt), enc.encodeToString(bytes), iterations)
    }

    fun verify(pin: String, stored: Hashed): Boolean {
        return try {
            val salt = Base64.getDecoder().decode(stored.saltB64)
            val expected = Base64.getDecoder().decode(stored.hashB64)
            val actual = derive(pin, salt, stored.iterations)
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) {
            false
        }
    }

    /** Der Hash von [pin] mit Salt und Runden von [stored], null bei kaputten Angaben. */
    fun rehash(pin: String, stored: Hashed): String? = try {
        Base64.getEncoder().encodeToString(derive(pin, Base64.getDecoder().decode(stored.saltB64), stored.iterations))
    } catch (_: Exception) {
        null
    }

    private fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
