package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.PreKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPair
import java.security.PrivateKey
import java.util.Base64

/** Rotierende Empfangsschlüssel: Wechsel, Ablauf, Löschen und das Nachrichtenformat AX3. */
class ForwardSecrecyTest {

    private val day = 24L * 60 * 60 * 1000
    private val t0 = 1_800_000_000_000L
    private val aad = MessageCrypto.aad("AER-1", "AER-2", "m1", "text")

    private fun fake(id: Long) = PreKeys.PreKey(id, "pub$id", "priv$id")
    private fun maintain(r: PreKeys.Ring, now: Long) = PreKeys.maintain(r, now, ::fake)

    @Test
    fun firstCall_createsKey_andRemembersStart() {
        val r = maintain(PreKeys.Ring(), t0)
        assertEquals(t0, r.current!!.id)
        assertEquals(t0, r.since)
    }

    @Test
    fun rotates_afterSevenDays_notBefore() {
        var r = maintain(PreKeys.Ring(), t0)
        r = maintain(r, t0 + 6 * day)
        assertEquals(1, r.keys.size)
        r = maintain(r, t0 + 7 * day)
        assertEquals(2, r.keys.size)
        assertEquals(t0 + 7 * day, r.current!!.id)
    }

    @Test
    fun oldPrivateKey_isDeleted_after23Days() {
        var r = maintain(PreKeys.Ring(), t0)
        r = maintain(r, t0 + 22 * day)
        assertNotNull(r.find(t0))
        r = maintain(r, t0 + 23 * day)
        assertNull(r.find(t0))
        assertEquals(t0, r.since)
    }

    @Test
    fun clockSetBack_doesNotCreateKeysEveryTime() {
        val r = maintain(PreKeys.Ring(), t0)
        assertEquals(1, maintain(r, t0 - 3 * day).keys.size)
    }

    @Test
    fun senderStopsUsingKey_after14Days_whileOwnerStillHasIt() {
        assertTrue(PreKeys.isUsable(t0, t0 + 14 * day - 1))
        assertFalse(PreKeys.isUsable(t0, t0 + 14 * day))
        assertFalse(PreKeys.isUsable(0L, t0))
        // Reserve für Server-Warteschlange (7 Tage) und Outbox (1 Tag)
        assertTrue(PreKeys.RETAIN_MS >= PreKeys.VALID_MS + 8 * day)
    }

    @Test
    fun legacyKey_expires_after30Days() {
        val r = maintain(PreKeys.Ring(), t0)
        assertFalse(PreKeys.legacyExpired(r, t0 + 29 * day))
        assertTrue(PreKeys.legacyExpired(r, t0 + 30 * day))
        assertFalse(PreKeys.legacyExpired(PreKeys.Ring(), t0))
    }

    @Test
    fun ring_survivesSaving() {
        val r = maintain(maintain(PreKeys.Ring(), t0), t0 + 8 * day).copy(announcedId = t0)
        assertEquals(r, PreKeys.fromJson(PreKeys.toJson(r)))
    }

    // ---- AX3 ----

    private class Party {
        val identity: KeyPair = MessageCrypto.generateEncryptionKeyPair()
        val preKey: KeyPair = MessageCrypto.generateEncryptionKeyPair()
    }

    private val alice = Party()
    private val bob = Party()

    private fun seal(text: String = "hallo") = MessageCrypto.sealV3(
        text.toByteArray(), aad, 222L, bob.preKey.public, 111L, alice.preKey.public, alice.identity.private
    )

    private fun open(blob: String, key: (Long) -> PrivateKey? = { if (it == 222L) bob.preKey.private else null }) =
        MessageCrypto.openV3(blob, aad, key, alice.identity.public)

    private fun expectFail(block: () -> Unit) {
        try { block(); fail("sollte fehlschlagen") } catch (_: MessageCrypto.DecryptException) {}
    }

    @Test
    fun ax3_roundTrip_deliversSendersCurrentKey() {
        val blob = seal()
        assertTrue(blob.startsWith(MessageCrypto.PREFIX_V3))
        assertTrue(MessageCrypto.isSealed(blob))
        val opened = open(blob)
        assertArrayEquals("hallo".toByteArray(), opened.plain)
        assertEquals(111L, opened.senderKeyId)
        assertEquals(Base64.getEncoder().encodeToString(alice.preKey.public.encoded), opened.senderKeyB64)
    }

    @Test
    fun ax3_afterKeyIsDeleted_cannotBeRead() {
        val blob = seal()
        expectFail { open(blob) { null } }
    }

    @Test
    fun ax3_anyChangedByte_isRejected() {
        val raw = Base64.getDecoder().decode(seal().removePrefix(MessageCrypto.PREFIX_V3))
        // Version, Schlüsselnummer, Einmalschlüssel, IV, Absendernummer, Absenderschlüssel, Ende des Chiffretexts
        listOf(0, 5, 20, 80, 90, 120, raw.size - 1).forEach { i ->
            val changed = raw.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            expectFail { open(MessageCrypto.PREFIX_V3 + Base64.getEncoder().encodeToString(changed)) { bob.preKey.private } }
        }
    }

    @Test
    fun ax3_forgedSender_isRejected() {
        val mallory = Party()
        val blob = MessageCrypto.sealV3("x".toByteArray(), aad, 222L, bob.preKey.public, 111L, mallory.preKey.public, mallory.identity.private)
        expectFail { open(blob) }
    }

    @Test
    fun preKeyAnnouncement_isBoundToSenderNumberAndKey() {
        val key = Base64.getEncoder().encodeToString(alice.preKey.public.encoded)
        val sig = MessageCrypto.signPreKey("AER-1", 111L, key, alice.identity.private)
        assertTrue(MessageCrypto.verifyPreKey("AER-1", 111L, key, sig, alice.identity.public))
        assertFalse(MessageCrypto.verifyPreKey("AER-9", 111L, key, sig, alice.identity.public))
        assertFalse(MessageCrypto.verifyPreKey("AER-1", 999L, key, sig, alice.identity.public))
        assertFalse(MessageCrypto.verifyPreKey("AER-1", 111L, key, sig, bob.identity.public))
    }
}
