package de.devteck.aeroxchat

import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.ui.chat.ChatSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalSearchTest {
    private fun msg(id: String, text: String, ts: Long, type: String = "text", expires: Long = 0L, mine: Boolean = false) =
        ChatMessage(id = id, senderId = "a", recipientId = "b", text = text, timestamp = ts, isFromMe = mine, msgType = type, expiresAt = expires)

    @Test
    fun findsAcrossChatsNewestFirst() {
        val chats = mapOf(
            "A" to listOf(msg("1", "Treffen um acht", 5000), msg("2", "nichts", 6000)),
            "B" to listOf(msg("3", "ACHT Uhr passt", 9000))
        )
        val hits = ChatSearch.searchAll(chats, "acht")
        assertEquals(listOf("3", "1"), hits.map { it.messageId })
        assertEquals(listOf("B", "A"), hits.map { it.contactId })
    }

    @Test
    fun shortQueryFindsNothing() {
        val chats = mapOf("A" to listOf(msg("1", "a b c", 5000)))
        assertTrue(ChatSearch.searchAll(chats, "a").isEmpty())
        assertTrue(ChatSearch.searchAll(chats, "  ").isEmpty())
    }

    @Test
    fun ignoresMediaDeletedAndExpired() {
        val now = 100_000L
        val chats = mapOf(
            "A" to listOf(
                msg("1", "/data/media_acht.jpg", 5000, type = "image"),
                msg("2", "acht", 6000, expires = now - 1),
                msg("3", "acht gelöscht", 7000).copy(isDeleted = true),
                msg("4", "acht bleibt", 8000, expires = now + 60_000)
            )
        )
        assertEquals(listOf("4"), ChatSearch.searchAll(chats, "acht", now = now).map { it.messageId })
    }

    @Test
    fun limitsResults() {
        val many = (1..80).map { msg("m$it", "treffer $it", it * 1000L) }
        val hits = ChatSearch.searchAll(mapOf("A" to many), "treffer", limit = 50)
        assertEquals(50, hits.size)
        assertEquals("m80", hits.first().messageId)
    }

    @Test
    fun snippetKeepsMatchAndMarksIt() {
        val (s, r) = ChatSearch.snippet("kurz acht kurz", "acht")!!
        assertEquals("kurz acht kurz", s)
        assertEquals("acht", s.substring(r.first, r.last + 1))
    }

    @Test
    fun snippetShortensLongTextWithEllipsis() {
        val text = "x".repeat(100) + " acht " + "y".repeat(100)
        val (s, r) = ChatSearch.snippet(text, "acht", radius = 10)!!
        assertTrue(s.startsWith("…") && s.endsWith("…"))
        assertEquals("acht", s.substring(r.first, r.last + 1))
        assertTrue(s.length < 40)
    }

    @Test
    fun snippetFlattensNewlines() {
        val (s, r) = ChatSearch.snippet("eins\nacht\nzwei", "acht")!!
        assertEquals("eins acht zwei", s)
        assertEquals("acht", s.substring(r.first, r.last + 1))
    }

    @Test
    fun snippetNullWithoutMatch() {
        assertNull(ChatSearch.snippet("nichts", "acht"))
    }
}
