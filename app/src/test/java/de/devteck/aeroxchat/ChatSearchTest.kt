package de.devteck.aeroxchat

import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.ui.chat.ChatSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatSearchTest {
    private fun msg(id: String, text: String, t: Long, type: String = "text", deleted: Boolean = false) =
        ChatMessage(id = id, senderId = "A", recipientId = "B", text = text, timestamp = t, isFromMe = true, msgType = type, isDeleted = deleted)

    @Test
    fun findsCaseInsensitiveInChronologicalOrder() {
        val list = listOf(msg("c", "Treffen um acht", 3000), msg("a", "Hallo Welt", 2000), msg("b", "hallo zusammen", 5000))
        assertEquals(listOf("a", "b"), ChatSearch.findMatches(list, "HALLO"))
    }

    @Test
    fun emptyOrBlankQueryFindsNothing() {
        val list = listOf(msg("a", "Hallo", 2000))
        assertEquals(emptyList<String>(), ChatSearch.findMatches(list, ""))
        assertEquals(emptyList<String>(), ChatSearch.findMatches(list, "   "))
    }

    @Test
    fun ignoresMediaSystemAndDeleted() {
        val list = listOf(
            msg("img", "pfad/media_1.jpg", 2000, "image"),
            msg("aud", "x".repeat(300), 3000, "audio"),
            msg("sys", "⚠️ Hallo Warnung", 4000),
            msg("ctl", "[TRIVOR_READ:abc]", 5000),
            msg("del", "Hallo gelöscht", 6000, deleted = true),
            msg("ok", "Hallo", 7000)
        )
        assertEquals(listOf("ok"), ChatSearch.findMatches(list, "hallo"))
    }

    @Test
    fun longDataWithoutSpacesIsNotText() {
        assertNull(ChatSearch.searchableText(msg("d", "a".repeat(250), 2000)))
        assertEquals("a".repeat(150), ChatSearch.searchableText(msg("d", "a".repeat(150), 2000)))
    }

    @Test
    fun searchesFileNames() {
        val file = msg("f", "{\"filename\":\"Rechnung März.pdf\",\"data\":\"xyz\"}", 2000, "file")
        assertEquals(listOf("f"), ChatSearch.findMatches(listOf(file), "rechnung"))
        assertEquals(emptyList<String>(), ChatSearch.findMatches(listOf(file), "xyz"))
    }

    @Test
    fun highlightRangesAreFoundWithoutOverlap() {
        assertEquals(listOf(0..1, 4..5), ChatSearch.highlightRanges("abxxab", "AB"))
        assertEquals(listOf(0..1), ChatSearch.highlightRanges("aaa", "aa"))
        assertEquals(emptyList<IntRange>(), ChatSearch.highlightRanges("abc", ""))
    }

    @Test
    fun stepWrapsAround() {
        assertEquals(2, ChatSearch.step(0, 3, older = true))
        assertEquals(0, ChatSearch.step(2, 3, older = false))
        assertEquals(1, ChatSearch.step(2, 3, older = true))
        assertEquals(0, ChatSearch.step(0, 0, older = true))
    }
}
