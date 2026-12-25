package de.devteck.aeroxchat

import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.util.MessageOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageOrderTest {
    private fun peer(id: String, arrived: Long, sentAt: Long) =
        ChatMessage(id = id, senderId = "B", recipientId = "A", text = id, timestamp = arrived, isFromMe = false, sentAt = sentAt)

    private fun mine(id: String, at: Long) = ChatMessage(id = id, senderId = "A", recipientId = "B", text = id, timestamp = at, isFromMe = true)

    /** So zeigt der Chat die Nachrichten an. */
    private fun shown(vararg arriving: ChatMessage): String =
        arriving.fold(emptyList<ChatMessage>()) { list, m -> MessageOrder.insert(list, m) }.sortedBy { it.timestamp }.joinToString("") { it.id }

    @Test
    fun lateArrivalMovesBeforeWhatWasWrittenLater() {
        assertEquals("123", shown(peer("2", 100, 20), peer("3", 101, 30), peer("1", 102, 10)))
        assertEquals("123", shown(peer("3", 100, 30), peer("2", 100, 20), peer("1", 100, 10)))
        assertEquals("1234", shown(peer("1", 100, 10), peer("4", 100, 40), peer("2", 105, 20), peer("3", 109, 30)))
    }

    @Test
    fun everyArrivalOrderGivesTheSameChat() {
        fun permute(l: List<Int>): List<List<Int>> = if (l.isEmpty()) listOf(l) else l.flatMap { x -> permute(l - x).map { listOf(x) + it } }
        for (p in permute(listOf(1, 2, 3, 4, 5))) {
            assertEquals("$p", "12345", shown(*p.mapIndexed { i, n -> peer("$n", 1000L + i * 7, n * 10L) }.toTypedArray()))
        }
    }

    @Test
    fun wrongClockOfThePeerDoesNotMoveAnythingAgainstOwnMessages() {
        assertEquals("am", shown(mine("a", 100), peer("m", 200, 5)))
        assertEquals("ma", shown(peer("m", 100, 9_999_999), mine("a", 200)))
        // Ohne Schreibzeit (ältere Version) bleibt es bei der Ankunft.
        assertEquals("21", shown(peer("2", 100, 0), peer("1", 101, 0)))
    }

    @Test
    fun ownTimeKeepsRisingWhenTheClockIsSetBack() {
        val list = listOf(mine("a", 1_000_000), peer("x", 5, 5), mine("b", 400_000), mine("c", 400_100), mine("d", 2_000_000))
        val at = listOf("a", "b", "c", "d").map { MessageOrder.sentAt(list, it) }
        assertEquals(listOf(1_000_000L, 1_000_001L, 1_000_002L, 2_000_000L), at)
        // Zwei fast gleichzeitige Nachrichten, in vertauschter Reihenfolge gespeichert: Es zählt ihre Zeit.
        assertEquals(100L, MessageOrder.sentAt(listOf(mine("b", 101), mine("a", 100)), "a"))
        assertEquals(0L, MessageOrder.sentAt(list, "fehlt"))
    }
}
