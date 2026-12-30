package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AesGcmBox
import de.devteck.aeroxchat.crypto.SecureFileStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class EncryptedStorageTest {

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private lateinit var dir: File
    private lateinit var box: AesGcmBox

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("aerox-enc").toFile()
        val key = newKey()
        box = AesGcmBox({ key })
        SecureFileStore.useBoxForTesting(box)
    }

    @After
    fun tearDown() {
        SecureFileStore.useBoxForTesting(null)
        dir.deleteRecursively()
    }

    @Test
    fun roundTrip_returnsOriginalBytes() {
        val plain = "Hallo Welt – äöü 🔒".toByteArray()
        val enc = box.encrypt(plain)
        assertTrue(box.isEncrypted(enc))
        assertArrayEquals(plain, box.decrypt(enc))
    }

    @Test
    fun ciphertext_doesNotContainPlaintext_andUsesFreshIv() {
        val plain = "geheime Nachricht".toByteArray()
        val a = box.encrypt(plain)
        val b = box.encrypt(plain)
        assertFalse(String(a, Charsets.ISO_8859_1).contains("geheime"))
        assertNotEquals(a.toList(), b.toList())
    }

    @Test
    fun tamperedData_isRejected() {
        val enc = box.encrypt("[{\"a\":1}]".toByteArray())
        enc[enc.size - 1] = (enc[enc.size - 1].toInt() xor 1).toByte()
        try {
            box.decrypt(enc)
            fail("Manipulierte Daten dürfen nicht entschlüsselt werden")
        } catch (_: Exception) {
        }
    }

    @Test
    fun wrongKey_isRejected() {
        val enc = box.encrypt("x".toByteArray())
        val other = newKey()
        try {
            AesGcmBox({ other }).decrypt(enc)
            fail("Falscher Schlüssel muss scheitern")
        } catch (_: Exception) {
        }
    }

    @Test
    fun plainData_isNotMistakenForEncrypted() {
        assertFalse(box.isEncrypted("[{\"id\":\"1\"}]".toByteArray()))
        assertFalse(box.isEncrypted(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertFalse(box.isEncrypted(ByteArray(0)))
    }

    @Test
    fun store_readsLegacyPlaintext_andWritesEncrypted() {
        val f = File(dir, "trivor_contacts.json")
        f.writeText("[{\"name\":\"Alt\"}]")
        assertEquals("[{\"name\":\"Alt\"}]", SecureFileStore.readText(f))

        SecureFileStore.writeText(f, "[{\"name\":\"Neu\"}]")
        assertTrue(SecureFileStore.isFileEncrypted(f))
        assertFalse(f.readText(Charsets.ISO_8859_1).contains("Neu"))
        assertEquals("[{\"name\":\"Neu\"}]", SecureFileStore.readText(f))
        assertFalse(File(dir, "trivor_contacts.json.tmp").exists())
    }

    @Test
    fun migration_encryptsPlainFile_withIdenticalContent() {
        val f = File(dir, "media_1.jpg")
        val original = ByteArray(5000) { (it % 251).toByte() }
        f.writeBytes(original)

        assertTrue(SecureFileStore.migrateFile(f))
        assertTrue(SecureFileStore.isFileEncrypted(f))
        assertArrayEquals(original, SecureFileStore.readBytes(f))
    }

    @Test
    fun migration_isIdempotent() {
        val f = File(dir, "trivor_chat_x.json")
        f.writeText("[]")
        assertTrue(SecureFileStore.migrateFile(f))
        val first = f.readBytes()
        assertTrue(SecureFileStore.migrateFile(f))
        assertArrayEquals(first, f.readBytes())
        assertEquals("[]", SecureFileStore.readText(f))
    }

    @Test
    fun migration_ofMissingFile_doesNothing() {
        assertFalse(SecureFileStore.migrateFile(File(dir, "gibt_es_nicht.json")))
    }

    @Test
    fun chunkedBox_roundTrip_andTamperDetection() {
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 3 }, "AES")
        val b = AesGcmBox({ key }, chunked = true)
        for (n in listOf(0, 1, 256 * 1024 - 1, 256 * 1024, 256 * 1024 + 1, 1_300_000)) {
            val plain = ByteArray(n).also { java.util.Random(n.toLong()).nextBytes(it) }
            val sealed = b.encrypt(plain)
            org.junit.Assert.assertArrayEquals(plain, b.decrypt(sealed))
            // Unverändertes Dateiformat: auch am Stück lesbar.
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(javax.crypto.Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, sealed, 4, 12))
            org.junit.Assert.assertArrayEquals(plain, c.doFinal(sealed, 16, sealed.size - 16))
            for (at in listOf(16, sealed.size / 2, sealed.size - 1)) {
                val bad = sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
                org.junit.Assert.assertThrows(Exception::class.java) { b.decrypt(bad) }
            }
        }
    }

    /** Mit sofortigem Speichern (PIN, Einstellungen, Tresor-Schlüssel) entsteht dieselbe Datei, ohne Reste. */
    @Test
    fun durableWrite_replacesTheFile_andLeavesNoTempFile() {
        val f = File(dir, "pin.json")
        SecureFileStore.writeAtomically(f, "alt".toByteArray(), durable = true)
        SecureFileStore.writeAtomically(f, "neu".toByteArray(), durable = true)
        assertEquals("neu", f.readText())
        SecureFileStore.writeText(f, "geheim", durable = true)
        assertEquals("geheim", SecureFileStore.readText(f))
        assertEquals(listOf("pin.json"), dir.list()?.toList())
    }
}
