package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.ContactNote.Note
import de.devteck.aeroxchat.crypto.ContactNote.Type
import de.devteck.aeroxchat.crypto.Invites
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.model.Intro
import de.devteck.aeroxchat.util.Handshake
import de.devteck.aeroxchat.util.Intros
import de.devteck.aeroxchat.util.Intros.Action
import de.devteck.aeroxchat.util.Intros.OpenRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64

class IntrosTest {
    private val id = "AER-AAAA-BBBB-CCCC"
    private fun bundle(at: Long) = Base64.getEncoder().encodeToString(ByteBuffer.allocate(20).put(1).putLong(at).array())
    private fun note(type: Type, ref: Long = 7L, key: String = "K", at: Long = 100L) = Note(type, id, key, ref, bundle = bundle(at))
    private fun contact(pending: Boolean = false, intro: Intro? = null, key: String = "K", removed: Boolean = false, last: String = "x") =
        Contact("1", "Anna", id, key, isPending = pending, intro = intro, removedByPeer = removed, lastMessage = last)
    private fun decide(n: Note, c: Contact?, answer: String? = null, waiting: Int = 0) = Intros.decide(n, c, answer, waiting)

    // ---- Anfragen

    @Test
    fun strangerIsAskedOnce() {
        val r = note(Type.REQUEST)
        assertEquals(Action.ASK, decide(r, null))
        val shown = contact(pending = true, intro = Intro(peerRef = 7L, bundle = bundle(100L)))
        assertEquals(Action.IGNORE, decide(r, shown)) // dasselbe Exemplar noch einmal
        assertEquals(Action.REFRESH, decide(note(Type.REQUEST, at = 101L), shown))
        assertEquals(Action.IGNORE, decide(note(Type.REQUEST, at = 99L), shown)) // altes eingespielt
    }

    @Test
    fun requestNeverTouchesAnExistingChat() {
        assertEquals(Action.ASK_RESTART, decide(note(Type.REQUEST), contact()))
        assertEquals(OpenRequest.ASK_RESTART, Intros.decideOpenRequest(contact(), 0))
        // Nur einmal melden.
        assertEquals(OpenRequest.IGNORE, Intros.decideOpenRequest(contact().copy(restartAsked = true), 0))
    }

    @Test
    fun changedKeyIsNeverAccepted() {
        Type.values().forEach { t ->
            assertEquals(Action.IGNORE, decide(note(t, key = "FREMD"), contact()))
            assertEquals(Action.IGNORE, decide(note(t, key = "FREMD"), contact(pending = true, intro = Intro(myRef = 7L, peerRef = 7L))))
        }
    }

    @Test
    fun answeredRequestsStayAnswered() {
        val r = note(Type.REQUEST)
        assertEquals(Action.REJECT_AGAIN, decide(r, null, Invites.REJECTED))
        assertEquals(Action.IGNORE, decide(r, null, Invites.DONE)) // zurückgezogen, oder Kontakt inzwischen gelöscht
        assertEquals(Action.IGNORE, decide(r, contact(), Invites.DONE))
        assertEquals(Action.ACCEPT_AGAIN, decide(r, contact(intro = Intro(peerRef = 7L, accepted = true)), Invites.DONE))
    }

    @Test
    fun floodIsLimitedButKnownContactsGetThrough() {
        assertEquals(Action.IGNORE, decide(note(Type.REQUEST), null, waiting = Intros.MAX_WAITING))
        assertEquals(OpenRequest.IGNORE, Intros.decideOpenRequest(null, Intros.MAX_WAITING))
        assertEquals(Action.ASK, decide(note(Type.REQUEST), contact(removed = true), waiting = Intros.MAX_WAITING))
        val mine = contact(pending = true, last = Handshake.WAITING); val theirs = contact(pending = true, last = "möchte")
        assertEquals(1, Intros.waiting(listOf(mine, theirs, contact())))
    }

    @Test
    fun bothAskingEachOtherWorks() {
        val mine = contact(pending = true, intro = Intro(myRef = 5L), last = Handshake.WAITING)
        assertEquals(Action.ASK, decide(note(Type.REQUEST), mine))
        val merged = mine.copy(intro = Intro(myRef = 5L, peerRef = 7L))
        assertEquals(Action.ACTIVATE, decide(note(Type.ACCEPT, ref = 5L), merged))
    }

    // ---- Antworten

    @Test
    fun onlyMyOwnRequestCanBeAccepted() {
        val waiting = contact(pending = true, intro = Intro(myRef = 7L))
        assertEquals(Action.ACTIVATE, decide(note(Type.ACCEPT), waiting))
        assertEquals(Action.IGNORE, decide(note(Type.ACCEPT, ref = 8L), waiting))
        assertEquals(Action.IGNORE, decide(note(Type.ACCEPT), null))
        assertEquals(Action.IGNORE, decide(note(Type.ACCEPT), contact(pending = true, intro = Intro(peerRef = 7L)))) // sich selbst annehmen
        assertEquals(Action.IGNORE, decide(note(Type.ACCEPT), contact(removed = true)))
        assertEquals(Action.PASS_AGAIN, decide(note(Type.ACCEPT), contact()))
    }

    @Test
    fun rejectAndCancelOnlyEndTheMatchingRequest() {
        assertEquals(Action.END, decide(note(Type.REJECT), contact(pending = true, intro = Intro(myRef = 7L))))
        assertEquals(Action.IGNORE, decide(note(Type.REJECT, ref = 8L), contact(pending = true, intro = Intro(myRef = 7L))))
        assertEquals(Action.END, decide(note(Type.CANCEL), contact(pending = true, intro = Intro(peerRef = 7L))))
        // Ein bestehender Chat lässt sich so nicht löschen.
        assertEquals(Action.IGNORE, decide(note(Type.REJECT), contact()))
        assertEquals(Action.IGNORE, decide(note(Type.CANCEL), contact()))
    }

    /** Der Ausweis aus der Anfrage ist schon da, aber erst nach unserer Annahme nimmt der Kontakt etwas an. */
    @Test
    fun nothingLeavesBeforeTheAcceptance() {
        val now = 1_800_000_000_000L
        fun route(i: Intro?, pass: Long = now) = de.devteck.aeroxchat.crypto.Passes.route(contact(intro = i).copy(sealedSender = true, passId = pass), now)
        assertEquals(de.devteck.aeroxchat.crypto.Passes.Route.WAIT, route(Intro(peerRef = 7L, accepted = true)))
        assertEquals(de.devteck.aeroxchat.crypto.Passes.Route.SEALED, route(Intro(peerRef = 7L, accepted = true, sentAt = 5L)))
        assertEquals(de.devteck.aeroxchat.crypto.Passes.Route.WAIT, route(Intro(peerRef = 7L, accepted = true, sentAt = 5L), pass = 0L)) // ältere Version
        assertEquals(de.devteck.aeroxchat.crypto.Passes.Route.SEALED, route(null))
    }

    @Test
    fun introSurvivesSaving() {
        val i = Intro(myRef = 1L, peerRef = 2L, accepted = true, invite = "i", bundle = "b", keys = "k", pass = "p", sentAt = 3L, tries = 4, replyId = 5L, dead = true)
        assertEquals(i, Intro.fromJson(i.toJson()))
        // Vor 2.5.0 gespeichert: ohne Ausweis.
        assertEquals(i.copy(pass = ""), Intro.fromJson(org.json.JSONObject(i.toJson()).apply { remove("pass") }.toString()))
    }

    // ---- Offener Weg

    @Test
    fun serverCannotPushAHiddenRequestIntoTheOpen() {
        assertEquals(OpenRequest.IGNORE, Intros.decideOpenRequest(contact(pending = true, intro = Intro(myRef = 7L)), 0))
        assertEquals(OpenRequest.IGNORE, Intros.decideOpenRequest(contact(intro = Intro(peerRef = 7L, accepted = true)), 0))
        assertEquals(OpenRequest.ASK, Intros.decideOpenRequest(contact(pending = true), 0))
        assertEquals(OpenRequest.ASK, Intros.decideOpenRequest(contact(removed = true), 0))
        assertEquals(OpenRequest.ASK, Intros.decideOpenRequest(null, 0))
    }

    // ---- Wiederholen

    @Test
    fun repeatsUntilAnswered() {
        val now = 1_800_000_000_000L; val min = 60_000L
        fun c(i: Intro) = contact(pending = !i.accepted, intro = i)
        assertTrue(Intros.isDue(c(Intro(myRef = 1L)), 0L, now)) // noch nie hinaus
        assertFalse(Intros.isDue(c(Intro(myRef = 1L, sentAt = now - 9 * min, tries = 1)), 0L, now))
        assertTrue(Intros.isDue(c(Intro(myRef = 1L, sentAt = now - 10 * min, tries = 1)), 0L, now))
        assertFalse(Intros.isDue(c(Intro(peerRef = 1L, accepted = true, sentAt = now - 23 * 60 * min, tries = 9)), 0L, now))
        assertTrue(Intros.isDue(c(Intro(peerRef = 1L, accepted = true, sentAt = now - 24 * 60 * min, tries = 9)), 0L, now))
        assertFalse(Intros.isDue(c(Intro(myRef = 1L, dead = true)), 0L, now))
        assertFalse(Intros.isDue(c(Intro(peerRef = 1L)), 0L, now)) // wartet auf den Nutzer
        assertFalse(Intros.isDue(contact(), 0L, now))
        // Eigener Code erneuert: sofort noch einmal mit der neuen Einladung.
        assertTrue(Intros.isDue(c(Intro(myRef = 1L, sentAt = now, tries = 1, replyId = 5L)), 6L, now))
    }

    @Test
    fun usabilityOfAScannedInvitation() {
        val now = 1_800_000_000_000L; val day = 86_400_000L
        assertTrue(Intros.canUse((now - 29 * day).toString(36) + ".x", now))
        assertFalse(Intros.canUse((now - 31 * day).toString(36) + ".x", now))
        assertFalse(Intros.canUse("", now)); assertFalse(Intros.canUse("!", now))
        repeat(100) { assertTrue(Intros.newRef() > 0L) }
    }

    @Test
    fun introSurvivesStorage() {
        val i = Intro(1L, 2L, true, "a.b+/", "QUI=", "[K]", "[P]", 3L, 4, 5L, true)
        assertEquals(i, Intro.fromJson(i.toJson()))
        assertNull(Intro.fromJson("")); assertNull(Intro.fromJson("{kaputt"))
    }
}
