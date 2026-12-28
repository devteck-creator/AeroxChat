package de.devteck.aeroxchat

import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.ui.chat.ChatDates
import de.devteck.aeroxchat.ui.chat.ChatLayout
import de.devteck.aeroxchat.ui.chat.ChatPreview
import de.devteck.aeroxchat.ui.chat.ChatUiItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class ChatLayoutTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(d: Int, h: Int, m: Int, month: Int = 12, year: Int = 2026) = LocalDateTime.of(year, month, d, h, m).atZone(zone).toInstant().toEpochMilli()
    private val now = at(28, 18, 0)
    private fun msg(id: String, ts: Long, mine: Boolean = false, text: String = "Text $id", type: String = "text") =
        ChatMessage(id = id, senderId = "a", recipientId = "b", text = text, timestamp = ts, isFromMe = mine, msgType = type)

    private fun build(vararg m: ChatMessage, unread: String? = null, n: Int = 0) = ChatLayout.build(m.toList(), unread, n, now, zone)
    private fun List<ChatUiItem>.row(id: String) = first { it.key == id } as ChatUiItem.MessageItem

    @Test
    fun groupsFollowPersonAndTime() {
        val ui = build(msg("1", at(28, 10, 0)), msg("2", at(28, 10, 1)), msg("3", at(28, 10, 2)), msg("4", at(28, 10, 3), mine = true), msg("5", at(28, 10, 20), mine = true))
        assertEquals(listOf("5", "4", "3", "2", "1"), ui.filterIsInstance<ChatUiItem.MessageItem>().map { it.key })
        assertEquals(true to false, ui.row("1").run { first to last })
        assertEquals(false to false, ui.row("2").run { first to last })
        assertEquals(false to true, ui.row("3").run { first to last })
        assertEquals(true to true, ui.row("4").run { first to last })
        assertEquals(true to true, ui.row("5").run { first to last })
    }

    @Test
    fun daysAreSeparatedAndBreakGroups() {
        val ui = build(msg("1", at(27, 23, 59)), msg("2", at(28, 0, 1)))
        assertEquals(listOf("2", "date_2026-12-28", "1", "date_2026-12-27"), ui.map { it.key })
        assertTrue(ui.row("2").first)
        assertEquals("Gestern", ui.row("1").day)
        assertEquals("Heute", ui.row("2").day)
    }

    @Test
    fun noticesNeverJoinAGroup() {
        val ui = build(msg("0", 1L, text = "Chat gestartet"), msg("1", at(28, 10, 0)), msg("n", at(28, 10, 0) + 1, text = "x", type = "notice"), msg("2", at(28, 10, 1)))
        assertTrue(ui.row("1").last)
        assertTrue(ui.row("2").first)
        assertEquals("0", ui.last().key)
    }

    @Test
    fun encryptionNoticeIsAlwaysOnTop() {
        // Auch wenn der Hinweis eine spätere Uhrzeit trägt als die erste Nachricht.
        val ui = build(msg("1", at(27, 10, 0)), msg("0", at(28, 9, 0), text = "Chat gestartet"), msg("2", at(28, 10, 0)))
        assertEquals(listOf("2", "date_2026-12-28", "1", "date_2026-12-27", "0"), ui.map { it.key })
    }

    @Test
    fun shortChatKeepsNoticeAtTheTopAndMessagesAtTheBottom() {
        val sizes = intArrayOf(100, 40, 60)
        val out = IntArray(3)
        ChatLayout.arrange(1000, sizes, startOnTop = true, out)
        assertEquals(listOf(0, 900, 940), out.toList())
        ChatLayout.arrange(1000, sizes, startOnTop = false, out)
        assertEquals(listOf(800, 900, 940), out.toList())
        ChatLayout.arrange(1000, IntArray(0), startOnTop = true, IntArray(0))
    }

    @Test
    fun duplicateIdsGetStableUniqueKeys() {
        val list = arrayOf(msg("1", at(28, 10, 0)), msg("1", at(28, 10, 1)), msg("1", at(28, 10, 2)))
        val keys = build(*list).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(keys, build(*list).map { it.key })
    }

    @Test
    fun unreadDividerSitsAboveTheFirstUnread() {
        val list = listOf(msg("1", at(28, 9, 0)), msg("2", at(28, 9, 1), mine = true), msg("3", at(28, 9, 2)), msg("4", at(28, 9, 3)))
        assertNull(ChatLayout.firstUnread(list, 0))
        assertEquals("3", ChatLayout.firstUnread(list, 2))
        assertEquals("1", ChatLayout.firstUnread(list, 99))
        val ui = build(*list.toTypedArray(), unread = "3", n = 2)
        assertEquals(listOf("4", "3", "unread_divider", "2", "1", "date_2026-12-28"), ui.map { it.key })
        assertTrue(ui.row("3").first)
    }

    @Test
    fun dayNames() {
        val today = LocalDate.of(2027, 1, 1)
        assertEquals("Heute", ChatDates.separator(today, today))
        assertEquals("Gestern", ChatDates.separator(LocalDate.of(2026, 12, 31), today))
        assertEquals("Dienstag", ChatDates.separator(LocalDate.of(2026, 12, 29), today))
        assertEquals("25. Dezember 2026", ChatDates.separator(LocalDate.of(2026, 12, 25), today))
        assertEquals("3. März", ChatDates.separator(LocalDate.of(2026, 3, 3), LocalDate.of(2026, 12, 28)))
        // Uhr des Kontakts geht vor: kein Wochentag für morgen.
        assertEquals("2. Januar", ChatDates.separator(LocalDate.of(2027, 1, 2), today))
    }

    @Test
    fun listShowsTimeOrDay() {
        assertEquals("09:05", ChatDates.inList(at(28, 9, 5), now, zone))
        assertEquals("Gestern", ChatDates.inList(at(27, 9, 5), now, zone))
        assertEquals("Freitag", ChatDates.inList(at(25, 9, 5), now, zone))
        assertEquals("01.12.26", ChatDates.inList(at(1, 9, 5), now, zone))
        assertEquals("", ChatDates.inList(1L, now, zone))
    }

    @Test
    fun quotedMessageIsFoundByIdOrText() {
        val a = msg("a", at(28, 9, 0), text = "Kommst du?")
        val b = msg("b", at(28, 9, 1), text = "Kommst du?")
        val later = msg("c", at(28, 9, 9), text = "Kommst du?")
        val list = listOf(a, b, later)
        val r = msg("r", at(28, 9, 5)).copy(replyToText = "Kommst du?")
        assertEquals("b", ChatLayout.quoted(list, r)?.id)
        assertEquals("a", ChatLayout.quoted(list, r.copy(replyToMessageId = "a"))?.id)
        assertNull(ChatLayout.quoted(list, r.copy(replyToText = "Anderes")))
        assertNull(ChatLayout.quoted(list, r.copy(replyToText = null)))
    }

    @Test
    fun bigEmoji() {
        assertTrue(ChatLayout.isBigEmoji("😀"))
        assertTrue(ChatLayout.isBigEmoji("❤️ 👍🏽"))
        assertTrue(ChatLayout.isBigEmoji("👨‍👩‍👧"))
        assertTrue(ChatLayout.isBigEmoji("🇩🇪"))
        assertFalse(ChatLayout.isBigEmoji("😀😀😀😀"))
        assertFalse(ChatLayout.isBigEmoji("ok 😀"))
        assertFalse(ChatLayout.isBigEmoji("123"))
        assertFalse(ChatLayout.isBigEmoji(" "))
    }

    @Test
    fun previewNamesTheLatestMessage() {
        assertNull(ChatPreview.of(emptyList()))
        val voice = msg("v", at(28, 9, 0), mine = true, text = "AAAAGGZ0eXBtcDQy", type = "audio").copy(durationMs = 7_300, sendStatus = SendStatus.DELIVERED)
        val p = ChatPreview.of(listOf(msg("1", at(28, 8, 0)), voice))!!
        assertEquals(ChatPreview.Kind.AUDIO, p.kind)
        assertEquals(7_300L, p.durationMs)
        assertTrue(p.fromMe)
        assertEquals(SendStatus.DELIVERED, p.sendStatus)
        assertEquals("a b", ChatPreview.of(listOf(msg("1", at(28, 8, 0), text = "a\nb")))!!.text)
        assertEquals("Einmal-Foto", ChatPreview.of(listOf(msg("1", at(28, 8, 0), text = "", type = "image").copy(viewOnce = true)))!!.text)
        assertEquals(ChatPreview.Kind.DELETED, ChatPreview.of(listOf(voice.copy(isDeleted = true)))!!.kind)
        assertEquals(ChatPreview.Kind.NOTICE, ChatPreview.of(listOf(msg("0", 1L, text = "Chat gestartet")))!!.kind)
    }

    @Test
    fun sendMarks() {
        assertEquals(SendStatus.Mark.SENT, SendStatus.mark(SendStatus.SENT))
        assertEquals(SendStatus.Mark.DELIVERED, SendStatus.mark(SendStatus.DELIVERED))
        assertEquals(SendStatus.Mark.CLOCK, SendStatus.mark(SendStatus.PENDING_NO_TOR))
        assertEquals(SendStatus.Mark.FAILED, SendStatus.mark(SendStatus.FAILED_TOO_LARGE))
        assertFalse(SendStatus.needsText(SendStatus.PENDING))
        assertTrue(SendStatus.needsText(SendStatus.PENDING_NO_TOR))
        assertTrue(SendStatus.needsText(SendStatus.FAILED))
    }
}
