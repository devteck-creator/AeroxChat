package de.devteck.aeroxchat.util

import android.content.Context
import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.ContactNote
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.crypto.DeliveryPass
import de.devteck.aeroxchat.crypto.E2ee
import de.devteck.aeroxchat.crypto.Invitation
import de.devteck.aeroxchat.crypto.Invites
import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.PaddedBody
import de.devteck.aeroxchat.crypto.Passes
import de.devteck.aeroxchat.crypto.RatchetStore
import de.devteck.aeroxchat.crypto.SealedEnvelope
import de.devteck.aeroxchat.crypto.Vault
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.model.Intro
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.network.SendFailedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64

/**
 * Kontaktaufnahme. Mit der Einladung aus dem QR-Code läuft sie ohne lesbare Absenderangabe (docs/sealed-sender.md):
 *
 * A scannt B und schickt Anfrage + Startpaket + eigene Einladung + eigenen Zustellausweis. B nimmt an und schickt an diese Einladung
 * eine AX5-Nachricht mit seinem Ausweis, gleich danach sein Profil. A antwortet mit seinem Profil und noch einmal mit dem Ausweis
 * (Versionen vor 2.5.0 lesen ihn nur dort). Anfrage und Annahme werden wiederholt, bis eine Antwort da ist.
 *
 * Ohne Einladung (eingetippte ID, ältere Version, abgelaufener Code) bleibt der offene Weg, siehe [Handshake]. Die Oberfläche fragt vorher.
 */
object Intros {
    private const val MINUTE = 60_000L
    private const val RETRY_MS = 30_000L

    /** Mehr unbeantwortete Anfragen von Unbekannten zeigt die App nicht an. */
    const val MAX_WAITING = 50

    const val CODE_DEAD = "Warte – Einladung gilt nicht mehr, neu scannen"

    enum class Sent { OK, LATER, CODE_INVALID }

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val lastTry = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // ---- Entscheidungen (reine Funktionen, per Unit-Test geprüft) ---------------------------------------------

    enum class Action {
        IGNORE,
        /** Als neue Anfrage zeigen. Ein vorhandener Verlauf bleibt. */
        ASK,
        /** Bestehender Kontakt möchte neu beginnen: nachfragen, alles andere läuft weiter. */
        ASK_RESTART,
        /** Wiederholung einer Anfrage, die schon angezeigt wird. */
        REFRESH,
        ACCEPT_AGAIN, REJECT_AGAIN,
        /** Eigene Anfrage angenommen. */
        ACTIVATE,
        /** Annahme eines schon aktiven Kontakts: Ihm fehlt noch unser Ausweis. */
        PASS_AGAIN,
        /** Anfrage abgelehnt oder zurückgezogen. */
        END
    }

    /** [answer]: frühere Antwort auf diese Anfrage. [waiting]: Zahl der gerade angezeigten Anfragen. */
    fun decide(note: ContactNote.Note, contact: Contact?, answer: String?, waiting: Int): Action {
        // Ein bekannter Schlüssel wird nie ersetzt, und der erste muss zur eingegebenen langen ID passen.
        if (contact != null && !AeroxId.accepts(contact, note.keyB64)) return Action.IGNORE
        val intro = contact?.intro
        return when (note.type) {
            ContactNote.Type.REQUEST -> when {
                intro != null && intro.peerRef == note.ref ->
                    if (intro.accepted) Action.ACCEPT_AGAIN else if (stamp(note.bundle) > stamp(intro.bundle)) Action.REFRESH else Action.IGNORE
                answer == Invites.REJECTED -> Action.REJECT_AGAIN
                answer != null -> Action.IGNORE
                contact == null -> if (waiting >= MAX_WAITING) Action.IGNORE else Action.ASK
                contact.isPending || contact.removedByPeer || !contact.isVerified -> Action.ASK
                else -> Action.ASK_RESTART
            }
            ContactNote.Type.ACCEPT -> when {
                contact == null || contact.removedByPeer -> Action.IGNORE
                contact.isPending -> if (intro?.myRef == note.ref) Action.ACTIVATE else Action.IGNORE
                else -> Action.PASS_AGAIN
            }
            ContactNote.Type.REJECT -> if (contact?.isPending == true && intro?.myRef == note.ref) Action.END else Action.IGNORE
            ContactNote.Type.CANCEL -> if (intro?.peerRef == note.ref) Action.END else Action.IGNORE
        }
    }

    /** Ausstellzeit eines Startpakets (siehe Ratchet.createBundle), 0 = keins. */
    internal fun stamp(bundleB64: String): Long = try {
        java.nio.ByteBuffer.wrap(Base64.getDecoder().decode(bundleB64), 1, 8).long
    } catch (_: Exception) {
        0L
    }

    /** Was mit einer offenen (vom Server lesbaren) Anfrage passiert. Sie beweist nur, dass der Server sie so zugestellt hat. */
    enum class OpenRequest { IGNORE, ASK, ASK_RESTART }

    fun decideOpenRequest(contact: Contact?, waiting: Int): OpenRequest = when {
        contact == null -> if (waiting >= MAX_WAITING) OpenRequest.IGNORE else OpenRequest.ASK
        // Läuft schon verborgen: nicht auf den offenen Weg drängen lassen.
        contact.isPending && contact.intro != null -> OpenRequest.IGNORE
        contact.isPending || contact.removedByPeer || !contact.isVerified || contact.publicKeyBase64.isBlank() -> OpenRequest.ASK
        contact.restartAsked || contact.intro != null -> OpenRequest.IGNORE
        else -> OpenRequest.ASK_RESTART
    }

    /** Abstand bis zur nächsten Wiederholung: 10 Min, 1 h, 6 h, dann täglich. */
    fun gap(tries: Int): Long = when {
        tries <= 1 -> 10 * MINUTE
        tries == 2 -> 60 * MINUTE
        tries == 3 -> 6 * 60 * MINUTE
        else -> 24 * 60 * MINUTE
    }

    fun isDue(contact: Contact, myRevokedBefore: Long, now: Long): Boolean {
        val i = contact.intro ?: return false
        val asking = contact.isPending && i.myRef > 0L
        if (i.dead || !(asking || i.accepted)) return false
        // Neuer eigener QR-Code: An die alte Einladung kann er nicht mehr antworten.
        if (asking && i.replyId < myRevokedBefore) return true
        return i.sentAt == 0L || i.sentAt > now || now - i.sentAt >= gap(i.tries)
    }

    /** Das Netz ist wieder da: Anfragen und Annahmen, die eben noch scheiterten, gleich wieder versuchen. */
    fun networkBack() = lastTry.clear()

    fun inviteId(short: String): Long = short.substringBefore('.').toLongOrNull(36) ?: 0L

    fun canUse(short: String, now: Long = System.currentTimeMillis()): Boolean = short.isNotBlank() && Invitation.isUsable(inviteId(short), now)

    fun newRef(): Long = (java.security.SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)

    // ---- Senden ------------------------------------------------------------------------------------------------

    private fun find(context: Context, id: String): Contact? =
        LocalStorageManager.getContacts(context).firstOrNull { it.trivorId.trim().equals(id.trim(), ignoreCase = true) }

    private fun key(id: String) = id.trim().uppercase()

    private fun wrap(contactId: String, contactKey: String, invite: String, myId: String, note: ContactNote.Note): EncryptedMessageEnvelope? {
        val peer = Invitation.parse(invite, contactId, contactKey) ?: return null
        val text = ContactNote.encode(note, contactId, CryptoManager.getKeyPair()?.private ?: return null)
        // Die Zufallszahl kennt nur der Kontakt: An der Nummer auf der Hülle lässt sich der Absender nicht durchprobieren.
        val id = note.type.name + note.ref
        return EncryptedMessageEnvelope(
            messageId = SealedEnvelope.outerId(myId, id, peer.secret),
            senderId = "",
            recipientId = contactId,
            encryptedPayloadBase64 = SealedEnvelope.seal(
                SealedEnvelope.Inner(myId, id, "text", text), "", contactId, peer.id, peer.key, peer.secret, ContactNote.PLAIN_SIZE
            ),
            ivBase64 = "",
            signatureBase64 = "",
            pass = peer.header(contactKey)
        )
    }

    private fun myKey(): String = CryptoManager.getPublicKeyBase64(CryptoManager.getKeyPair()!!.public)

    private fun myName(context: Context): String = ContactNote.cleanName(
        context.applicationContext.getSharedPreferences("trivor_profile_prefs", Context.MODE_PRIVATE).getString("display_name", null).orEmpty()
    )

    private fun buildRequest(context: Context, contact: Contact, intro: Intro, myId: String): EncryptedMessageEnvelope? {
        val id = RatchetStore.key(contact.trivorId)
        val bundle = synchronized(Vault.gate) { RatchetStore.of(context, id, contact.publicKeyBase64).createBundle(id) }
        return wrap(contact.trivorId, contact.publicKeyBase64, intro.invite, myId, ContactNote.Note(
            ContactNote.Type.REQUEST, myId, myKey(), intro.myRef, myName(context), E2ee.keysMessageText(context, myId),
            Base64.getEncoder().encodeToString(bundle), Invites.current(context), pass = Passes.ring(context).current?.let { DeliveryPass.text(it) }.orEmpty()
        ))
    }

    private fun buildAccept(context: Context, contact: Contact, intro: Intro, myId: String): EncryptedMessageEnvelope? {
        val pass = Passes.ring(context).current ?: return null
        val id = RatchetStore.key(contact.trivorId)
        val messageId = java.util.UUID.randomUUID().toString()
        val plain = PaddedBody.encode(PaddedBody.Body(Base64.getEncoder().encodeToString(DeliveryPass.text(pass).toByteArray(Charsets.UTF_8)), Delivery.MSG_TYPE, 0L))
        val aad = MessageCrypto.aad(myId, contact.trivorId, messageId, PaddedBody.outerType(Delivery.MSG_TYPE))
        val sealed = synchronized(Vault.gate) { RatchetStore.of(context, id, contact.publicKeyBase64).run { seal(id, content(plain, aad)) } }
        LocalStorageManager.setPassSent(context, contact.trivorId, pass.id, System.currentTimeMillis())
        return wrap(contact.trivorId, contact.publicKeyBase64, intro.invite, myId, ContactNote.Note(
            ContactNote.Type.ACCEPT, myId, myKey(), intro.peerRef, myName(context), keys = E2ee.keysMessageText(context, myId), messageId = messageId, sealed = sealed
        ))
    }

    /** Schickt die offene Anfrage oder Annahme an diesen Kontakt (noch einmal). */
    private suspend fun transmit(context: Context, client: SecureNetworkClient, myId: String, contactId: String): Sent {
        val sent = transmitNow(context, client, myId, contactId)
        // Die Annahme ist draußen: Ab jetzt nimmt er unsere Nachrichten an, also Profil und Wartendes hinterher.
        if (sent == Sent.OK) find(context, contactId)?.let {
            if (it.intro?.accepted == true && Passes.route(it) == Passes.Route.SEALED) {
                Outbox.force()
                if (it.intro.tries == 1) scope.launch { try { Handshake.sendProfile(context, client, myId, it.trivorId) } catch (_: Exception) {} }
            }
        }
        return sent
    }

    private suspend fun transmitNow(context: Context, client: SecureNetworkClient, myId: String, contactId: String): Sent = mutex.withLock {
        val contact = find(context, contactId) ?: return Sent.LATER
        val intro = contact.intro ?: return Sent.LATER
        lastTry[key(contactId)] = System.currentTimeMillis()
        val replyId = Invites.ring(context).current?.id ?: 0L
        val env = try {
            if (intro.accepted) buildAccept(context, contact, intro, myId) else buildRequest(context, contact, intro, myId)
        } catch (e: Exception) {
            android.util.Log.e("Intros", "Nicht verpackt: ${e.javaClass.simpleName}")
            return Sent.LATER
        } ?: return Sent.LATER
        val result = client.sendMessage(env)
        val rejected = (result.exceptionOrNull() as? SendFailedException)?.error == SendError.PASS_REJECTED
        LocalStorageManager.updateContact(context, contactId) { c ->
            val now = c.intro
            // Inzwischen beantwortet oder mit einem neuen Code gestellt: nichts überschreiben.
            if (now == null || now.invite != intro.invite || now.myRef != intro.myRef || now.accepted != intro.accepted) c
            else if (rejected) c.copy(intro = now.copy(dead = true), lastMessage = if (c.isPending && c.lastMessage.startsWith("Warte")) CODE_DEAD else c.lastMessage)
            else if (result.isSuccess) c.copy(intro = now.copy(sentAt = System.currentTimeMillis(), tries = now.tries + 1, replyId = replyId))
            else c
        }
        if (rejected) Sent.CODE_INVALID else if (result.isSuccess) Sent.OK else Sent.LATER
    }

    /** Neue Anfrage mit der Einladung aus dem QR-Code. [contact]: aus AddContact.plan. */
    suspend fun request(context: Context, client: SecureNetworkClient, myId: String, contact: Contact, invite: String): Sent = withContext(Dispatchers.IO) {
        // Schon einmal gefragt: dieselbe Zufallszahl, damit der andere keine zweite Anfrage sieht.
        val ref = find(context, contact.trivorId)?.takeIf { it.isPending }?.intro?.myRef?.takeIf { it > 0L } ?: newRef()
        LocalStorageManager.addContact(context, contact.copy(intro = Intro(myRef = ref, invite = invite)))
        transmit(context, client, myId, contact.trivorId)
    }

    /** Anfrage über den offenen Weg: Der Server sieht, wer wen anfragt. Nur nach Rückfrage. */
    suspend fun requestOpenly(context: Context, client: SecureNetworkClient, myId: String, contact: Contact) = withContext(Dispatchers.IO) {
        LocalStorageManager.addContact(context, contact.copy(intro = null))
        Outbox.send(context, client, open(myId, contact, Handshake.REQUEST))
    }

    private fun open(myId: String, to: Contact, text: String) = EncryptedMessageEnvelope(
        messageId = java.util.UUID.randomUUID().toString(),
        senderId = myId,
        recipientId = to.trivorId,
        // Beim Ablehnen und Zurückziehen ist der Kontakt schon gelöscht.
        longId = de.devteck.aeroxchat.network.WireId.fullOrBlank(de.devteck.aeroxchat.network.WireId.of(to, "")),
        encryptedPayloadBase64 = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)),
        ivBase64 = "MOCK_IV",
        signatureBase64 = "MOCK_SIGNATURE"
    )

    /** Annehmen. Erst hier wird ein früherer Verlauf mit diesem Kontakt gelöscht. false: Anfrage nicht verwendbar. */
    suspend fun accept(context: Context, client: SecureNetworkClient, myId: String, contactId: String): Boolean = withContext(Dispatchers.IO) {
        val contact = find(context, contactId) ?: return@withContext false
        val intro = contact.intro
        if (intro?.accepted == true && !contact.restartAsked) return@withContext true
        val sealed = intro != null && intro.peerRef > 0L
        val ready = synchronized(Vault.gate) {
            if (Vault.isLocked(context.filesDir)) return@synchronized false
            // Läuft noch eine eigene Anfrage, gehört der Schlüsselstand schon zum neuen Anfang.
            if (contact.restartAsked && (intro?.myRef ?: 0L) == 0L) RatchetStore.forget(context, contact.trivorId)
            val ok = !sealed || E2ee.acceptBundle(context, contact, E2ee.BUNDLE + intro!!.bundle + "]")
            if (ok) LocalStorageManager.clearChatCompletely(context, contact.trivorId)
            ok
        }
        if (!ready) return@withContext false
        val pass = if (sealed) peerPass(contact, intro!!.pass) else null
        LocalStorageManager.updateContact(context, contact.trivorId) {
            it.copy(
                isPending = false, removedByPeer = false, isVerified = true, restartAsked = false, profileOwed = true,
                lastMessage = "Chat gestartet", lastMessageTime = "Gerade eben",
                ratchet = false, readsV4 = sealed || it.readsV4, readsV5 = sealed, capsSentAt = 0L,
                call = null,
                sealedSender = sealed, passSentId = 0L, passSentAt = 0L, passAckedId = 0L,
                passId = pass?.id ?: 0L, passSig = pass?.sigB64.orEmpty(), passKeyBase64 = pass?.publicB64.orEmpty(), passSecretBase64 = pass?.secretB64.orEmpty(),
                // Jede Version mit Einladungen bestätigt den Empfang.
                sendsReceipts = sealed || it.sendsReceipts,
                intro = if (sealed) intro!!.copy(accepted = true, bundle = "", keys = "", pass = "", sentAt = 0L, tries = 0) else null
            )
        }
        if (sealed) {
            E2ee.applyKeys(context, contact.trivorId, intro!!.keys)
            Invites.setAnswer(context, contact.trivorId, intro.peerRef, Invites.DONE)
            transmit(context, client, myId, contact.trivorId)
        } else {
            Outbox.send(context, client, open(myId, contact, Handshake.CONFIRM))
        }
        true
    }

    /** Zustellausweis aus der Anfrage. Sie ist von [contact] für uns unterschrieben, der Ausweis selbst auch. */
    private fun peerPass(contact: Contact, text: String): DeliveryPass.Peer? = if (text.isBlank()) null else try {
        DeliveryPass.parse(text, contact.trivorId, MessageCrypto.publicKeyFromX509(contact.publicKeyBase64))
    } catch (_: Exception) {
        null
    }

    suspend fun reject(context: Context, client: SecureNetworkClient, myId: String, contactId: String) = withContext(Dispatchers.IO) {
        val contact = find(context, contactId) ?: return@withContext
        val intro = contact.intro
        if (intro != null && intro.peerRef > 0L) {
            Invites.setAnswer(context, contact.trivorId, intro.peerRef, Invites.REJECTED)
            endRequest(context, contact.trivorId)
            sendEnd(context, client, myId, contact, intro.invite, ContactNote.Type.REJECT, intro.peerRef)
        } else {
            endRequest(context, contact.trivorId)
            // Einem Kontakt mit verborgenem Absender nicht offen antworten: Die Anfrage kann vom Server erfunden sein.
            if (Passes.route(contact) == Passes.Route.OPEN) Outbox.send(context, client, open(myId, contact, "[TRIVOR_REJECTED]"))
        }
    }

    /** Eigene Anfrage zurückziehen. */
    suspend fun cancel(context: Context, client: SecureNetworkClient, myId: String, contactId: String) = withContext(Dispatchers.IO) {
        val contact = find(context, contactId) ?: return@withContext
        val intro = contact.intro
        endRequest(context, contact.trivorId)
        takeBackPass(context, intro)
        if (intro != null && intro.myRef > 0L) sendEnd(context, client, myId, contact, intro.invite, ContactNote.Type.CANCEL, intro.myRef)
        else Outbox.send(context, client, open(myId, contact, "[TRIVOR_CANCEL_REQUEST]"))
    }

    /** Mit der Anfrage ging der eigene Ausweis mit. Wird kein Kontakt daraus, soll er nicht gültig bleiben. */
    private fun takeBackPass(context: Context, intro: Intro?) {
        if (intro != null && intro.myRef > 0L && intro.sentAt > 0L) Passes.revoke(context)
    }

    private suspend fun sendEnd(context: Context, client: SecureNetworkClient, myId: String, contact: Contact, invite: String, type: ContactNote.Type, ref: Long) {
        if (!canUse(invite)) return
        val env = try { wrap(contact.trivorId, contact.publicKeyBase64, invite, myId, ContactNote.Note(type, myId, myKey(), ref)) } catch (_: Exception) { null }
        if (env != null) Outbox.send(context, client, env)
    }

    /** Gibt es einen Verlauf, der beim Annehmen verloren ginge? Die Startzeile zählt nicht. */
    fun hasHistory(context: Context, contactId: String): Boolean =
        LocalStorageManager.getChatMessages(context, contactId).any { it.text != "Chat gestartet" }

    /** Anfrage erledigt, ohne dass ein Kontakt daraus wurde. Gibt es einen früheren Verlauf, bleibt er lesbar stehen. */
    fun endRequest(context: Context, contactId: String) {
        val contact = find(context, contactId) ?: return
        when {
            contact.restartAsked -> LocalStorageManager.updateContact(context, contact.trivorId) {
                it.copy(restartAsked = false, intro = it.intro?.takeIf { i -> i.accepted }?.copy(peerRef = 0L))
            }
            !hasHistory(context, contact.trivorId) -> LocalStorageManager.deleteContact(context, contact.trivorId)
            else -> LocalStorageManager.updateContact(context, contact.trivorId) { it.copy(isPending = false, removedByPeer = true, intro = null) }
        }
    }

    /** Wiederholt offene Anfragen und Annahmen. Höchstens eine je Aufruf. */
    suspend fun tick(context: Context, client: SecureNetworkClient, myId: String) {
        val now = System.currentTimeMillis()
        val open = LocalStorageManager.getContacts(context).filter { it.intro != null }
        if (open.isEmpty()) return
        for (c in open) {
            val i = c.intro!!
            if (canUse(i.invite, now)) continue
            if (i.accepted) LocalStorageManager.updateContact(context, c.trivorId) { it.copy(intro = null) }
            else if (c.isPending && i.myRef > 0L && !i.dead) LocalStorageManager.updateContact(context, c.trivorId) {
                it.copy(intro = i.copy(dead = true), lastMessage = if (it.lastMessage.startsWith("Warte")) CODE_DEAD else it.lastMessage)
            }
        }
        val due = open.filter { canUse(it.intro!!.invite, now) && isDue(it, Invites.minimum(context), now) && now - (lastTry[key(it.trivorId)] ?: 0L) !in 0 until RETRY_MS }
        due.randomOrNull()?.let { transmit(context, client, myId, it.trivorId) }
    }

    // ---- Empfangen ---------------------------------------------------------------------------------------------

    /** [message]: noch zu verarbeitende AX5-Nachricht aus einer Annahme. */
    class Result(val notify: String? = null, val message: EncryptedMessageEnvelope? = null, val activated: Boolean = false, val passAgain: Boolean = false, val sendNow: Boolean = false)

    private val NOTHING = Result()

    /** Zahl der angezeigten Anfragen von anderen. */
    fun waiting(contacts: List<Contact>): Int = contacts.count { it.isPending && !it.lastMessage.startsWith("Warte") }

    /** Soll die App das bei gesperrtem Tresor melden? Text der Meldung oder null. */
    fun noticeWhileLocked(context: Context, env: EncryptedMessageEnvelope): String? {
        val note = ContactNote.open(env.encryptedPayloadBase64, env.recipientId, env.senderId) ?: return null
        val contacts = LocalStorageManager.getContacts(context)
        return when (decide(note, find(context, note.from), Invites.answer(context, note.from, note.ref), waiting(contacts))) {
            Action.ASK, Action.ASK_RESTART -> "Neue Kontaktanfrage"
            Action.ACTIVATE -> find(context, note.from)?.name
            else -> null
        }
    }

    /** Verarbeitet eine Kontaktnachricht. [send]: für Antworten, die Netz brauchen. */
    fun incoming(context: Context, client: SecureNetworkClient, env: EncryptedMessageEnvelope, send: (suspend () -> Unit) -> Unit): Result {
        val me = env.recipientId
        val note = ContactNote.open(env.encryptedPayloadBase64, me, env.senderId) ?: return NOTHING
        val contacts = LocalStorageManager.getContacts(context)
        val contact = find(context, note.from)
        val action = decide(note, contact, Invites.answer(context, note.from, note.ref), waiting(contacts))
        // Ohne gültige Einladung könnten wir nicht verborgen antworten.
        if (note.type == ContactNote.Type.REQUEST && (Invitation.parse(note.invite, note.from, note.keyB64) == null || stamp(note.bundle) == 0L)) return NOTHING
        // Auch wenn die Anfrage dazu erst später eintrifft: zurückgezogen ist zurückgezogen.
        if (note.type == ContactNote.Type.CANCEL) Invites.setAnswer(context, note.from, note.ref, Invites.DONE)
        when (action) {
            Action.IGNORE -> return NOTHING
            Action.ASK, Action.ASK_RESTART -> {
                val shown = "${note.from} möchte dich hinzufügen"
                val intro = Intro(myRef = contact?.intro?.myRef ?: 0L, peerRef = note.ref, invite = note.invite, bundle = note.bundle, keys = note.keys, pass = note.pass)
                if (contact == null) LocalStorageManager.addContact(context, Contact(
                    id = System.currentTimeMillis().toString(), name = note.name.ifBlank { "Kontakt ${note.from}" }, trivorId = note.from,
                    publicKeyBase64 = note.keyB64, lastMessage = shown, lastMessageTime = "Gerade eben", isPending = true, intro = intro
                )) else LocalStorageManager.updateContact(context, contact.trivorId) {
                    if (action == Action.ASK_RESTART) it.copy(restartAsked = true, intro = intro.copy(myRef = 0L))
                    else it.copy(isPending = true, removedByPeer = false, isVerified = true, publicKeyBase64 = note.keyB64, intro = intro, lastMessage = shown, lastMessageTime = "Gerade eben")
                }
                return Result(notify = "Neue Kontaktanfrage")
            }
            Action.REFRESH -> LocalStorageManager.updateContact(context, note.from) { it.copy(intro = it.intro!!.copy(invite = note.invite, bundle = note.bundle, keys = note.keys, pass = note.pass)) }
            Action.ACCEPT_AGAIN -> {
                // Er hat die Annahme nicht bekommen und schickt ein neues Startpaket. Ein altes wird dabei abgelehnt.
                if (!E2ee.acceptBundle(context, contact!!, E2ee.BUNDLE + note.bundle + "]")) return NOTHING
                LocalStorageManager.updateContact(context, note.from) { it.copy(intro = it.intro!!.copy(invite = note.invite, sentAt = 0L, dead = false)) }
                E2ee.applyKeys(context, note.from, note.keys)
                send { transmit(context, client, me, note.from) }
            }
            Action.REJECT_AGAIN -> send {
                sendEnd(context, client, me, Contact(id = "", name = "", trivorId = note.from, publicKeyBase64 = note.keyB64), note.invite, ContactNote.Type.REJECT, note.ref)
            }
            Action.ACTIVATE, Action.PASS_AGAIN -> {
                val message = env.copy(
                    messageId = note.messageId, senderId = note.from, encryptedPayloadBase64 = note.sealed,
                    msgType = PaddedBody.outerType(Delivery.MSG_TYPE), viaInvite = false, anonymous = true
                )
                if (note.messageId.isBlank() || !note.sealed.startsWith(de.devteck.aeroxchat.crypto.Ratchet.PREFIX)) return NOTHING
                val id = RatchetStore.key(note.from)
                try {
                    // Nur zur Probe, gespeichert wird bei der eigentlichen Verarbeitung: Ohne lesbaren Ausweis bleibt die Anfrage offen.
                    RatchetStore.of(context, id, note.keyB64).open(id, note.sealed, MessageCrypto.aad(message.senderId, me, message.messageId, message.msgType))
                } catch (_: Exception) {
                    return NOTHING
                }
                if (action == Action.PASS_AGAIN) return Result(message = message, passAgain = true, sendNow = true)
                Invites.setAnswer(context, note.from, contact!!.intro!!.peerRef, Invites.DONE)
                LocalStorageManager.updateContact(context, note.from) {
                    it.copy(
                        name = note.name.ifBlank { it.name },
                        isPending = false, removedByPeer = false, isVerified = true, publicKeyBase64 = note.keyB64, intro = null,
                        call = null, readsV4 = true, readsV5 = true, sealedSender = true, sendsReceipts = true, passId = 0L, passSentId = 0L, passSentAt = 0L, passAckedId = 0L,
                        lastMessage = "Chat gestartet", lastMessageTime = "Gerade eben"
                    )
                }
                E2ee.applyKeys(context, note.from, note.keys)
                return Result(notify = note.name.ifBlank { contact.name }, message = message, activated = true, passAgain = true, sendNow = true)
            }
            Action.END -> {
                endRequest(context, note.from)
                if (note.type == ContactNote.Type.REJECT) takeBackPass(context, contact?.intro)
            }
        }
        return NOTHING
    }
}
