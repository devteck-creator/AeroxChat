package de.devteck.aeroxchat.crypto

import android.content.Context
import java.io.File
import java.security.Signature
import java.util.concurrent.ConcurrentHashMap

/** Schlüsselstände als einzelne verschlüsselte Dateien. Mit starkem Schutz liegen sie im Tresor. */
class FileBlobs(private val dir: File) : Blobs {
    private fun file(name: String) = File(dir, PREFIX + name.replace("[^A-Za-z0-9_-]".toRegex(), "_"))

    /** Eine beschädigte Datei gilt als fehlend: Dann baut die App die Sitzung mit dem Kontakt neu auf. */
    override fun get(name: String): ByteArray? {
        val f = file(name)
        if (!f.exists()) return null
        return try {
            SecureFileStore.readBytes(f)
        } catch (e: VaultLockedException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override fun put(name: String, data: ByteArray?) {
        if (data == null) file(name).delete() else SecureFileStore.writeBytes(file(name), data)
    }

    companion object {
        const val PREFIX = "trivor_ax5_"
    }
}

/** Verbindet [Ratchet] mit dem Gerät. */
object RatchetStore {
    /** Bekannte Aerox-Schlüssel der Kontakte, zum Prüfen der Unterschrift. Wird vor jeder Benutzung gesetzt. */
    private val identityKeys = ConcurrentHashMap<String, String>()
    private var current: Pair<String, Ratchet>? = null

    fun key(contactId: String): String = contactId.trim().uppercase()

    @Synchronized
    private fun ratchet(context: Context): Ratchet {
        val app = context.applicationContext
        val myId = CryptoManager.generateTrivorId(CryptoManager.getOrCreateKeyPair(app).public)
        current?.let { (id, r) -> if (id == myId) return r }
        val r = Ratchet(
            myId = myId,
            blobs = FileBlobs(app.filesDir),
            sign = { data ->
                Signature.getInstance("SHA256withECDSA").run { initSign(CryptoManager.getOrCreateKeyPair(app).private); update(data); sign() }
            },
            verify = { contactId, data, sig ->
                identityKeys[contactId]?.let { known ->
                    Signature.getInstance("SHA256withECDSA").run { initVerify(MessageCrypto.publicKeyFromX509(known)); update(data); verify(sig) }
                } ?: false
            }
        )
        current = myId to r
        return r
    }

    /** [identityPubB64]: der dieser App bekannte Aerox-Schlüssel des Kontakts. */
    fun of(context: Context, contactId: String, identityPubB64: String): Ratchet {
        identityKeys[key(contactId)] = identityPubB64
        return ratchet(context)
    }

    fun forget(context: Context, contactId: String) {
        E2ee.forgetBundle(key(contactId))
        try {
            ratchet(context).forget(key(contactId))
        } catch (_: Exception) {
        }
    }
}
