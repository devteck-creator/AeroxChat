package de.devteck.aeroxchat

import de.devteck.aeroxchat.security.PinAttemptPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAttemptPolicyTest {
    @Test
    fun wipesOnlyFromSeventhAttempt() {
        for (n in 0..6) assertFalse("n=$n", PinAttemptPolicy.shouldWipe(n))
        assertTrue(PinAttemptPolicy.shouldWipe(7))
        assertTrue(PinAttemptPolicy.shouldWipe(8))
    }

    @Test
    fun cooldownsGrow() {
        assertEquals(0L, PinAttemptPolicy.cooldownSeconds(1))
        assertEquals(0L, PinAttemptPolicy.cooldownSeconds(2))
        assertEquals(30L, PinAttemptPolicy.cooldownSeconds(3))
        assertEquals(60L, PinAttemptPolicy.cooldownSeconds(4))
        assertEquals(120L, PinAttemptPolicy.cooldownSeconds(5))
        assertEquals(300L, PinAttemptPolicy.cooldownSeconds(6))
    }
}
