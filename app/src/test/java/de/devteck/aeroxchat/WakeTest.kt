package de.devteck.aeroxchat

import de.devteck.aeroxchat.service.Wake
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeTest {
    /** Nur geschlafene Zeit macht eine Verbindung unsicher. Ist das Handy wach, prüfen sie die Lebenszeichen selbst. */
    @Test
    fun onlySleepMakesAConnectionStale() {
        assertFalse(Wake.isStale(asleepNow = 5_000_000L, asleepWhenConnected = 5_000_000L))
        assertFalse(Wake.isStale(5_000_000L + Wake.STALE_MS - 1, 5_000_000L))
        assertTrue(Wake.isStale(5_000_000L + Wake.STALE_MS, 5_000_000L))
        assertTrue(Wake.isStale(Wake.EVERY_MS, 0L))
    }
}
