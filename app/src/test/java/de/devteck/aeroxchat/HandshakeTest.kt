package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.E2ee
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.util.Handshake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HandshakeTest {
    private fun contact(pending: Boolean, last: String) =
        Contact(id = "1x", name = "n", trivorId = "AER-0000-0000-0001", publicKeyBase64 = "", isPending = pending, lastMessage = last)

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())

    @Test
    fun onlyOwnOpenRequestCanBeConfirmed() {
        assertTrue(Handshake.acceptsConfirm(contact(true, Handshake.WAITING)))
        assertFalse(Handshake.acceptsConfirm(null))
        assertFalse(Handshake.acceptsConfirm(contact(true, "Möchte Sie als Kontakt hinzufügen")))
        assertFalse(Handshake.acceptsConfirm(contact(false, "Chat gestartet")))
    }

    @Test
    fun requestAndConfirmCarryNoProfileAndAreStillRecognised() {
        assertEquals(E2ee.Kind.REQUEST, E2ee.kindOfPlainPayload(b64(Handshake.REQUEST)))
        assertEquals(E2ee.Kind.CONFIRM, E2ee.kindOfPlainPayload(b64(Handshake.CONFIRM)))
        // Das Profil ist eine gewöhnliche Nachricht und wird deshalb verschlüsselt.
        assertEquals(E2ee.Kind.OTHER, E2ee.kindOfPlainPayload(b64("[TRIVOR_PROFILE_UPDATE:Name:]")))
    }
}
