package de.devteck.aeroxchat.call

import android.content.Context
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.util.LocalStorageManager
import java.security.SecureRandom

/** Tauscht die Anruf-Schlüssel mit den Kontakten aus und speichert sie. */
object CallKeys {
    @Volatile
    private var nextTry = 0L

    private fun fresh() = CallKey.create(ByteArray(32).also { SecureRandom().nextBytes(it) })

    /** Kann mit diesem Kontakt überhaupt ein Schlüssel entstehen? */
    private fun possible(c: Contact) = !c.isPending && !c.removedByPeer && c.isVerified && c.ratchet && c.sealedSender && c.publicKeyBase64.isNotBlank()

    /** Beide haben den Schlüssel, und Mitteilungen gehen ohne lesbare Absenderangabe hinaus. */
    fun canCall(c: Contact?): Boolean = c != null && possible(c) && c.call?.ready == true

    /** Warum noch kein Anruf geht, in Worten für den Nutzer. */
    fun problem(c: Contact?): String = when {
        c == null || !possible(c) ->
            "Anrufe gehen mit diesem Kontakt noch nicht. Schreibt euch je eine Nachricht und versuche es dann noch einmal. Ihr braucht beide mindestens Version 2.11.1."
        c.call?.peer.isNullOrEmpty() ->
            "Anrufe sind mit diesem Kontakt noch nicht eingerichtet. Er braucht mindestens Version 2.11.1 und muss AeroxChat einmal öffnen."
        else -> "Anrufe werden gerade eingerichtet. Versuche es in einer Minute noch einmal."
    }

    /** Schickt jedem Kontakt einmal die eigene Hälfte. Mit Pausen, sonst wären die Kontakte am Zeitpunkt erkennbar. */
    fun distribute(context: Context, send: (to: String, text: String) -> Unit) {
        val now = System.currentTimeMillis()
        if (now < nextTry) return
        val to = LocalStorageManager.getContacts(context).filter { possible(it) && (it.call?.sentAt ?: 0L) == 0L }.randomOrNull()
        nextTry = now + if (to == null) 15_000L else (5_000L..45_000L).random()
        if (to != null) send(to.trivorId, prepare(context, to.trivorId) ?: return)
    }

    /** Eigene Hälfte zum Verschicken, legt sie beim ersten Mal an. null: Kontakt weg oder noch nicht so weit. */
    @Synchronized
    private fun prepare(context: Context, contactId: String): String? {
        val c = LocalStorageManager.findContact(context, contactId)?.takeIf(::possible) ?: return null
        val key = (c.call ?: fresh()).copy(sentAt = System.currentTimeMillis())
        LocalStorageManager.updateContact(context, contactId) { it.copy(call = key) }
        return key.ask()
    }

    /** Verarbeitet die Hälfte eines Kontakts. Rückgabe: was ihm zu antworten ist, sonst null. */
    @Synchronized
    fun received(context: Context, contactId: String, text: String): String? {
        val c = LocalStorageManager.findContact(context, contactId) ?: return null
        val r = CallKey.receive(c.call ?: fresh(), text) ?: return null
        val key = if (r.answer) r.key.copy(sentAt = System.currentTimeMillis()) else r.key
        LocalStorageManager.updateContact(context, contactId) { it.copy(call = key) }
        return if (r.answer) key.text() else null
    }

    /** Der Kontakt hat gerade geschrieben, aber nie bestätigt: Vielleicht kann seine App inzwischen telefonieren. */
    fun again(context: Context, contactId: String): String? =
        if (LocalStorageManager.findContact(context, contactId)?.call?.let { it.sentAt > 0L && it.isDue(System.currentTimeMillis()) } == true) prepare(context, contactId) else null

    /** Der Nutzer wollte anrufen, aber der Schlüssel fehlt noch: noch einmal anbieten, höchstens alle zwei Minuten. */
    fun retry(context: Context, contactId: String) {
        val sentAt = LocalStorageManager.findContact(context, contactId)?.call?.sentAt ?: return
        if (System.currentTimeMillis() - sentAt !in 0 until 120_000L) {
            LocalStorageManager.updateContact(context, contactId) { it.copy(call = it.call?.copy(sentAt = 0L)) }
            nextTry = 0L
        }
    }
}
