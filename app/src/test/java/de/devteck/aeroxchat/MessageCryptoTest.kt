package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.MessageCrypto
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MessageCryptoTest {
    private fun idKey() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val aad = MessageCrypto.aad("AER-1", "AER-2", "m1", "text")

    @Test
    fun roundTrip() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        val plain = "Hallo Welt".toByteArray()
        val blob = MessageCrypto.seal(plain, aad, recipient.public, sender.private)
        assertTrue(blob.startsWith("AX2."))
        assertArrayEquals(plain, MessageCrypto.open(blob, aad, recipient.private, sender.public))
    }

    @Test
    fun largePayload() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        val plain = ByteArray(2_000_000) { (it % 251).toByte() }
        val blob = MessageCrypto.seal(plain, aad, recipient.public, sender.private)
        assertArrayEquals(plain, MessageCrypto.open(blob, aad, recipient.private, sender.public))
    }

    @Test
    fun ciphertextDoesNotContainPlaintextAndDiffersEachTime() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        val a = MessageCrypto.seal("GEHEIM-GEHEIM".toByteArray(), aad, recipient.public, sender.private)
        val b = MessageCrypto.seal("GEHEIM-GEHEIM".toByteArray(), aad, recipient.public, sender.private)
        assertFalse(a == b)
        assertFalse(String(java.util.Base64.getDecoder().decode(a.removePrefix("AX2."))).contains("GEHEIM"))
    }

    private fun expectFail(block: () -> Unit) {
        try { block(); fail("sollte fehlschlagen") } catch (_: MessageCrypto.DecryptException) {}
    }

    @Test
    fun wrongRecipientCannotDecrypt() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair(); val other = MessageCrypto.generateEncryptionKeyPair()
        val blob = MessageCrypto.seal("x".toByteArray(), aad, recipient.public, sender.private)
        expectFail { MessageCrypto.open(blob, aad, other.private, sender.public) }
    }

    @Test
    fun forgedSenderIsRejected() {
        val sender = idKey(); val attacker = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        val blob = MessageCrypto.seal("x".toByteArray(), aad, recipient.public, attacker.private)
        expectFail { MessageCrypto.open(blob, aad, recipient.private, sender.public) }
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        val blob = MessageCrypto.seal("hallo".toByteArray(), aad, recipient.public, sender.private)
        val raw = java.util.Base64.getDecoder().decode(blob.removePrefix("AX2."))
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 1).toByte()
        expectFail { MessageCrypto.open("AX2." + java.util.Base64.getEncoder().encodeToString(raw), aad, recipient.private, sender.public) }
    }

    @Test
    fun changedMetadataIsRejected() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        val blob = MessageCrypto.seal("hallo".toByteArray(), aad, recipient.public, sender.private)
        expectFail { MessageCrypto.open(blob, MessageCrypto.aad("AER-1", "AER-2", "m2", "text"), recipient.private, sender.public) }
        expectFail { MessageCrypto.open(blob, MessageCrypto.aad("AER-1", "AER-2", "m1", "image"), recipient.private, sender.public) }
    }

    @Test
    fun garbageIsRejected() {
        val sender = idKey(); val recipient = MessageCrypto.generateEncryptionKeyPair()
        expectFail { MessageCrypto.open("AX2.AAAA", aad, recipient.private, sender.public) }
        expectFail { MessageCrypto.open("Hallo", aad, recipient.private, sender.public) }
    }

    @Test
    fun keyBindingVerifiesOnlyWithRightIdentity() {
        val id = idKey(); val other = idKey(); val enc = MessageCrypto.generateEncryptionKeyPair()
        val b64 = java.util.Base64.getEncoder().encodeToString(enc.public.encoded)
        val sig = MessageCrypto.signKeyBinding("AER-1", b64, id.private)
        assertTrue(MessageCrypto.verifyKeyBinding("AER-1", b64, sig, id.public))
        assertFalse(MessageCrypto.verifyKeyBinding("AER-9", b64, sig, id.public))
        assertFalse(MessageCrypto.verifyKeyBinding("AER-1", b64, sig, other.public))
    }
}
