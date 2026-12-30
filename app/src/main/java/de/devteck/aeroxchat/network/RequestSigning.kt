package de.devteck.aeroxchat.network

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.CryptoManager
import okhttp3.Interceptor
import okhttp3.Response
import okio.buffer
import java.io.IOException
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64

/**
 * Signiert jede Anfrage an den Server mit dem Identitätsschlüssel (ECDSA, SHA-256).
 * So kann der Server prüfen, dass die Anfrage wirklich vom Besitzer der Aerox ID kommt.
 *
 * Protokoll: siehe docs/server-auth-spec.md.
 */
object RequestSigner {

    const val VERSION = "1"
    const val HEADER_ID = "X-Aerox-Id"
    const val HEADER_PUB = "X-Aerox-Pub"
    const val HEADER_TS = "X-Aerox-Ts"
    const val HEADER_NONCE = "X-Aerox-Nonce"
    const val HEADER_SIG = "X-Aerox-Sig"
    const val HEADER_VERSION = "X-Aerox-Sig-Version"

    private val random = SecureRandom()

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun newNonce(): String = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /**
     * Der signierte Text. Reihenfolge und Zeilenumbrüche sind Teil des Protokolls.
     * [encodedPath] und [encodedQuery] so, wie sie auf der Leitung stehen (query leer, wenn keine).
     */
    fun canonicalString(
        method: String,
        host: String,
        encodedPath: String,
        encodedQuery: String,
        timestampMs: Long,
        nonce: String,
        bodySha256Hex: String,
        trivorId: String
    ): String = listOf(
        "AEROX-SIG-v$VERSION",
        method.uppercase(),
        host.lowercase(),
        encodedPath,
        encodedQuery,
        timestampMs.toString(),
        nonce,
        bodySha256Hex,
        trivorId
    ).joinToString("\n")

    /** Liefert die Signatur als Base64 (DER-kodiertes ECDSA). */
    fun sign(privateKey: PrivateKey, canonical: String): String {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(privateKey)
        sig.update(canonical.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    /** Referenz für die Servergegenseite und für Tests. */
    fun verify(publicKey: PublicKey, canonical: String, signatureB64: String): Boolean = try {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initVerify(publicKey)
        sig.update(canonical.toByteArray(Charsets.UTF_8))
        sig.verify(Base64.getDecoder().decode(signatureB64))
    } catch (_: Exception) {
        false
    }
}

/**
 * OkHttp-Interceptor: hängt die Signatur-Header an. Fehlt der Schlüssel oder schlägt das Signieren fehl, geht die Anfrage
 * gar nicht raus: Der Server lehnt sie ohne Signatur ohnehin ab und bekäme nur den Inhalt zu sehen.
 */
class SigningInterceptor(private val loadKey: () -> java.security.KeyPair? = { CryptoManager.getKeyPair() }) : Interceptor {

    @Volatile
    private var cachedKeyPair: java.security.KeyPair? = null

    private fun keyPair(): java.security.KeyPair? {
        cachedKeyPair?.let { return it }
        val kp = loadKey() ?: return null
        cachedKeyPair = kp
        return kp
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val path = original.url.encodedPath
        // Die Versionsabfrage ist öffentlich und braucht keine Anmeldung.
        if (path.endsWith("/version")) return chain.proceed(original)

        val signed = try {
            val kp = keyPair() ?: throw IOException("Kein Schlüssel zum Signieren")
            val id = AeroxId.fullFromPublicKeyBytes(kp.public.encoded)

            // Nur den Hash bilden, ohne den (bei Medien großen) Inhalt im Speicher zu sammeln.
            val hashing = okio.HashingSink.sha256(okio.blackholeSink())
            hashing.buffer().use { sink -> original.body?.writeTo(sink) }

            val ts = System.currentTimeMillis()
            val nonce = RequestSigner.newNonce()
            val canonical = RequestSigner.canonicalString(
                method = original.method,
                host = if (original.url.host == de.devteck.aeroxchat.tor.Onion.HOST) de.devteck.aeroxchat.tor.Receive.SIGN_HOST else original.url.host,
                encodedPath = path,
                encodedQuery = original.url.encodedQuery ?: "",
                timestampMs = ts,
                nonce = nonce,
                bodySha256Hex = hashing.hash.hex(),
                trivorId = id
            )
            original.newBuilder()
                .header(RequestSigner.HEADER_VERSION, RequestSigner.VERSION)
                .header(RequestSigner.HEADER_ID, id)
                .header(RequestSigner.HEADER_PUB, Base64.getEncoder().encodeToString(kp.public.encoded))
                .header(RequestSigner.HEADER_TS, ts.toString())
                .header(RequestSigner.HEADER_NONCE, nonce)
                .header(RequestSigner.HEADER_SIG, RequestSigner.sign(kp.private, canonical))
                .build()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // Als IOException, damit OkHttp sie wie einen Netzfehler meldet und niemand abstürzt.
            throw IOException("Anfrage nicht signiert: ${e.javaClass.simpleName}")
        }
        return chain.proceed(signed)
    }
}
