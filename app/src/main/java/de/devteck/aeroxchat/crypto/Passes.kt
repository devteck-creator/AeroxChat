package de.devteck.aeroxchat.crypto

import android.content.Context
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.util.LocalStorageManager
import java.io.File
import java.util.Base64

/**
 * Verbindet [DeliveryPass] und [SealedEnvelope] mit dem Gerät.
 *
 * Die eigenen Umschlagschlüssel liegen absichtlich nicht im Tresor: Sie schützen nur die Absenderangabe, und gesperrt soll die
 * App weiter melden können, von wem eine Nachricht kommt.
 */
object Passes {
    private const val FILE = "trivor_passes.json"

    /** Markierung an ausgehenden Umschlägen: Darf angemeldet gesendet werden, wenn kein gültiger Ausweis da ist. Nur für
     *  Mitteilungen, ohne die sonst beide Seiten für immer aufeinander warten würden (Ausweis, Startpaket, Schlüssel). */
    const val OPEN_OK = "open"

    /** Als zuletzt gesendete Nummer: Der Kontakt hat nach dem Ausweis gefragt. */
    private const val ASKED = 1L

    private var cached: DeliveryPass.Ring? = null
    @Volatile
    private var nextTry = 0L

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun load(f: File): DeliveryPass.Ring = cached ?: try {
        if (f.exists()) DeliveryPass.fromJson(SecureFileStore.readText(f)) else DeliveryPass.Ring()
    } catch (_: Exception) {
        DeliveryPass.Ring() // beschädigt: neu anfangen, Kontakte bekommen den neuen Ausweis
    }

    private fun generator(): (Long) -> DeliveryPass.Own = { id ->
        // Nie nebenbei eine neue Identität anlegen, z. B. während das Konto gelöscht wird.
        val identity = CryptoManager.getKeyPair() ?: throw IllegalStateException("keine Identität")
        DeliveryPass.create(CryptoManager.generateTrivorId(identity.public), id, identity.private)
    }

    @Synchronized
    fun ring(context: Context, now: Long = System.currentTimeMillis()): DeliveryPass.Ring {
        val f = file(context)
        // Nach einer Löschung aller Daten darf nichts Altes aus dem Speicher weiterleben.
        if (!f.exists()) cached = null
        val before = load(f)
        val after = DeliveryPass.maintain(before, now, generator())
        if (after != before || !f.exists()) SecureFileStore.writeText(f, DeliveryPass.toJson(after))
        cached = after
        return after
    }

    /** Der gespeicherte Stand, ohne etwas zu ändern. */
    @Synchronized
    private fun peek(context: Context): DeliveryPass.Ring? {
        val f = file(context)
        if (!f.exists()) return null
        return load(f).also { cached = it }
    }

    /** Ein Kontakt, der den Ausweis hatte, ist weg: neuen ausstellen. */
    @Synchronized
    fun revoke(context: Context, now: Long = System.currentTimeMillis()) {
        try {
            val after = DeliveryPass.revoke(ring(context, now), now, generator())
            SecureFileStore.writeText(file(context), DeliveryPass.toJson(after))
            cached = after
            nextTry = 0L
        } catch (e: Exception) {
            android.util.Log.e("Passes", "Neuer Ausweis fehlgeschlagen: ${e.javaClass.simpleName}")
        }
    }

    /** Für die Abfrage beim Server: ältester noch gültiger Ausweis, 0 = keine Einschränkung. */
    fun minimum(context: Context): Long = try {
        peek(context)?.let { DeliveryPass.minimum(it, System.currentTimeMillis()) } ?: 0L
    } catch (_: Exception) {
        0L
    }

    // ---- Senden ---------------------------------------------------------------------------------------------

    enum class Route { OPEN, SEALED, WAIT }

    /** Wer einmal einen Ausweis geschickt hat, bekommt nie mehr Nachrichten mit offener Absenderangabe. */
    fun route(contact: Contact?, now: Long = System.currentTimeMillis()): Route = when {
        contact == null || !contact.sealedSender -> Route.OPEN
        // Unsere Annahme ist noch nicht hinausgegangen: Vorher verwirft er alles andere von uns.
        contact.intro?.let { it.accepted && it.sentAt == 0L } == true -> Route.WAIT
        DeliveryPass.isUsable(contact.passId, now) && contact.publicKeyBase64.isNotBlank() -> Route.SEALED
        else -> Route.WAIT
    }

    /** Verpackt eine fertig verschlüsselte Nachricht. [payload]: alles, oder nur der Kopf, wenn [bodyB64] nicht leer ist. */
    fun wrap(contact: Contact, env: EncryptedMessageEnvelope, payload: String, bodyB64: String = ""): EncryptedMessageEnvelope {
        val secret = Base64.getDecoder().decode(contact.passSecretBase64)
        // Nur für Chat-Nachrichten, nicht für Bestätigungen und Klingeln.
        val root = if (env.msgType == de.devteck.aeroxchat.util.Delivery.MSG_TYPE || env.msgType == de.devteck.aeroxchat.call.CallSignal.MSG_TYPE) null
            else contact.call?.takeIf { it.ready }?.root(env.senderId, contact.trivorId)
        val sealed = SealedEnvelope.seal(
            SealedEnvelope.Inner(env.senderId, env.messageId, env.msgType, payload, root?.let { ArrivalProof.ask(it, env.messageId) } ?: ArrivalProof.none()), bodyB64,
            env.recipientId, contact.passId, MessageCrypto.publicKeyFromX509(contact.passKeyBase64), secret
        )
        return env.copy(
            messageId = SealedEnvelope.outerId(env.senderId, env.messageId, secret),
            senderId = "",
            encryptedPayloadBase64 = sealed,
            msgType = "text",
            durationMs = 0L,
            pass = DeliveryPass.header(contact.publicKeyBase64, contact.passId, contact.passSig),
            arrival = root?.let { ArrivalProof.proof(it, env.messageId) } ?: ""
        )
    }

    /** Der Server hat den Ausweis abgelehnt: nicht weiter benutzen. [header]: der abgelehnte, falls inzwischen ein neuer da ist. */
    fun rejected(context: Context, recipientId: String, header: String) {
        val id = header.split(".").getOrNull(2)?.toLongOrNull() ?: return
        LocalStorageManager.dropPeerPass(context, recipientId, id)
    }

    /** Verteilt den eigenen Ausweis. Höchstens einer je Aufruf und mit Pausen, sonst wären die Kontakte am Zeitpunkt erkennbar. */
    suspend fun distribute(context: Context, client: SecureNetworkClient, myId: String) {
        val now = System.currentTimeMillis()
        if (now < nextTry) return
        val current = try { ring(context, now).current } catch (_: IllegalStateException) { null } ?: return
        val due = LocalStorageManager.getContacts(context).filter {
            // Selbst kein gültiger Ausweis von ihm (lange kein Kontakt): nur auf seine Anfrage, sonst sähe der Server uns als Absender.
            (route(it, now) != Route.WAIT || it.passSentId == ASKED) &&
            !it.isPending && !it.removedByPeer && it.isVerified && it.ratchet && it.publicKeyBase64.isNotBlank() &&
                DeliveryPass.isDue(current.id, it.passAckedId, it.passSentId, it.passSentAt, now)
        }
        if (due.isEmpty()) {
            nextTry = now + 15_000L
            return
        }
        // Wer noch nie einen bekam, schreibt bisher offen: Da gibt es nichts zu verschleiern.
        val fresh = due.filter { it.passSentId == 0L }
        val to = fresh.firstOrNull() ?: due.random()
        nextTry = if (fresh.size > 1) 0L else now + (10_000L..90_000L).random()
        LocalStorageManager.setPassSent(context, to.trivorId, current.id, now)
        de.devteck.aeroxchat.util.Outbox.send(
            context, client,
            EncryptedMessageEnvelope(
                messageId = java.util.UUID.randomUUID().toString(),
                senderId = myId,
                recipientId = to.trivorId,
                encryptedPayloadBase64 = Base64.getEncoder().encodeToString(DeliveryPass.text(current).toByteArray(Charsets.UTF_8)),
                ivBase64 = "",
                signatureBase64 = "",
                msgType = de.devteck.aeroxchat.util.Delivery.MSG_TYPE,
                pass = OPEN_OK
            )
        )
    }

    /** Der Kontakt braucht den Ausweis noch einmal. */
    fun resend(context: Context, contactId: String) {
        LocalStorageManager.setPassAcked(context, contactId, 0L)
        LocalStorageManager.setPassSent(context, contactId, ASKED, 0L)
        nextTry = 0L
    }

    // ---- Empfangen ------------------------------------------------------------------------------------------

    /** Öffnet die Hülle. Andere Formate kommen unverändert zurück, null: nicht lesbar. */
    fun unwrap(context: Context, env: EncryptedMessageEnvelope): EncryptedMessageEnvelope? {
        if (!SealedEnvelope.isSealed(env.encryptedPayloadBase64)) return env.copy(anonymous = false, sealedHead = "", viaInvite = false)
        return try {
            val ring = peek(context) ?: return Invites.unwrap(context, env)
            val opened = SealedEnvelope.open(env.encryptedPayloadBase64, env.recipientId) { id ->
                ring.find(id)?.let {
                    SealedEnvelope.Own(MessageCrypto.publicKeyFromX509(it.publicB64), MessageCrypto.privateKeyFromPkcs8(it.privateB64), Base64.getDecoder().decode(it.secretB64))
                }
            }
            val inner = opened.inner
            // Der Inhalt bleibt im Text stehen: Eine Kopie wären bei großen Medien leicht 50 MB.
            env.copy(
                messageId = inner.messageId, senderId = inner.senderId, msgType = inner.msgType, durationMs = 0L, anonymous = true,
                encryptedPayloadBase64 = if (opened.bodyAt >= 0) env.encryptedPayloadBase64 else inner.payload,
                sealedHead = if (opened.bodyAt >= 0) inner.payload else "",
                bodyAt = opened.bodyAt.coerceAtLeast(0),
                arrival = inner.ask
            ).takeIf { inner.messageId.isNotBlank() && !SealedEnvelope.isSealed(inner.payload) }
        } catch (_: Exception) {
            // Nicht an einen Ausweis gerichtet: vielleicht an die Einladung aus dem QR-Code.
            Invites.unwrap(context, env)
        }
    }
}
