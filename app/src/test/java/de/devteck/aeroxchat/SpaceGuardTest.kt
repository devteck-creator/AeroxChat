package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AesGcmBox
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.util.Fetched
import de.devteck.aeroxchat.util.SpaceGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.spec.SecretKeySpec

class SpaceGuardTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val mb = 1024L * 1024
    private var free = 100 * mb
    private var total = 1000 * mb
    private val guard = SpaceGuard({ free }, { total })

    @Before
    fun setUp() = SecureFileStore.useBoxForTesting(AesGcmBox({ SecretKeySpec(ByteArray(32) { 7 }, "AES") }))

    @After
    fun tearDown() = SecureFileStore.useBoxForTesting(null)

    @Test
    fun largeMessageNeedsMoreRoomThanASmallOne() {
        assertTrue(guard.enough((40 * mb).toInt()))
        free = 60 * mb
        assertFalse(guard.enough((40 * mb).toInt()))
        assertTrue(guard.enough(3000))
        free = 5 * mb
        assertFalse(guard.enough(0))
    }

    /** Lässt sich der Platz nicht feststellen, darf der Empfang nicht stehen bleiben. */
    @Test
    fun unknownSizeDoesNotStopReceiving() {
        free = 0; total = 0
        assertTrue(guard.enough(1000))
    }

    @Test
    fun waitsUntilTimeIsUpOrRoomWasMade() {
        free = 2 * mb
        assertFalse(guard.waits(0))
        guard.failed(0)
        assertTrue(guard.waits(59_000))
        assertFalse(guard.waits(60_000))
        guard.failed(60_000)
        assertTrue(guard.waits(60_000 + 299_000))
        free = 50 * mb
        assertFalse(guard.waits(61_000))
    }

    @Test
    fun manyFailuresAtOnceCountOnce() {
        free = 2 * mb
        repeat(10) { guard.failed(it.toLong()) }
        assertFalse(guard.waits(60_000))
    }

    @Test
    fun successIsReportedOnceAfterAShortage() {
        assertFalse(guard.succeeded())
        free = 2 * mb
        guard.failed(0)
        assertTrue(guard.isShort)
        assertTrue(guard.succeeded())
        assertFalse(guard.succeeded())
        assertFalse(guard.waits(1))
    }

    /** Ein voller Speicher darf eine Nachricht nie nach drei Versuchen verwerfen. */
    @Test
    fun postponedTriesDoNotCount() {
        val f = Fetched(tmp.root)
        repeat(10) {
            assertTrue(f.begin("r1"))
            f.postponed("r1")
        }
        assertEquals(emptyList<String>(), f.toConfirm())
        repeat(Fetched.MAX_TRIES) { assertTrue(f.begin("r1")) }
        assertFalse(f.begin("r1"))
    }

    @Test
    fun failedWriteKeepsTheOldFileAndLeavesNoRest() {
        val file = File(tmp.root, "a.json")
        SecureFileStore.writeText(file, "alt")
        // Ein Ordner an der Stelle der Zwischendatei: Schreiben scheitert.
        val block = File(tmp.root, "a.json.tmp").apply { mkdir() }
        val failed = try { SecureFileStore.writeText(file, "neu"); false } catch (_: java.io.IOException) { true }
        assertTrue(failed)
        assertEquals("alt", SecureFileStore.readText(file))
        assertFalse(block.exists())
    }
}
