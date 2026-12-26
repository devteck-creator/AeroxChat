package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AesGcmBox
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.util.Delivery
import de.devteck.aeroxchat.util.Inbox
import de.devteck.aeroxchat.util.Received
import de.devteck.aeroxchat.util.Unacked
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.spec.SecretKeySpec

class DeliveryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() = SecureFileStore.useBoxForTesting(AesGcmBox({ SecretKeySpec(ByteArray(32) { 7 }, "AES") }))

    @After
    fun tearDown() = SecureFileStore.useBoxForTesting(null)

    private fun env(id: String, to: String = "AER-B", payload: String = "AX3.x") = EncryptedMessageEnvelope(
        messageId = id, senderId = "AER-A", recipientId = to, encryptedPayloadBase64 = payload, ivBase64 = "", signatureBase64 = ""
    )

    @Test
    fun receiptTextRoundTrip() {
        assertEquals("abc-1", Delivery.parseReceipt(Delivery.receiptText("abc-1")))
        assertNull(Delivery.parseReceipt("Hallo"))
        assertNull(Delivery.parseReceipt(Delivery.receiptText("")))
    }

    @Test
    fun messageStaysUntilConfirmed() {
        val dir = tmp.root
        Unacked.put(dir, env("1"), now = 0L)
        assertTrue(Unacked.due(dir, now = 60_000L).isEmpty())
        val m = Unacked.due(dir, now = 31 * 60_000L).single()
        assertEquals("AX3.x", Unacked.load(dir, m)!!.encryptedPayloadBase64)
        Unacked.reschedule(dir, m, sent = true, now = 31 * 60_000L)
        assertTrue(Unacked.due(dir, now = 60 * 60_000L).isEmpty())
        Unacked.remove(dir, "aer-b", "1")
        assertTrue(Unacked.isEmpty(dir))
    }

    @Test
    fun reconnectBringsResendForward() {
        val dir = tmp.root
        val min = 60_000L
        Unacked.put(dir, env("1"), now = 0L)
        Unacked.put(dir, env("big", payload = "x".repeat(6 * 1024 * 1024)), now = 0L)
        // Kurz nach dem Senden: nicht sofort, aber nach zehn Minuten statt nach dreißig.
        Unacked.expedite(dir, now = 1 * min)
        assertTrue(Unacked.due(dir, now = 9 * min).isEmpty())
        assertEquals(listOf("1"), Unacked.due(dir, now = 10 * min).map { it.messageId })
        // Liegt das Senden länger zurück: sofort.
        Unacked.reschedule(dir, Unacked.due(dir, now = 10 * min).single(), sent = true, now = 10 * min)
        Unacked.expedite(dir, now = 40 * min)
        assertEquals(listOf("1"), Unacked.due(dir, now = 40 * min).map { it.messageId })
    }

    @Test
    fun confirmedDuringResendStaysGone() {
        val dir = tmp.root
        Unacked.put(dir, env("1"), now = 0L)
        val m = Unacked.all(dir).single()
        Unacked.remove(dir, "AER-B", "1")
        Unacked.reschedule(dir, m, sent = true)
        assertTrue(Unacked.isEmpty(dir))
    }

    @Test
    fun givesUpAfterSevenDaysAndDropsPerContact() {
        val dir = tmp.root
        Unacked.put(dir, env("1"), now = 0L)
        assertTrue(Unacked.due(dir, now = Delivery.MAX_AGE_MS + 1).isEmpty())
        assertTrue(Unacked.isEmpty(dir))
        Unacked.put(dir, env("2", to = "AER-B"))
        Unacked.put(dir, env("3", to = "AER-C"))
        Unacked.removeAllFor(dir, "AER-B")
        assertEquals(listOf("3"), Unacked.all(dir).map { it.messageId })
    }

    @Test
    fun receivedMessageIsRememberedAndConfirmedAgainLater() {
        val dir = tmp.root
        assertEquals(Received.State.NEW, Received.check(dir, "AER-A", "1", now = 0L))
        Received.record(dir, "AER-A", "1", now = 0L)
        assertEquals(Received.State.IGNORE, Received.check(dir, "AER-A", "1", now = 5_000L))
        assertEquals(Received.State.ACK_AGAIN, Received.check(dir, "AER-A", "1", now = 3_600_000L))
        assertEquals(Received.State.NEW, Received.check(dir, "AER-C", "1", now = 0L))
    }

    @Test
    fun lockedInboxKeepsOneCopyOfAResentMessage() {
        val dir = tmp.root
        Inbox.put(dir, env("1"), now = 1L)
        Inbox.put(dir, env("1"), now = 2L)
        Inbox.put(dir, env("2").copy(longId = "AER-lang"), now = 3L)
        val seen = mutableListOf<String>()
        Inbox.drain(dir) { seen.add(it.messageId + it.longId); true }
        assertEquals(listOf("1", "2AER-lang"), seen)
    }

    @Test
    fun retryNow_onlyForThatContact() {
        val dir = tmp.root
        Unacked.put(dir, env("1", to = "AER-B"), now = 0L)
        Unacked.put(dir, env("2", to = "AER-C"), now = 0L)
        Unacked.retryNow(dir, "aer-b", now = 1000L)
        assertEquals(listOf("1"), Unacked.due(dir, now = 1000L).map { it.messageId })
    }

    @Test
    fun vaultCoversKeysAndUnackedContent_butNotTheirSchedule() {
        val v = de.devteck.aeroxchat.crypto.Vault
        assertTrue(v.isVaultFile("trivor_ax5_ses_AER-B") && v.isVaultFile("trivor_unacked_ab.msg"))
        assertFalse(v.isVaultFile("trivor_unacked_ab.json") || v.isVaultFile("trivor_outbox.json"))
    }

    @Test
    fun storedMessage_roundTrip_andOldFormatStaysReadable() {
        val dir = tmp.root
        val meta = Unacked.put(dir, env("1", payload = "AX5C.a+/=.b\u002B9").copy(msgType = "receipt", durationMs = 7), now = 0L)
        val back = Unacked.load(dir, meta)!!
        assertEquals("AX5C.a+/=.b+9", back.encryptedPayloadBase64)
        assertEquals(listOf("1", "AER-A", "AER-B", "receipt", 7L), listOf(back.messageId, back.senderId, back.recipientId, back.msgType, back.durationMs))
        // So hat 1.9.0 gespeichert.
        SecureFileStore.writeText(java.io.File(dir, "trivor_unacked_${meta.key}.msg"),
            org.json.JSONObject().put("messageId", "1").put("senderId", "AER-A").put("recipientId", "AER-B").put("payload", "AX4.alt/+").toString())
        assertEquals("AX4.alt/+", Unacked.load(dir, meta)!!.encryptedPayloadBase64)
    }

    @Test
    fun inbox_roundTrip_andOldFormatStaysReadable() {
        val dir = tmp.root
        // So hat 1.9.0 gespeichert.
        SecureFileStore.writeText(java.io.File(dir, "trivor_inbox_000000000000001_000000.json"),
            org.json.JSONObject().put("messageId", "alt").put("senderId", "AER-A").put("recipientId", "AER-B")
                .put("payload", "AX4.alt/+").put("timestamp", 5L).toString())
        de.devteck.aeroxchat.util.Inbox.put(dir, env("neu", payload = "AX5.\u00fc\n\"b+/=").copy(msgType = "receipt", durationMs = 7), now = 2L)
        val got = mutableListOf<EncryptedMessageEnvelope>()
        de.devteck.aeroxchat.util.Inbox.drain(dir) { got.add(it) }
        assertEquals(listOf("alt|AX4.alt/+|text|0", "neu|AX5.\u00fc\n\"b+/=|receipt|7"),
            got.map { "${it.messageId}|${it.encryptedPayloadBase64}|${it.msgType}|${it.durationMs}" })
        assertEquals(true, de.devteck.aeroxchat.util.Inbox.isEmpty(dir))
    }
}
