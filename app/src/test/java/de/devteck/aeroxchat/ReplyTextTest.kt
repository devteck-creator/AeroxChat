package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.ReplyText
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyTextTest {
    @Test
    fun repliesSurviveTheWire() {
        for ((text, quote) in listOf("Ja" to "Kommst du?", "a]b" to "[x] \"Zitat\"", "Zeile 1\nZeile 2 😀" to "Bild", "[TRIVOR_X]" to "]")) {
            val wire = ReplyText.encode(text, quote)
            assertFalse(ReplyText.isUnknownControl(wire))
            assertEquals(text to quote, ReplyText.decode(wire))
        }
    }

    /** So lesen es die Fassungen bis 2.9.1: Was mit [TRIVOR_ beginnt, werfen sie weg, JSON verstehen sie. */
    @Test
    fun olderVersionsCanReadIt() {
        val wire = ReplyText.encode("Ja klar", "Kommst du?")
        assertFalse(wire.startsWith("[TRIVOR_"))
        assertEquals("Ja klar", JSONObject(wire).optString("text"))
        assertEquals("Kommst du?", JSONObject(wire).optString("quote"))
    }

    @Test
    fun repliesFromOlderVersionsAreNoLongerDropped() {
        assertFalse(ReplyText.isUnknownControl("[TRIVOR_REPLY:Bild]Schön"))
        assertEquals("Schön" to "Bild", ReplyText.decode("[TRIVOR_REPLY:Bild]Schön"))
        assertEquals("[TRIVOR_REPLY:kaputt" to null, ReplyText.decode("[TRIVOR_REPLY:kaputt"))
        assertTrue(ReplyText.isUnknownControl("[TRIVOR_NEUES:1]"))
    }

    @Test
    fun plainTextStaysPlain() {
        assertEquals("Hallo" to null, ReplyText.decode("Hallo"))
        assertEquals("[ok] gut" to null, ReplyText.decode("[ok] gut"))
        assertFalse(ReplyText.isUnknownControl("Hallo"))
    }
}
