package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiveViaTorTest {
    @Test
    fun ausBisDerNutzerEsEinschaltet() {
        assertFalse(AppSettings.Values().receiveViaTor)
        // Einstellungen aus 2.8.2 kennen den Schalter nicht.
        assertFalse(AppSettings.fromJson("{\"v\":1,\"sendViaTor\":true}").receiveViaTor)
    }

    @Test
    fun bleibtNachDemSpeichernAn() {
        val v = AppSettings.Values().withReceiveViaTor(true)
        assertEquals(v, AppSettings.fromJson(AppSettings.toJson(v)))
    }

    /** Sonst zeigte das Senden dem Server die IP-Adresse, die der Empfang verbirgt. */
    @Test
    fun empfangGehtNurZusammenMitDemSenden() {
        val off = AppSettings.Values(sendViaTor = false)
        assertTrue(off.withReceiveViaTor(true).sendViaTor)
        assertFalse(off.withReceiveViaTor(true).withSendViaTor(false).receiveViaTor)
        assertTrue(off.withReceiveViaTor(true).withReceiveViaTor(false).sendViaTor)
        assertTrue(AppSettings.fromJson("{\"sendViaTor\":false,\"receiveViaTor\":true}").sendViaTor)
        assertFalse(off.withSendViaTor(true).receiveViaTor)
    }
}
