package de.devteck.aeroxchat.crypto

import android.graphics.Bitmap
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM mit einem frei wählbaren Schlüssel. Reine JVM-Klasse, damit sie per Unit-Test
 * geprüft werden kann.
 *
 * Dateiformat: "AXE1" (4 Byte) + IV (12 Byte) + Chiffretext mit Authentifizierungs-Tag.
 * Alte, unverschlüsselte Dateien erkennt man am fehlenden Kopf und werden weiter gelesen,
 * bis die Migration sie umgestellt hat.
 */
class AesGcmBox(
    private val keyProvider: () -> SecretKey,
    private val magic: ByteArray = MAGIC,
    /** In Stücken verschlüsseln: Der Android-Keystore sammelt sonst intern noch einmal den ganzen Inhalt im Speicher. */
    private val chunked: Boolean = false
) {

    fun isEncrypted(data: ByteArray): Boolean =
        data.size >= HEADER_SIZE + TAG_BYTES &&
            data[0] == magic[0] && data[1] == magic[1] && data[2] == magic[2] && data[3] == magic[3]

    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "Unerwartete IV-Länge" }
        // Direkt in den fertigen Puffer: Bei großen Medien zählt jede eingesparte Kopie.
        val out = ByteArray(HEADER_SIZE + plain.size + TAG_BYTES)
        val n = run(cipher, plain, out)
        magic.copyInto(out)
        iv.copyInto(out, magic.size)
        check(HEADER_SIZE + n == out.size)
        return out
    }

    /** Wirft eine Exception, wenn die Daten manipuliert sind oder der Schlüssel nicht passt. */
    fun decrypt(data: ByteArray): ByteArray {
        require(isEncrypted(data)) { "Keine verschlüsselte Datei" }
        val iv = data.copyOfRange(MAGIC.size, MAGIC.size + IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BYTES * 8, iv))
        return cipher.doFinal(data, HEADER_SIZE, data.size - HEADER_SIZE)
    }

    private fun run(cipher: Cipher, input: ByteArray, out: ByteArray): Int {
        var read = 0
        var written = HEADER_SIZE
        while (chunked && input.size - read > CHUNK) {
            written += cipher.update(input, read, CHUNK, out, written)
            read += CHUNK
        }
        written += cipher.doFinal(input, read, input.size - read, out, written)
        return written - HEADER_SIZE
    }

    companion object {
        val MAGIC = byteArrayOf(0x41, 0x58, 0x45, 0x31) // "AXE1"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        private const val CHUNK = 256 * 1024
        const val HEADER_SIZE = 4 + IV_BYTES
    }
}

/**
 * Verschlüsselte Ablage für Chats, Kontakte, Medien und Avatare.
 * Der Schlüssel liegt im Android-Keystore und kann nicht ausgelesen werden.
 * Wird er gelöscht ([deleteKey]), sind alle damit verschlüsselten Dateien unlesbar.
 */
object SecureFileStore {

    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "aerox_data_key_v1"

    @Volatile
    private var cachedKey: SecretKey? = null

    @Volatile
    private var boxOverride: AesGcmBox? = null

    private val keystoreBox = AesGcmBox({ keystoreKey() }, chunked = true)

    private val box: AesGcmBox get() = boxOverride ?: keystoreBox

    /** Nur für Unit-Tests: Schlüssel ohne Android-Keystore verwenden. */
    fun useBoxForTesting(testBox: AesGcmBox?) {
        boxOverride = testBox
    }

    @Synchronized
    private fun keystoreKey(): SecretKey {
        cachedKey?.let { return it }
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            cachedKey = existing
            return existing
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey().also { cachedKey = it }
    }

    /** Löscht den Datenschlüssel. Danach sind alle verschlüsselten Dateien endgültig unlesbar. */
    @Synchronized
    fun deleteKey() {
        cachedKey = null
        try {
            val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
    }

    fun isEncrypted(data: ByteArray): Boolean = box.isEncrypted(data)

    /** Prüft nur den Dateikopf, ohne die ganze Datei zu lesen. */
    fun isFileEncrypted(file: File): Boolean = try {
        file.inputStream().use { input ->
            val head = ByteArray(4)
            val n = input.read(head)
            n == 4 && (head.contentEquals(AesGcmBox.MAGIC) || head.contentEquals(Vault.MAGIC)) && file.length() >= AesGcmBox.HEADER_SIZE + AesGcmBox.TAG_BYTES
        }
    } catch (_: Exception) {
        false
    }

    /** Liest eine Datei. Verschlüsselte Dateien werden entschlüsselt, alte Klartext-Dateien unverändert geliefert. */
    fun readBytes(file: File): ByteArray {
        val raw = file.readBytes()
        return when {
            Vault.box.isEncrypted(raw) -> Vault.box.decrypt(raw)
            box.isEncrypted(raw) -> box.decrypt(raw)
            else -> raw
        }
    }

    fun readText(file: File): String = String(readBytes(file), Charsets.UTF_8)

    /** Verschlüsselt und schreibt atomar (Temp-Datei, dann umbenennen). */
    fun writeBytes(file: File, plain: ByteArray, durable: Boolean = false) {
        // Ist der Tresor gesperrt, wirft das hier: nie auf den schwächeren Schlüssel ausweichen.
        writeAtomically(file, if (Vault.protects(file)) Vault.box.encrypt(plain) else box.encrypt(plain), durable)
    }

    /** Verschlüsselt eine Datei in den Tresor hinein oder aus ihm heraus. Ersetzt wird erst nach Gegenprobe. */
    fun convert(file: File, intoVault: Boolean): Boolean {
        val target = if (intoVault) Vault.box else box
        if (target.isEncrypted(file.readBytes())) return true
        val plain = readBytes(file)
        val encrypted = target.encrypt(plain)
        if (!target.decrypt(encrypted).contentEquals(plain)) return false
        // Nach dem Weg hinaus wird der Schlüssel des Tresors gelöscht. Vorher muss die neue Fassung sicher gespeichert sein.
        writeAtomically(file, encrypted, durable = !intoVault)
        return true
    }

    fun writeText(file: File, text: String, durable: Boolean = false) = writeBytes(file, text.toByteArray(Charsets.UTF_8), durable)

    /**
     * Schreibt Bytes unverändert, aber atomar.
     *
     * @param durable wartet, bis die Datei wirklich auf dem Speicher liegt. Sonst hält Android sie noch etwa eine halbe Minute nur
     *   im Arbeitsspeicher, und geht das Handy dann hart aus, gilt wieder der alte Stand (bei einer neuen PIN: keine Sperre).
     */
    fun writeAtomically(file: File, bytes: ByteArray, durable: Boolean = false) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            java.io.FileOutputStream(tmp).use {
                it.write(bytes)
                if (durable) it.fd.sync()
            }
        } catch (e: java.io.IOException) {
            tmp.delete() // Bei vollem Speicher nicht auch noch den Rest belegen.
            throw e
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
        }
        if (durable) file.parentFile?.let(::syncFolder)
    }

    /** Erst damit ist auch das Umbenennen sicher gespeichert. */
    private fun syncFolder(dir: File) {
        try {
            val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        } catch (_: Exception) {
            // Der Inhalt selbst ist schon gespeichert.
        }
    }

    /**
     * Stellt eine alte Klartext-Datei auf Verschlüsselung um. Die neue Datei wird erst ersetzt,
     * wenn sie sich wieder zum identischen Inhalt entschlüsseln lässt.
     * Gibt true zurück, wenn die Datei danach verschlüsselt vorliegt.
     */
    fun migrateFile(file: File): Boolean {
        return try {
            if (!file.isFile) return false
            if (isFileEncrypted(file)) return true
            val plain = file.readBytes()
            val encrypted = box.encrypt(plain)
            if (!box.decrypt(encrypted).contentEquals(plain)) return false
            writeAtomically(file, encrypted)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Lädt ein Bild aus einer (verschlüsselten oder alten) Datei. */
    fun decodeBitmap(path: String): Bitmap? {
        return try {
            val file = File(path)
            if (!file.exists()) return null
            val bytes = readBytes(file)
            de.devteck.aeroxchat.util.Photo.decodeUpright(bytes)
        } catch (_: Exception) {
            null
        }
    }
}
