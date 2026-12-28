package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.LocalStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ReceivedTypeTest {
    private fun wire(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    /** Bis 2.9.1 kam ein Text ab etwa 300 Zeichen nur als das Wort „Sprachnachricht“ an. */
    @Test
    fun longTextStaysText() {
        for (n in listOf(1, 290, 300, 301, 600, 20_000)) assertEquals("text", LocalStorageManager.receivedType("text", wire("Hallo du! ".repeat(n).take(n))))
        for (t in listOf("ftypisom", "RIFF", "#!AMR")) assertEquals("text", LocalStorageManager.receivedType("text", wire(t)))
    }

    @Test
    fun mediaKeepsItsType() {
        val voice = Base64.getEncoder().encodeToString(ByteArray(900) { (it * 7).toByte() })
        for (t in listOf("audio", "image", "video")) assertEquals(t, LocalStorageManager.receivedType(t, voice))
    }

    @Test
    fun storedLinksAndListsAreNoRecordings() {
        val link = "https://example.org/" + "a1b2".repeat(150)
        val list = "Zeile-eins\n".repeat(60)
        assertEquals("text", LocalStorageManager.detectMessageType("text", link))
        assertEquals("text", LocalStorageManager.detectMessageType("text", list))
        assertFalse(LocalStorageManager.looksLikeBase64Data(link, 200))
        // Sehr alte Aufnahmen ohne eigene Kennung werden weiter erkannt, auch mit Zeilenumbrüchen.
        val old = Base64.getMimeEncoder().encodeToString(ByteArray(900) { (it * 7).toByte() })
        assertTrue(LocalStorageManager.looksLikeBase64Data(old, 400))
        assertEquals("audio", LocalStorageManager.detectMessageType("text", old))
    }
}
