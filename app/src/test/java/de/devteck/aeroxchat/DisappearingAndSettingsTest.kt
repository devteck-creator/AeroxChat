package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.AppSettings
import de.devteck.aeroxchat.util.Disappearing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisappearingAndSettingsTest {

    @Test
    fun expiryIsCreatedPlusDuration() {
        assertEquals(1_000L + Disappearing.DAY_MS, Disappearing.expiresAt(1_000L, Disappearing.DAY_MS))
        assertEquals(0L, Disappearing.expiresAt(1_000L, 0L))
    }

    @Test
    fun expiredOnlyWhenTimeReached() {
        assertFalse(Disappearing.isExpired(0L, 10_000L))
        assertFalse(Disappearing.isExpired(10_001L, 10_000L))
        assertTrue(Disappearing.isExpired(10_000L, 10_000L))
        assertTrue(Disappearing.isExpired(5_000L, 10_000L))
    }

    @Test
    fun controlMessageRoundTrip() {
        for (ms in Disappearing.OPTIONS) {
            assertEquals(ms, Disappearing.parseControl(Disappearing.controlText(ms)))
        }
    }

    @Test
    fun invalidControlMessagesAreRejected() {
        assertNull(Disappearing.parseControl("[TRIVOR_DISAPPEAR:12345]"))
        assertNull(Disappearing.parseControl("[TRIVOR_DISAPPEAR:abc]"))
        assertNull(Disappearing.parseControl("[TRIVOR_DISAPPEAR:-5]"))
        assertNull(Disappearing.parseControl("Hallo"))
        assertNull(Disappearing.parseControl("[TRIVOR_DISAPPEAR:3600000"))
    }

    @Test
    fun settingsRoundTrip() {
        val v = AppSettings.Values(screenshotProtection = false, lockDelayMs = 300_000L, hideNotificationNames = true, lockedCallAsked = true, batteryAsked = true)
        assertEquals(v, AppSettings.fromJson(AppSettings.toJson(v)))
    }

    @Test
    fun settingsDefaultsAndInvalidValues() {
        val d = AppSettings.fromJson("{}")
        assertTrue(d.screenshotProtection)
        assertEquals(AppSettings.DEFAULT_LOCK_DELAY_MS, d.lockDelayMs)
        assertFalse(d.hideNotificationNames)
        assertFalse(d.batteryAsked)
        assertFalse(d.lockedCallAsked)
        assertEquals(AppSettings.DEFAULT_LOCK_DELAY_MS, AppSettings.fromJson("{\"lockDelayMs\":7}").lockDelayMs)
    }
}

class ReadReceiptTest {
    @org.junit.Test
    fun receiptRoundTrip() {
        val ids = listOf("a-1", "b_2", "c3")
        org.junit.Assert.assertEquals(ids.toSet(), de.devteck.aeroxchat.util.Disappearing.parseReadReceipt(de.devteck.aeroxchat.util.Disappearing.readReceiptText(ids)))
    }

    @org.junit.Test
    fun receiptRejectsUnsafeIds() {
        val r = de.devteck.aeroxchat.util.Disappearing.parseReadReceipt("[TRIVOR_READ:ok1,../x,a b,]")
        org.junit.Assert.assertEquals(setOf("ok1"), r)
        org.junit.Assert.assertTrue(de.devteck.aeroxchat.util.Disappearing.parseReadReceipt("Hallo").isEmpty())
    }
}

class RemainingLabelTest {
    @org.junit.Test
    fun labels() {
        val d = de.devteck.aeroxchat.util.Disappearing
        org.junit.Assert.assertEquals("8 s", d.remainingLabel(8_000L, 0L))
        org.junit.Assert.assertEquals("1 s", d.remainingLabel(1L, 0L))
        org.junit.Assert.assertEquals("4:05 min", d.remainingLabel(245_000L, 0L))
        org.junit.Assert.assertEquals("1 Std", d.remainingLabel(3_600_000L, 0L))
        org.junit.Assert.assertEquals("2 Tage", d.remainingLabel(2 * 86_400_000L, 0L))
        org.junit.Assert.assertEquals("0 s", d.remainingLabel(0L, 5_000L))
    }
}
