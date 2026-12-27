package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AesGcmBox
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.util.Fetched
import de.devteck.aeroxchat.util.LargeRetry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.spec.SecretKeySpec

class FetchedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() = SecureFileStore.useBoxForTesting(AesGcmBox({ SecretKeySpec(ByteArray(32) { 7 }, "AES") }))

    @After
    fun tearDown() = SecureFileStore.useBoxForTesting(null)

    @Test
    fun storedMessageIsConfirmedOnce() {
        val f = Fetched(tmp.root)
        assertTrue(f.begin("a"))
        assertTrue("noch nicht gespeichert", f.toConfirm().isEmpty())
        f.finished("a")
        assertEquals(listOf("a"), f.toConfirm())
        f.confirmed(listOf("a"))
        assertTrue(f.toConfirm().isEmpty())
    }

    @Test
    fun repeatedMessageIsSkippedButConfirmedAgain() {
        val f = Fetched(tmp.root)
        f.begin("a"); f.finished("a"); f.confirmed(listOf("a"))
        assertFalse(f.begin("a"))
        assertEquals(listOf("a"), f.toConfirm())
    }

    @Test
    fun failedMessageIsTriedAgainAndGivenUpAfterThreeTimes() {
        val f = Fetched(tmp.root)
        repeat(Fetched.MAX_TRIES) {
            assertTrue(f.begin("a"))
            assertTrue(f.toConfirm().isEmpty())
        }
        assertFalse(f.begin("a"))
        assertEquals(listOf("a"), f.toConfirm())
    }

    /** Beendet eine Nachricht die App jedes Mal, darf das nicht endlos so weitergehen. */
    @Test
    fun triesSurviveACrash() {
        repeat(Fetched.MAX_TRIES) { assertTrue(Fetched(tmp.root).begin("a")) }
        val f = Fetched(tmp.root)
        assertFalse(f.begin("a"))
        assertEquals(listOf("a"), f.toConfirm())
        assertTrue(f.begin("b"))
    }

    @Test
    fun serverWithoutNumbersWorksAsBefore() {
        val f = Fetched(tmp.root)
        repeat(5) { assertTrue(f.begin("")) }
        f.finished("")
        assertTrue(f.toConfirm().isEmpty())
    }

    @Test
    fun confirmsInParts() {
        val f = Fetched(tmp.root)
        val all = List(Fetched.PER_REQUEST + 5) { "r$it" }
        all.forEach { f.begin(it); f.finished(it) }
        val first = f.toConfirm()
        assertEquals(Fetched.PER_REQUEST, first.size)
        f.confirmed(first)
        assertEquals(all.takeLast(5), f.toConfirm())
    }

    @Test
    fun largeTransfersWaitLongerEachTime() {
        val r = LargeRetry()
        val min = 60_000L
        assertFalse(r.isPaused(0))
        var now = 1_000L
        for (wait in listOf(1, 5, 15, 60, 60)) {
            r.failed(now)
            assertTrue(r.isPaused(now + wait * min - 1))
            assertFalse(r.isPaused(now + wait * min))
            now += wait * min
        }
        r.networkBack()
        assertFalse(r.isPaused(now))
        r.failed(now)
        r.networkBack()
        assertTrue("nicht bei jedem Funkloch sofort", r.isPaused(now + min - 1))
        assertFalse(r.isPaused(now + min))
        r.failed(now)
        r.succeeded()
        assertFalse(r.isPaused(now))
    }
}
