package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.ContactQr
import de.devteck.aeroxchat.crypto.InviteText
import de.devteck.aeroxchat.crypto.InviteText.Result
import de.devteck.aeroxchat.crypto.Invitation
import de.devteck.aeroxchat.crypto.MessageCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class InviteTextTest {
    private val now = 1_800_000_000_000L
    private val pair = MessageCrypto.generateEncryptionKeyPair()
    private val key = Base64.getEncoder().encodeToString(pair.public.encoded)
    private val id = AeroxId.fromPublicKeyBytes(pair.public.encoded)
    private val invite = Invitation.encode(Invitation.create(id, now, pair.private))
    private val code = InviteText.encode(key, invite)
    private val expected = Result.Found(ContactQr.Result.Full(id, "", key, invite))

    @Test
    fun sameContentAsTheQrCode() {
        assertEquals(expected, InviteText.read(code))
        assertEquals(expected, InviteText.read(InviteText.message(code)))
        assertEquals(expected, InviteText.read(ContactQr.encode(id, key, invite)))
        assertTrue(code, Regex("AEROX1[A-Z2-7]{250}").matches(code))
        // Beide Vorzeichen des gepackten Schlüssels und viele Zufallswerte.
        repeat(40) {
            val p = MessageCrypto.generateEncryptionKeyPair()
            val k = Base64.getEncoder().encodeToString(p.public.encoded)
            val i = AeroxId.fromPublicKeyBytes(p.public.encoded)
            val inv = Invitation.encode(Invitation.create(i, now + it, p.private))
            assertEquals(Result.Found(ContactQr.Result.Full(i, "", k, inv)), InviteText.read(InviteText.encode(k, inv)))
        }
    }

    @Test
    fun survivesOtherMessengers() {
        assertEquals(expected, InviteText.read(code.lowercase()))
        assertEquals(expected, InviteText.read("[24.12., 10:15] Anna: " + InviteText.message(code) + "\n\nBis morgen! Deine Anna"))
        assertEquals(expected, InviteText.read(code.chunked(76).joinToString("\r\n> ", "> ")))
        assertEquals(expected, InviteText.read(code.chunked(50).joinToString("\u200B")))
        assertEquals(expected, InviteText.read("  $code Gruß"))
        // Erst eine beschädigte, dann eine ganze Einladung.
        assertEquals(expected, InviteText.read(code.take(100) + "\n" + code))
    }

    @Test
    fun damagedNeverFallsBackToAnOpenRequest() {
        assertEquals(Result.Damaged, InviteText.read(code.dropLast(1)))
        assertEquals(Result.Damaged, InviteText.read(code.take(60) + "… $id"))
        assertEquals(Result.Damaged, InviteText.read("$id AEROX1"))
        for (at in 6 until code.length step 7) {
            val other = if (code[at] == 'A') 'B' else 'A'
            assertEquals("Stelle $at", Result.Damaged, InviteText.read(code.replaceRange(at, at + 1, other.toString())))
            assertEquals("Stelle $at", Result.Damaged, InviteText.read(code.removeRange(at, at + 1)))
        }
        assertEquals(Result.Damaged, InviteText.read("{\"id\":\"kaputt"))
    }

    @Test
    fun inviteOfSomeoneElseIsRejected() {
        val eve = MessageCrypto.generateEncryptionKeyPair()
        val forged = InviteText.encode(Base64.getEncoder().encodeToString(eve.public.encoded), invite)
        assertEquals(Result.Damaged, InviteText.read(forged))
    }

    @Test
    fun plainIds() {
        val found = Result.Found(ContactQr.Result.IdOnly("AER-8A2F-9C31-4B70", ""))
        listOf("AER-8A2F-9C31-4B70", " aer-8a2f-9c31-4b70 ", "Meine ID: AER-8A2F-9C31-4B70.", "AER8A2F9C314B70", "AER–8A2F–9C31–4B70").forEach {
            assertEquals(it, found, InviteText.read(it))
        }
        listOf("", "   ", "Hallo", "AER-8A2F-9C31", "AER-8A2F-9C31-4B7G", "AER-8A2F-9C31-4B701", "XAER-8A2F-9C31-4B70", "https://devteck.de/aeroxchat").forEach {
            assertEquals(it, Result.None, InviteText.read(it))
        }
    }

    @Test
    fun hugeInputIsCutOff() {
        assertEquals(Result.None, InviteText.read("x".repeat(InviteText.MAX_INPUT) + code))
        val start = System.nanoTime()
        InviteText.read("AEROX1".repeat(100_000))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
        assertFalse(InviteText.message(code).contains("http"))
    }
}
