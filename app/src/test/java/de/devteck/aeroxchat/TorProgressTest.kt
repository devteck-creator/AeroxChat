package de.devteck.aeroxchat

import de.devteck.aeroxchat.tor.Stopwatch
import de.devteck.aeroxchat.tor.TorProgress
import de.devteck.aeroxchat.tor.TorProgress.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorProgressTest {
    @Test
    fun zaehltBisZumEndeUndBleibtDannStehen() {
        val w = Stopwatch()
        w.begin(10_000)
        assertEquals(4L, w.seconds(14_900))
        assertFalse(w.isDone())
        w.done(17_000)
        w.done(60_000)
        assertTrue(w.isDone())
        assertEquals(7L, w.seconds(90_000))
        w.begin(100_000)
        assertFalse(w.isDone())
        assertEquals(2L, w.seconds(102_000))
    }

    @Test
    fun zeigtDauerUndFortschritt() {
        assertEquals("Tor startet … 45 %", TorProgress(Phase.STARTING, 45, 3).title())
        assertEquals("Seit 3 s. Meist dauert es unter 20 Sekunden.", TorProgress(Phase.STARTING, 45, 3).detail())
        assertTrue(TorProgress(Phase.CONNECTING, 100, 20).detail().startsWith("Seit 20 s. Das dauert länger"))
        assertEquals("Verbunden", TorProgress(Phase.READY, 100, 7, receiving = true).title())
        assertEquals("Bereit zum Senden", TorProgress(Phase.READY, 100, 7).title())
        assertEquals("Aufbau hat 7 s gedauert.", TorProgress(Phase.READY, 100, 7).detail())
    }

    @Test
    fun schreibtZeitenLesbar() {
        assertEquals("unter 1 s", TorProgress.time(0))
        assertEquals("59 s", TorProgress.time(59))
        assertEquals("1 min 5 s", TorProgress.time(65))
        assertEquals("über 2 h", TorProgress.time(7_300))
    }
}
