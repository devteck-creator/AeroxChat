package de.devteck.aeroxchat

import de.devteck.aeroxchat.security.PinHasher
import de.devteck.aeroxchat.util.LocalStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SecurityAndStorageTest {

    // Wenige Iterationen, damit die Tests schnell laufen. Das Verfahren ist identisch.
    private val fast = 1_000

    @Test
    fun pinHash_acceptsCorrectPin() {
        val stored = PinHasher.hash("123456", fast)
        assertTrue(PinHasher.verify("123456", stored))
    }

    @Test
    fun pinHash_rejectsWrongPin() {
        val stored = PinHasher.hash("1234", fast)
        assertFalse(PinHasher.verify("1235", stored))
        assertFalse(PinHasher.verify("", stored))
        assertFalse(PinHasher.verify("12345", stored))
    }

    @Test
    fun pinHash_usesRandomSaltAndNeverStoresPin() {
        val a = PinHasher.hash("4321", fast)
        val b = PinHasher.hash("4321", fast)
        assertNotEquals(a.saltB64, b.saltB64)
        assertNotEquals(a.hashB64, b.hashB64)
        assertFalse(a.hashB64.contains("4321"))
    }

    @Test
    fun pinHash_brokenStoredValueIsRejected() {
        assertFalse(PinHasher.verify("1234", PinHasher.Hashed("%%%", "%%%", fast)))
    }

    @Test
    fun atomicWrite_createsAndReplacesFile_withoutLeavingTempFile() {
        val dir = Files.createTempDirectory("aerox-test").toFile()
        try {
            val f = File(dir, "trivor_contacts.json")
            LocalStorageManager.writeFileAtomically(f, "[1]")
            assertEquals("[1]", f.readText())
            LocalStorageManager.writeFileAtomically(f, "[1,2]")
            assertEquals("[1,2]", f.readText())
            assertFalse(File(dir, "trivor_contacts.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appOwnedDataFiles_areRecognised() {
        assertTrue(LocalStorageManager.isAppOwnedDataFile("trivor_contacts.json"))
        assertTrue(LocalStorageManager.isAppOwnedDataFile("media_1700000000.jpg"))
        assertTrue(LocalStorageManager.isAppOwnedDataFile("avatar_AER-1234-5678-9ABC.jpg"))
        assertTrue(LocalStorageManager.isAppOwnedDataFile("profile_avatar.jpg"))
        assertFalse(LocalStorageManager.isAppOwnedDataFile("something_else.txt"))
    }
}
