package de.devteck.aeroxchat

import de.devteck.aeroxchat.security.EmergencyPin
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EmergencyPinTest {
    @Test
    fun validPinPasses() {
        assertNull(EmergencyPin.validate("4821", 4, false))
        assertNull(EmergencyPin.validate("482150", 6, false))
    }

    @Test
    fun withoutAppPinNotAllowed() {
        assertNotNull(EmergencyPin.validate("4821", 0, false))
    }

    @Test
    fun wrongLengthOrNonDigitsRejected() {
        assertNotNull(EmergencyPin.validate("482", 4, false))
        assertNotNull(EmergencyPin.validate("48211", 4, false))
        assertNotNull(EmergencyPin.validate("48a1", 4, false))
        assertNotNull(EmergencyPin.validate("", 4, false))
    }

    @Test
    fun sameAsNormalPinRejected() {
        assertNotNull(EmergencyPin.validate("4821", 4, true))
    }
}
