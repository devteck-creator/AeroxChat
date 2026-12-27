package de.devteck.aeroxchat

import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.util.Outbox
import de.devteck.aeroxchat.util.OutboxPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxTest {

    @Test
    fun backoffDoublesAndIsCapped() {
        assertEquals(3_000L, OutboxPolicy.backoffMs(1))
        assertEquals(6_000L, OutboxPolicy.backoffMs(2))
        assertEquals(12_000L, OutboxPolicy.backoffMs(3))
        assertEquals(5L * 60 * 1000, OutboxPolicy.backoffMs(50))
        assertEquals(3_000L, OutboxPolicy.backoffMs(0))
    }

    /** Nach langem Flugmodus darf die Nachricht nicht noch Minuten warten. */
    @Test
    fun missingNetworkDoesNotLengthenTheWait() {
        var n = 1
        repeat(50) { n = OutboxPolicy.nextAttempts(n, noWay = true) }
        assertEquals(3_000L, OutboxPolicy.backoffMs(n))
        assertEquals(3_000L, OutboxPolicy.backoffMs(OutboxPolicy.nextAttempts(9, noWay = true)))
        assertEquals(5, OutboxPolicy.nextAttempts(4, noWay = false))
    }

    /** Chat-Nachrichten gleichzeitig, Mitteilungen und große Medien allein an ihrer Stelle. */
    @Test
    fun onlyChatMessagesLeaveTheQueueTogether() {
        fun e(id: String, chat: Boolean = true, size: Int = 10) = Outbox.Entry(
            EncryptedMessageEnvelope(id, "A", "B", "x".repeat(size), "", ""), if (chat) "B" else null, if (chat) id else null, 0L, 1, 0L
        )
        fun shape(vararg l: Outbox.Entry) = Outbox.batches(l.toList(), 4).joinToString("|") { b -> b.joinToString("") { it.envelope.messageId } }
        assertEquals("", shape())
        assertEquals("1234|56", shape(e("1"), e("2"), e("3"), e("4"), e("5"), e("6")))
        assertEquals("12|x|3", shape(e("1"), e("2"), e("x", chat = false), e("3")))
        assertEquals("x|y|1", shape(e("x", chat = false), e("y", chat = false), e("1")))
        assertEquals("1|G|23", shape(e("1"), e("G", size = 300_000), e("2"), e("3")))
    }

    /** Beim Senden gesperrt: Nur der Status fehlt noch, das Video darf nicht ein zweites Mal hinaus. */
    @Test
    fun acceptedMessageWaitsWithoutItsContent() {
        val env = EncryptedMessageEnvelope("m-1", "A", "B", "x".repeat(500), "", "").let { it.copy(unwrapped = it) }
        val back = Outbox.fromJson(Outbox.toJson(listOf(Outbox.Entry(env, "B", "m-1", 1L, 1, 2L).asDone(), Outbox.Entry(env, "B", "m-2", 1L, 1, 2L))))
        assertTrue(back[0].done)
        assertEquals("", back[0].envelope.encryptedPayloadBase64)
        assertNull(back[0].envelope.unwrapped)
        assertEquals("m-1", back[0].messageId)
        assertFalse(back[1].done)
        assertEquals(500, back[1].envelope.encryptedPayloadBase64.length)
    }

    @Test
    fun confirmationCountsOnlyForThisMessageAndContact() {
        val a = Outbox.Arrived(max = 2)
        a.add("AER-B", "m-1")
        assertTrue(a.has("aer-b", "m-1"))
        assertFalse(a.has("AER-B", "m-2"))
        assertFalse(a.has("AER-C", "m-1"))
        assertFalse(a.has(null, "m-1"))
        a.add("AER-B", "m-2"); a.add("AER-B", "m-3")
        assertFalse(a.has("AER-B", "m-1"))
        assertTrue(a.has("AER-B", "m-3"))
    }

    @Test
    fun messagesExpireAfterOneDay() {
        val now = 10L * 24 * 60 * 60 * 1000
        assertFalse(OutboxPolicy.isExpired(now - 60_000L, now))
        assertTrue(OutboxPolicy.isExpired(now - OutboxPolicy.MAX_AGE_MS - 1, now))
    }

    @Test
    fun entriesSurviveJsonRoundTrip() {
        val env = EncryptedMessageEnvelope(
            messageId = "m-1",
            senderId = "AER-1111-2222-3333",
            recipientId = "AER-4444-5555-6666",
            encryptedPayloadBase64 = "SGFsbG8=",
            ivBase64 = "MOCK_IV",
            signatureBase64 = "MOCK_SIGNATURE",
            timestamp = 1234L,
            msgType = "audio",
            durationMs = 4200L
        )
        val tracked = Outbox.Entry(env, "AER-4444-5555-6666", "m-1", 100L, 2, 900L)
        val control = Outbox.Entry(env.copy(messageId = "c-1", longId = "AER-lang"), null, null, 200L, 1, 300L)

        val back = Outbox.fromJson(Outbox.toJson(listOf(tracked, control)))

        assertEquals(2, back.size)
        assertEquals("m-1", back[0].envelope.messageId)
        assertEquals("audio", back[0].envelope.msgType)
        assertEquals(4200L, back[0].envelope.durationMs)
        assertEquals("AER-4444-5555-6666", back[0].contactId)
        assertEquals("m-1", back[0].messageId)
        assertEquals(2, back[0].attempts)
        assertEquals(900L, back[0].nextAttemptAt)
        assertEquals("", back[0].envelope.longId)
        assertEquals("AER-lang", back[1].envelope.longId) // der Kontakt kann inzwischen gelöscht sein
        assertNull(back[1].contactId)
        assertNull(back[1].messageId)
    }
}
