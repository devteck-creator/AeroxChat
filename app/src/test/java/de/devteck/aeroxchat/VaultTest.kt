package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AesGcmBox
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.crypto.Vault
import de.devteck.aeroxchat.crypto.VaultLockedException
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.util.Inbox
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.spec.SecretKeySpec

/** Starker Schutz: Tresor-Dateien, gesperrter Zustand, Umschlüsseln und Briefkasten. */
class VaultTest {
    private lateinit var dir: File
    private val normalKey = SecretKeySpec(ByteArray(32) { 1 }, "AES")
    private val dataKey = SecretKeySpec(ByteArray(32) { 2 }, "AES")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("vault").toFile()
        SecureFileStore.useBoxForTesting(AesGcmBox({ normalKey }))
        Vault.forget()
    }

    @After
    fun tearDown() {
        Vault.forget()
        Vault.onLock = {}
        SecureFileStore.useBoxForTesting(null)
        dir.deleteRecursively()
    }

    private fun file(name: String) = File(dir, name)
    private fun head(f: File) = String(f.readBytes().copyOfRange(0, 4))
    private fun enable() {
        file(Vault.KEY_FILE).writeText("x")
        Vault.unlockWith(dataKey)
    }

    private fun expectLocked(block: () -> Unit) {
        try { block(); fail("sollte gesperrt sein") } catch (_: VaultLockedException) {}
    }

    @Test
    fun withoutStrongProtection_nothingChanges() {
        SecureFileStore.writeText(file("trivor_chat_a.json"), "hallo")
        assertEquals("AXE1", head(file("trivor_chat_a.json")))
        assertFalse(Vault.isLocked(dir))
    }

    @Test
    fun onlyChatsMediaAndReceiveKeys_goIntoVault() {
        enable()
        listOf("trivor_chat_a.json", "media_1.jpg", "trivor_prekeys.json", "trivor_enckey.json").forEach {
            SecureFileStore.writeText(file(it), "x")
            assertEquals(it, "AXV1", head(file(it)))
            assertTrue(SecureFileStore.isFileEncrypted(file(it)))
        }
        listOf("trivor_contacts.json", "avatar_A.jpg", "trivor_outbox.json").forEach {
            SecureFileStore.writeText(file(it), "x")
            assertEquals(it, "AXE1", head(file(it)))
        }
    }

    @Test
    fun locked_cannotReadOrOverwrite() {
        enable()
        val f = file("trivor_chat_a.json")
        SecureFileStore.writeText(f, "geheim")
        val before = f.readBytes()
        Vault.lock()
        assertTrue(Vault.isLocked(dir))
        expectLocked { SecureFileStore.readText(f) }
        expectLocked { SecureFileStore.writeText(f, "leer") }
        assertArrayEquals(before, f.readBytes())
        Vault.unlockWith(dataKey)
        assertEquals("geheim", SecureFileStore.readText(f))
    }

    @Test
    fun migrationAtStartup_doesNotEncryptVaultFilesTwice() {
        enable()
        val f = file("media_1.jpg")
        SecureFileStore.writeText(f, "bild")
        val before = f.readBytes()
        assertTrue(SecureFileStore.migrateFile(f))
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun convertAll_movesInAndOut_andSurvivesMixedState() {
        SecureFileStore.writeText(file("trivor_chat_a.json"), "alt")
        SecureFileStore.writeText(file("trivor_chat_b.json"), "zwei")
        SecureFileStore.writeText(file("trivor_contacts.json"), "k")
        enable()
        SecureFileStore.writeText(file("trivor_chat_b.json"), "neu") // schon im Tresor, a noch nicht
        assertEquals("alt", SecureFileStore.readText(file("trivor_chat_a.json")))

        assertEquals(0, Vault.convertAll(dir, intoVault = true))
        assertEquals("AXV1", head(file("trivor_chat_a.json")))
        assertEquals("AXE1", head(file("trivor_contacts.json")))

        assertEquals(0, Vault.convertAll(dir, intoVault = false))
        assertEquals("AXE1", head(file("trivor_chat_a.json")))
        assertEquals("alt", SecureFileStore.readText(file("trivor_chat_a.json")))
        assertEquals("neu", SecureFileStore.readText(file("trivor_chat_b.json")))
    }

    @Test
    fun preview_isSealed_andNotLostWhileLocked() {
        enable()
        val sealed = Vault.sealText(dir, "Hallo du")
        assertFalse(sealed.contains("Hallo"))
        assertEquals("Hallo du", Vault.openText(sealed))
        Vault.lock()
        assertEquals(sealed, Vault.openText(sealed))
        assertEquals(sealed, Vault.sealText(dir, sealed))
        assertEquals("", Vault.sealText(dir, "Klartext darf gesperrt nicht gespeichert werden"))
    }

    @Test
    fun locksOnlyAfterGracePeriod() {
        enable()
        var cleared = 0
        Vault.onLock = { cleared++ }
        Vault.onBackground(1_000L)
        Vault.onForeground(0L, 1_000L + 59_000L)
        assertFalse(Vault.isLocked(dir))
        Vault.onBackground(1_000L)
        Vault.lockIfDue(0L, 1_000L + 60_000L)
        assertTrue(Vault.isLocked(dir))
        assertEquals(1, cleared)
    }

    @Test
    fun inbox_keepsOrder_andOnlyDeletesAfterHandling() {
        fun env(id: String) = EncryptedMessageEnvelope(id, "AER-1", "AER-2", "AX3.abc", "", "", 5L, "text", 7L)
        Inbox.put(dir, env("eins"), now = 100L)
        Inbox.put(dir, env("zwei"), now = 100L)
        Inbox.put(dir, env("drei"), now = 101L)
        val seen = mutableListOf<String>()
        Inbox.drain(dir) { seen.add(it.messageId); it.messageId != "zwei" }
        assertEquals(listOf("eins", "zwei"), seen)
        seen.clear()
        Inbox.drain(dir) { assertEquals(env(it.messageId), it); seen.add(it.messageId); true }
        assertEquals(listOf("zwei", "drei"), seen)
        assertTrue(Inbox.isEmpty(dir))
    }
}

/** Solange die eigene Kamera oder Dateiauswahl offen ist, wird später gesperrt. */
class VaultExternalResultTest {
    private val dataKey = SecretKeySpec(ByteArray(32) { 2 }, "AES")

    @After
    fun tearDown() = Vault.forget()

    @Test
    fun cameraOpenForTwoMinutes_doesNotLock_butFiveMinutesDoes() {
        val dir = Files.createTempDirectory("vault").toFile()
        File(dir, Vault.KEY_FILE).writeText("x")
        Vault.unlockWith(dataKey)
        Vault.expectResult()
        Vault.onBackground(1_000L)
        Vault.onForeground(0L, 1_000L + 120_000L)
        assertFalse(Vault.isLocked(dir))
        // Beim nächsten Verlassen ohne Kamera gilt wieder die kurze Zeit.
        Vault.onBackground(1_000L)
        Vault.lockIfDue(0L, 1_000L + 60_000L)
        assertTrue(Vault.isLocked(dir))
        Vault.unlockWith(dataKey)
        Vault.expectResult()
        Vault.onBackground(1_000L)
        Vault.lockIfDue(0L, 1_000L + 300_000L)
        assertTrue(Vault.isLocked(dir))
        dir.deleteRecursively()
    }
}
