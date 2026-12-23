@file:Suppress("Unused", "UNUSED_PARAMETER", "UNUSED_VARIABLE")

package de.devteck.aeroxchat.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

object CryptoManager {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "trivor_identity_key_secp256r1"

    private val keyStore: KeyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply {
        load(null)
    }

    /**
     * Retrieves the existing secp256r1 keypair from Android KeyStore or generates a new one with fallback.
     */
    @Synchronized
    fun getOrCreateKeyPair(context: Context? = null): KeyPair {
        return try {
            if (keyStore.containsAlias(KEY_ALIAS)) {
                val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry
                if (entry != null) {
                    return KeyPair(entry.certificate.publicKey, entry.privateKey)
                }
            }

            val keyPairGenerator = KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_EC,
                KEYSTORE_PROVIDER
            )

            val parameterSpec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            ).apply {
                setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                setUserAuthenticationRequired(false)
            }.build()

            keyPairGenerator.initialize(parameterSpec)
            keyPairGenerator.generateKeyPair()
        } catch (e: Exception) {
            // Kein stiller Ersatzschlüssel: Ein nicht gespeichertes Software-Schlüsselpaar würde
            // beim nächsten Start zu einer anderen Aerox-ID führen. Der Fehler wird gemeldet.
            throw IllegalStateException("Der Schlüssel konnte nicht im Android-Keystore erstellt werden.", e)
        }
    }

    /**
     * Fetches the keypair if it exists in KeyStore.
     */
    fun getKeyPair(context: Context? = null): KeyPair? {
        return try {
            if (!keyStore.containsAlias(KEY_ALIAS)) return null
            val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.PrivateKeyEntry ?: return null
            KeyPair(entry.certificate.publicKey, entry.privateKey)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts the DER-encoded public key bytes (X.509).
     */
    fun getPublicKeyBytes(publicKey: PublicKey): ByteArray {
        return publicKey.encoded
    }

    /**
     * Converts public key to Base64 string format.
     */
    fun getPublicKeyBase64(publicKey: PublicKey): String {
        return Base64.getEncoder().encodeToString(getPublicKeyBytes(publicKey))
    }

    /**
     * Generates a cryptographically secure Aerox ID
     * derived from the SHA-256 hash of the secp256r1 public key.
     * Format: "AER-8A2F-9C31-4B70" (48 bits of entropy = 281 trillion combinations)
     */
    fun generateTrivorId(publicKey: PublicKey): String {
        return AeroxId.fromPublicKeyBytes(getPublicKeyBytes(publicKey))
    }

    /**
     * Generates a fresh, single-use ephemeral secp256r1 KeyPair for Perfect Forward Secrecy (PFS).
     */
    fun generateEphemeralKeyPair(): KeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC")
        keyPairGenerator.initialize(ECGenParameterSpec("secp256r1"))
        return keyPairGenerator.generateKeyPair()
    }

    /**
     * Derives a per-message symmetric SecretKey using Ephemeral ECDH + HKDF SHA-256.
     */
    fun derivePfsSymmetricKey(privateKey: PrivateKey, recipientPublicKey: PublicKey): SecretKey {
        val keyAgreement = KeyAgreement.getInstance("ECDH")
        keyAgreement.init(privateKey)
        keyAgreement.doPhase(recipientPublicKey, true)
        val sharedSecret = keyAgreement.generateSecret()

        val hkdfMac = Mac.getInstance("HmacSHA256")
        val salt = "AeroxChat_PFS_Salt_v1".toByteArray()
        hkdfMac.init(SecretKeySpec(salt, "HmacSHA256"))
        val derivedBytes = hkdfMac.doFinal(sharedSecret)

        return SecretKeySpec(derivedBytes.take(16).toByteArray(), "AES")
    }

    /**
     * Actively overwrites sensitive byte arrays with zeroes in RAM.
     */
    fun wipeMemory(bytes: ByteArray?) {
        if (bytes != null) {
            java.util.Arrays.fill(bytes, 0.toByte())
        }
    }

    /**
     * Deletes the key alias from KeyStore.
     */
    fun deleteIdentity(context: Context? = null) {
        try {
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {}
    }
}
