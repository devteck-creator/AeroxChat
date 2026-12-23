package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.LocalStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random

/** Prüft das sichere Löschen einzelner Dateien (blockweise überschreiben, dann löschen). */
class WipeFileTest {

    private fun tempDir(): File = Files.createTempDirectory("wipetest").toFile()

    @Test
    fun wipe_deletesFile() {
        val dir = tempDir()
        val f = File(dir, "a.bin").apply { writeBytes(ByteArray(1000) { 7 }) }
        LocalStorageManager.wipeFileSecurely(f)
        assertFalse(f.exists())
        dir.deleteRecursively()
    }

    @Test
    fun wipe_overwritesContentWithZeros_beforeDeleting() {
        val dir = tempDir()
        val f = File(dir, "b.bin")
        val bytes = ByteArray(300_000).also { Random(1).nextBytes(it) }   // mehrere 64-KB-Blöcke und ein Rest
        f.writeBytes(bytes)
        // Zweiter Name auf dieselben Daten: bleibt nach dem Löschen bestehen und zeigt, was wirklich auf dem Datenträger stand.
        val link = File(dir, "link.bin")
        try { Files.createLink(link.toPath(), f.toPath()) } catch (e: Exception) { assumeTrue("Hardlinks nicht möglich", false) }

        LocalStorageManager.wipeFileSecurely(f)

        assertFalse(f.exists())
        val after = link.readBytes()
        assertEquals(bytes.size, after.size)
        assertTrue("Alle Bytes müssen 0 sein", after.all { it == 0.toByte() })
        dir.deleteRecursively()
    }

    @Test
    fun wipe_largeFile_works() {
        val dir = tempDir()
        val f = File(dir, "big.bin")
        f.outputStream().use { o -> val blk = ByteArray(1 shl 20) { 9 }; repeat(40) { o.write(blk) } }   // 40 MB
        LocalStorageManager.wipeFileSecurely(f)
        assertFalse(f.exists())
        dir.deleteRecursively()
    }

    @Test
    fun wipe_nullAndMissingFile_doNothing() {
        LocalStorageManager.wipeFileSecurely(null)
        LocalStorageManager.wipeFileSecurely(File("/gibt/es/nicht.bin"))
    }

    @Test
    fun wipe_emptyFile_isDeleted() {
        val dir = tempDir()
        val f = File(dir, "empty.bin").apply { createNewFile() }
        LocalStorageManager.wipeFileSecurely(f)
        assertFalse(f.exists())
        dir.deleteRecursively()
    }
}
