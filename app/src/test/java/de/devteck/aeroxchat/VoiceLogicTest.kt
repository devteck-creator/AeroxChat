package de.devteck.aeroxchat

import de.devteck.aeroxchat.ui.chat.VoiceLogic
import de.devteck.aeroxchat.util.VoiceMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLogicTest {
    @Test
    fun timeAndSpeedLabels() {
        assertEquals("0:00", VoiceLogic.time(-5))
        assertEquals("0:09", VoiceLogic.time(9_999))
        assertEquals("12:05", VoiceLogic.time(725_000))
        assertEquals("1:00:07", VoiceLogic.time(3_607_000))
        assertEquals("1×", VoiceLogic.speedLabel(1f))
        assertEquals("1,5×", VoiceLogic.speedLabel(1.5f))
    }

    @Test
    fun speedGoesRound() {
        assertEquals(1.5f, VoiceLogic.nextSpeed(1f))
        assertEquals(2f, VoiceLogic.nextSpeed(1.5f))
        assertEquals(1f, VoiceLogic.nextSpeed(2f))
    }

    @Test
    fun seekingStaysInsideTheMessage() {
        assertEquals(30_000L, VoiceLogic.positionAt(0.5f, 60_000))
        assertEquals(0L, VoiceLogic.positionAt(-1f, 60_000))
        assertEquals(60_000L, VoiceLogic.positionAt(7f, 60_000))
        assertEquals(0L, VoiceLogic.positionAt(0.5f, 0))
        assertEquals(0L, VoiceLogic.positionAt(Float.NaN, 60_000))
        assertEquals(0f, VoiceLogic.fraction(5, 0))
        assertEquals(1f, VoiceLogic.fraction(70, 60))
    }

    @Test
    fun quietRecordingsAreLiftedAndSilenceStaysFlat() {
        val quiet = VoiceLogic.normalize(floatArrayOf(0.01f, 0.05f, 0.02f))
        assertEquals(1f, quiet[1], 0.0001f)
        assertTrue(quiet[0] < quiet[2])
        assertTrue(VoiceLogic.normalize(FloatArray(10) { 0.001f }).all { it == VoiceLogic.FLOOR })
        assertTrue(VoiceLogic.normalize(floatArrayOf(0f, 1f)).all { it in VoiceLogic.FLOOR..1f })
    }

    @Test
    fun missingValuesTakeTheNeighbour() {
        val v = VoiceLogic.normalize(floatArrayOf(-1f, 0.5f, -1f, 1f, -1f))
        assertEquals(v[1], v[0], 0f)
        assertEquals(v[1], v[2], 0f)
        assertEquals(1f, v[4], 0f)
        assertEquals(0, VoiceLogic.normalize(FloatArray(0)).size)
    }

    @Test
    fun resampleKeepsPeaksAndCount() {
        val values = FloatArray(96) { if (it == 50) 1f else 0.1f }
        for (n in listOf(1, 7, 40, 96, 200)) {
            val r = VoiceLogic.resample(values, n)
            assertEquals(n, r.size)
            assertEquals(1f, r.max(), 0f)
        }
        assertEquals(5, VoiceLogic.resample(FloatArray(0), 5).size)
        assertEquals(0, VoiceLogic.resample(values, 0).size)
    }

    @Test
    fun releasingTheMicButton() {
        assertEquals(VoiceLogic.Release.HANDS_FREE, VoiceLogic.release(200, 0f, 300f))
        assertEquals(VoiceLogic.Release.SEND, VoiceLogic.release(1_500, 100f, 300f))
        assertEquals(VoiceLogic.Release.CANCEL, VoiceLogic.release(1_500, 300f, 300f))
        assertEquals(VoiceLogic.Release.CANCEL, VoiceLogic.release(200, 400f, 300f))
    }

    @Test
    fun lockingClearsWavesAndStopsPlayback() {
        var stopped = 0
        VoiceMemory.onClear = { stopped++ }
        VoiceMemory.put("a", VoiceMemory.Wave(FloatArray(3), 1_000))
        assertNotNull(VoiceMemory.get("a"))
        VoiceMemory.clear()
        assertNull(VoiceMemory.get("a"))
        assertEquals(1, stopped)
        VoiceMemory.onClear = null
        repeat(500) { VoiceMemory.put("w$it", VoiceMemory.Wave(FloatArray(1), 1)) }
        assertNull(VoiceMemory.get("w0"))
        assertNotNull(VoiceMemory.get("w499"))
        VoiceMemory.clear()
    }
}
