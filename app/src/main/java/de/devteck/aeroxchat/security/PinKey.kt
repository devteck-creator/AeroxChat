package de.devteck.aeroxchat.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Bindet den Hash der App-PIN an einen Schlüssel im Android-Keystore. Eine PIN hat nur 4 bis 6 Ziffern: Wer allein den Hash
 * kopiert, probiert sie sonst in Minuten durch. Ohne diesen Schlüssel, der das Handy nicht verlässt, ist der Hash wertlos.
 */
object PinKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "aerox_pin_key_v1"

    /** Nur für Unit-Tests: Schlüssel ohne Android-Keystore. */
    @Volatile
    var keyForTesting: ((create: Boolean) -> SecretKey?)? = null

    /**
     * Wirft, wenn der Schlüssel fehlt oder der Keystore gerade nicht antwortet. Das ist keine falsche PIN.
     * [create]: Legt den Schlüssel an, falls es noch keinen gibt. Nur solange nichts an einen früheren gebunden ist.
     */
    fun bind(hashB64: String, create: Boolean = false): String {
        val key = keyForTesting.let { if (it != null) it(create) else key(create) } ?: throw IllegalStateException("PIN-Schlüssel fehlt")
        val mac = Mac.getInstance("HmacSHA256").apply { init(key) }
        return Base64.getEncoder().encodeToString(mac.doFinal(hashB64.toByteArray(Charsets.US_ASCII)))
    }

    private fun key(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        // Gibt es ihn und er ist nur gerade nicht lesbar, darf ihn kein neuer ersetzen.
        if (!create || ks.containsAlias(KEY_ALIAS)) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE).run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN).build())
            generateKey()
        }
    }

    fun deleteKey() {
        try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
    }
}
