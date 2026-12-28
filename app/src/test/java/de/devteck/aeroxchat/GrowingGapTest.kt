package de.devteck.aeroxchat

import de.devteck.aeroxchat.tor.GrowingGap
import org.junit.Assert.assertEquals
import org.junit.Test

class GrowingGapTest {
    private fun times(g: GrowingGap, until: Int) = (0..until).filter { g.due(it * 1_000L) }

    @Test
    fun gapsGrowWhileNothingWorks() = assertEquals(listOf(0, 12, 36, 84, 174, 264), times(GrowingGap(12_000, 90_000), 300))

    @Test
    fun successStartsOver() {
        val g = GrowingGap(12_000, 90_000)
        times(g, 40)
        g.reset()
        assertEquals(false, g.due(47_000))
        assertEquals(true, g.due(48_000))
    }

    @Test
    fun anotherStepCounts() {
        val g = GrowingGap(12_000, 90_000)
        g.touch(5_000)
        assertEquals(false, g.due(16_000))
        assertEquals(true, g.due(17_000))
    }
}
