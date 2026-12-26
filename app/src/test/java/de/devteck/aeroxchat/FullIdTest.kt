package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.ContactNote
import de.devteck.aeroxchat.crypto.ContactQr
import de.devteck.aeroxchat.crypto.InviteText
import de.devteck.aeroxchat.crypto.InviteText.Result
import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.util.AddContact
import de.devteck.aeroxchat.util.Intros
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

/** Lange Aerox-ID, siehe docs/long-id.md. */
class FullIdTest {
    private fun newKey() = MessageCrypto.generateEncryptionKeyPair().public.encoded
    private val der = newKey()
    private val key = Base64.getEncoder().encodeToString(der)
    private val otherKey = Base64.getEncoder().encodeToString(newKey())
    private val full = AeroxId.fullFromPublicKeyBytes(der)
    private val short = AeroxId.fromPublicKeyBytes(der)

    /** Gültige lange ID mit derselben kurzen ID, aber zu einem anderen Schlüssel: der Fall, vor dem sie schützt. */
    private val twin = run {
        val b = MessageDigest.getInstance("SHA-256").digest(der).copyOf(14).also { it[13] = (it[13] + 1).toByte() }
        val sum = MessageDigest.getInstance("SHA-256").digest("AEROX-ID-v2\n".toByteArray() + b).copyOf(2)
        "AER-" + (b + sum).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
    }

    private fun contact(keyB64: String = "", fullId: String = "") =
        Contact(id = "7", name = "Anna", trivorId = short, publicKeyBase64 = keyB64, fullId = fullId, isPending = true)

    private fun found(id: String) = Result.Found(ContactQr.Result.IdOnly(AeroxId.short(id), "", id))

    @Test
    fun fixedVectorForAppAndServer() {
        // Mit Python (hashlib) berechnet, der Server muss in Stufe 2 dasselbe liefern.
        val id = AeroxId.fullFromPublicKeyBytes("AeroxChat".toByteArray())
        assertEquals(VECTOR, id)
        assertEquals(AeroxId.fromPublicKeyBytes("AeroxChat".toByteArray()), AeroxId.short(id))
    }

    @Test
    fun shortIdIsTheBeginning() {
        repeat(50) {
            val k = newKey()
            val f = AeroxId.fullFromPublicKeyBytes(k)
            assertTrue(f, Regex("AER(-[0-9A-F]{4}){8}").matches(f))
            assertTrue(AeroxId.isFull(f))
            assertEquals(AeroxId.fromPublicKeyBytes(k), AeroxId.short(f))
            assertEquals(f, AeroxId.full(Base64.getEncoder().encodeToString(k)))
        }
        assertEquals("", AeroxId.full(""))
        assertEquals("", AeroxId.full("kein Schlüssel!"))
        assertEquals(full, AeroxId.twoLines(full).replace("\n", "-"))
        assertEquals(short, AeroxId.twoLines(short))
    }

    @Test
    fun everyTypoIsNoticedAndNeverBecomesAShortId() {
        for (at in full.indices) {
            for (c in listOf('0', 'A', 'G', 'O')) {
                val wrong = full.replaceRange(at, at + 1, c.toString())
                if (wrong == full) continue
                val r = InviteText.read(wrong)
                assertTrue("$wrong -> $r", r == Result.BadId || r == Result.None)
                if (at > 18) assertEquals(wrong, Result.BadId, r)
            }
            if (full[at] == '-') continue
            assertTrue(full.removeRange(at, at + 1), InviteText.read(full.removeRange(at, at + 1)).let { it == Result.BadId || it == Result.None })
        }
        // Abgeschnitten: erst ab genau drei Gruppen ist es eine kurze ID.
        for (n in 20 until full.length) assertEquals(full.take(n), Result.BadId, InviteText.read(full.take(n)))
        val spaced = full.replace('-', ' ')
        assertEquals(Result.BadId, InviteText.read(spaced.replaceRange(19, 23, "1O2G")))
        assertEquals(Result.BadId, InviteText.read(full.take(23)))
    }

    @Test
    fun readsWhatPeopleType() {
        listOf(
            full, full.lowercase(), " $full\n", full.replace("-", ""), full.replace('-', ' '), full.replace('-', '–'), full.replace("-", " - "),
            AeroxId.twoLines(full), "Meine ID: $full.", "$full Cafe", "($full)"
        ).forEach { assertEquals(it, found(full), InviteText.read(it)) }
        assertEquals(Result.Found(ContactQr.Result.IdOnly(short, "")), InviteText.read("Meine ID: $short bis morgen"))
        assertEquals(ContactQr.Result.IdOnly(short, "", full), ContactQr.parse(full))
        assertEquals(ContactQr.Result.Invalid, ContactQr.parse(full.dropLast(1) + "G"))
        val start = System.nanoTime()
        InviteText.read("AER" + " ".repeat(200_000)); InviteText.read("AER-8A2F ".repeat(20_000)); InviteText.read("AER" + "8A2F ".repeat(40_000))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
    }

    @Test
    fun firstKeyMustFit() {
        assertEquals(short, AeroxId.short(twin))
        assertTrue(AeroxId.isFull(twin))
        assertNotEquals(full, twin)
        assertTrue(AeroxId.accepts(contact(fullId = full), key))
        assertFalse(AeroxId.accepts(contact(fullId = twin), key))
        assertFalse(AeroxId.accepts(contact(fullId = full), "kaputt"))
        assertTrue(AeroxId.accepts(contact(), key))
        assertTrue(AeroxId.accepts(contact(key), key))
        assertFalse(AeroxId.accepts(contact(key), otherKey))
    }

    @Test
    fun sealedRequestWithTheWrongKeyIsIgnored() {
        val note = ContactNote.Note(ContactNote.Type.REQUEST, short, key, 5L)
        assertEquals(Intros.Action.ASK, Intros.decide(note, contact(fullId = full), null, 0))
        assertEquals(Intros.Action.IGNORE, Intros.decide(note, contact(fullId = twin), null, 0))
    }

    @Test
    fun addingRemembersAndChecksTheLongId() {
        fun plan(existing: Contact?, keyB64: String = "", fullId: String = "") = AddContact.plan(existing, "AER-0000-0000-0000", short, "", keyB64, "", 1L, fullId)
        assertEquals(full, (plan(null, fullId = full) as AddContact.Plan.Request).contact.fullId)
        // Erst kurz, dann lang eingetippt: ab jetzt wird geprüft. Umgekehrt geht der Schutz nicht verloren.
        val waiting = contact().copy(lastMessage = "Warte auf Bestätigung")
        assertEquals(full, (plan(waiting, fullId = full) as AddContact.Plan.Request).contact.fullId)
        assertEquals(full, (plan(waiting.copy(fullId = full)) as AddContact.Plan.Request).contact.fullId)
        // Widersprüche in jeder Reihenfolge.
        assertEquals(AddContact.Plan.KeyConflict, plan(contact(key), fullId = twin))
        assertEquals(AddContact.Plan.KeyConflict, plan(contact(fullId = twin), keyB64 = key))
        assertEquals(AddContact.Plan.KeyConflict, plan(contact(fullId = twin), fullId = full))
        assertTrue(plan(contact(key), fullId = full) is AddContact.Plan.Known)
        assertTrue(plan(contact(fullId = full), keyB64 = key) is AddContact.Plan.Known)
    }

    @Test
    fun shortIdAloneIsNoLongerEnough() {
        fun plan(existing: Contact?, keyB64: String = "") = AddContact.plan(existing, "AER-0000-0000-0000", short, "", keyB64, "", 1L)
        assertEquals(AddContact.Plan.ShortId, plan(null))
        val waiting = contact().copy(lastMessage = "Warte auf Bestätigung")
        assertEquals(AddContact.Plan.ShortId, plan(waiting))
        assertEquals(AddContact.Plan.ShortId, plan(contact().copy(removedByPeer = true)))
        // Mit Schlüssel oder lange bekannter ID geht es weiter, und eine wartende Anfrage lässt sich annehmen.
        assertTrue(plan(null, keyB64 = key) is AddContact.Plan.Request)
        assertTrue(plan(waiting.copy(publicKeyBase64 = key)) is AddContact.Plan.Request)
        assertTrue(plan(waiting.copy(fullId = full)) is AddContact.Plan.Request)
        assertTrue(plan(contact()) is AddContact.Plan.Known)
    }

    @Test
    fun showsTheLongIdAsSoonAsItIsKnown() {
        assertEquals(short, AeroxId.shown(contact()))
        assertEquals(full, AeroxId.shown(contact(fullId = full)))
        assertEquals(full, AeroxId.shown(contact(key)))
    }

    private companion object {
        const val VECTOR = "AER-54CE-19A6-1D58-334C-40E4-DBCE-9759-2A34"
    }
}
