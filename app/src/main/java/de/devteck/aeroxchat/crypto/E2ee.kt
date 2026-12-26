package de.devteck.aeroxchat.crypto

import android.content.Context
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.util.LocalStorageManager
import org.json.JSONObject
import java.io.File
import java.security.KeyPair
import java.util.Base64

/**
 * Verbindet [MessageCrypto] mit dem Gerät: eigene rotierende Empfangsschlüssel (verschlüsselt gespeichert, siehe [PreKeys]),
 * Schlüsselaustausch mit Kontakten und das Ver- und Entschlüsseln der Umschläge.
 */
object E2ee {
    private const val ENC_KEY_FILE = "trivor_enckey.json"
    private const val KEYS = "[TRIVOR_KEYS:"
    private const val KEYS3 = "[TRIVOR_KEYS3:"
    private const val KEYREQ = "[TRIVOR_KEYREQ"
    private const val PREKEY_FILE = "trivor_prekeys.json"
    private var lastAnnounceTry = 0L
    private val lastKeyOffer = HashMap<String, Long>()
    /** Letzte Anfrage und Zahl der Anfragen ohne Antwort. */
    private val lastKeyRequest = HashMap<String, Pair<Long, Int>>()
    private val lastNotice = HashMap<String, Long>()

    /** Startpaket für AX5 (siehe [Ratchet]). Geht immer im älteren verschlüsselten und unterschriebenen Format hinaus. */
    const val BUNDLE = "[TRIVOR_BUNDLE:"
    private val lastBundleSent = HashMap<String, Long>()
    private val lastBundleTry = HashMap<String, Long>()
    private const val BUNDLE_RETRY_MS = 30_000L

    /** Abstand zwischen zwei Startpaketen: beim ersten Umstieg, nach verlorenem Schlüsselstand, nach Unlesbarem. */
    const val GAP_FIRST = 6 * 60 * 60_000L
    const val GAP_BROKEN = 60_000L
    const val GAP_UNREADABLE = 10 * 60_000L

    enum class Kind { REQUEST, CONFIRM, REJECT, CANCEL, KEYS, KEYREQ, OTHER }

    /** Erkennt Anmelde- und Schlüssel-Steuernachrichten am Anfang des (Base64-)Inhalts. */
    fun kindOfPlainPayload(payloadB64: String): Kind {
        val head = try {
            val n = (minOf(payloadB64.length, 48) / 4) * 4
            String(Base64.getDecoder().decode(payloadB64.substring(0, n)), Charsets.UTF_8)
        } catch (_: Exception) {
            return Kind.OTHER
        }
        return when {
            head.startsWith("[TRIVOR_REQUEST") -> Kind.REQUEST
            head.startsWith("[TRIVOR_CONFIRM") -> Kind.CONFIRM
            head.startsWith("[TRIVOR_REJECT") -> Kind.REJECT
            head.startsWith("[TRIVOR_CANCEL") -> Kind.CANCEL
            head.startsWith(KEYS) || head.startsWith(KEYS3) -> Kind.KEYS
            head.startsWith(KEYREQ) -> Kind.KEYREQ
            else -> Kind.OTHER
        }
    }

    /** Der alte feste Schlüssel aus Versionen vor 1.4.0. Nur noch zum Lesen, wird nicht neu erzeugt. */
    @Synchronized
    private fun legacyKeyPair(context: Context): KeyPair? {
        val f = File(context.applicationContext.filesDir, ENC_KEY_FILE)
        return try {
            if (!f.exists()) return null
            val o = JSONObject(SecureFileStore.readText(f))
            KeyPair(MessageCrypto.publicKeyFromX509(o.getString("pub")), MessageCrypto.privateKeyFromPkcs8(o.getString("priv")))
        } catch (_: Exception) {
            null
        }
    }

    private fun loadRing(f: File): PreKeys.Ring = try {
        if (f.exists()) PreKeys.fromJson(SecureFileStore.readText(f)) else PreKeys.Ring()
    } catch (_: Exception) {
        PreKeys.Ring() // beschädigt: neu anfangen, Kontakte bekommen den neuen Schlüssel
    }

    /** Liefert den Schlüsselring, legt fällige Schlüssel an und löscht abgelaufene. */
    @Synchronized
    fun preKeyRing(context: Context): PreKeys.Ring {
        val dir = context.applicationContext.filesDir
        val f = File(dir, PREKEY_FILE)
        val before = loadRing(f)
        val now = System.currentTimeMillis()
        val after = PreKeys.maintain(before, now) { id ->
            val kp = MessageCrypto.generateEncryptionKeyPair()
            PreKeys.PreKey(id, Base64.getEncoder().encodeToString(kp.public.encoded), Base64.getEncoder().encodeToString(kp.private.encoded))
        }
        if (after != before) SecureFileStore.writeText(f, PreKeys.toJson(after))
        if (PreKeys.legacyExpired(after, now)) {
            LocalStorageManager.wipeFileSecurely(File(dir, ENC_KEY_FILE))
        }
        return after
    }

    @Synchronized
    private fun markAnnounced(context: Context, keyId: Long) {
        val f = File(context.applicationContext.filesDir, PREKEY_FILE)
        SecureFileStore.writeText(f, PreKeys.toJson(loadRing(f).copy(announcedId = keyId)))
    }

    /** "[TRIVOR_KEYS3:Identität:Schlüssel:Nummer:Signatur]" mit dem aktuellen Empfangsschlüssel. */
    fun keysMessageText(context: Context, myId: String): String {
        val identity = CryptoManager.getOrCreateKeyPair(context)
        val idPub = Base64.getEncoder().encodeToString(identity.public.encoded)
        val key = preKeyRing(context).current!!
        val sig = MessageCrypto.signPreKey(myId, key.id, key.publicB64, identity.private)
        return "$KEYS3$idPub:${key.publicB64}:${key.id}:$sig]"
    }

    private fun plainEnvelope(from: String, to: String, text: String) = EncryptedMessageEnvelope(
        messageId = java.util.UUID.randomUUID().toString(),
        senderId = from,
        recipientId = to,
        encryptedPayloadBase64 = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)),
        ivBase64 = "",
        signatureBase64 = ""
    )

    /** [openOk]: Darf angemeldet hinaus, wenn der Ausweis des Kontakts fehlt oder nicht mehr gilt. */
    suspend fun sendKeys(context: Context, client: SecureNetworkClient, myId: String, to: String, openOk: Boolean = true): Boolean = try {
        deliver(context, client, plainEnvelope(myId, to, keysMessageText(context, myId)), openOk)
    } catch (_: Exception) {
        false
    }

    /** Sendet eine fertige kleine Mitteilung (Schlüssel, Startpaket), wenn möglich ohne Absenderangabe. */
    private suspend fun deliver(context: Context, client: SecureNetworkClient, env: EncryptedMessageEnvelope, openOk: Boolean): Boolean {
        val contact = findContact(context, env.recipientId)
        if (contact != null && Passes.route(contact) == Passes.Route.SEALED) {
            val wrapped = Passes.wrap(contact, env, env.encryptedPayloadBase64)
            val result = client.sendMessage(wrapped)
            if ((result.exceptionOrNull() as? de.devteck.aeroxchat.network.SendFailedException)?.error != de.devteck.aeroxchat.network.SendError.PASS_REJECTED)
                return result.isSuccess
            Passes.rejected(context, env.recipientId, wrapped.pass)
        }
        // Verborgene Kontaktaufnahme läuft noch: auf den Ausweis warten, nicht offen senden.
        if (openOk && introRunning(contact)) return false
        // Lange kein Kontakt: nichts offen senden. Braucht er den Schlüssel wieder, fragt seine App von selbst danach.
        if (!openOk && Passes.route(findContact(context, env.recipientId)) != Passes.Route.OPEN) return true
        return client.sendMessage(env, address(context, env)).isSuccess
    }

    /** Schickt die eigenen Schlüssel ungefragt, höchstens einmal pro Minute und Kontakt. */
    suspend fun offerKeys(context: Context, client: SecureNetworkClient, myId: String, to: String) {
        val now = System.currentTimeMillis()
        synchronized(lastKeyOffer) {
            if (now - (lastKeyOffer[to] ?: 0L) < 60_000L) return
            lastKeyOffer[to] = now
        }
        sendKeys(context, client, myId, to)
    }

    /** Nach einem Schlüsselwechsel den neuen Schlüssel an alle Kontakte schicken. Bei Fehlern frühestens nach 10 Minuten erneut. */
    suspend fun announceIfDue(context: Context, client: SecureNetworkClient, myId: String) {
        val ring = preKeyRing(context)
        val current = ring.current ?: return
        if (current.id == ring.announcedId) return
        val now = System.currentTimeMillis()
        if (now - lastAnnounceTry < 10 * 60_000L) return
        lastAnnounceTry = now
        var allSent = true
        LocalStorageManager.getContacts(context)
            .filter { !it.isPending && !it.removedByPeer }
            .shuffled()
            .forEach {
                // Mit Pausen: Kämen alle auf einmal, wären die Kontakte trotz verborgener Absenderangabe zu erkennen.
                if (it.sealedSender) kotlinx.coroutines.delay((5_000L..60_000L).random())
                if (!sendKeys(context, client, myId, it.trivorId, openOk = false)) allSent = false
            }
        if (allSent) markAnnounced(context, current.id)
    }

    /** Abstand zur nächsten Anfrage: 1, 2, 4 … höchstens 60 Minuten, damit sie nicht das Postfach eines Abwesenden füllen. */
    internal fun keyRequestGap(unanswered: Int): Long = minOf(60_000L shl unanswered.coerceIn(0, 6), 60 * 60_000L)

    /** Schlüssel oder Ausweis eingetroffen: Die nächste Anfrage darf wieder sofort hinaus. */
    fun requestAnswered(contactId: String) = synchronized(lastKeyRequest) { lastKeyRequest.remove(RatchetStore.key(contactId)); Unit }

    /** Bittet den Kontakt um seine Schlüssel und seinen Zustellausweis. */
    suspend fun requestKeys(context: Context, client: SecureNetworkClient, myId: String, to: String) {
        if (introRunning(findContact(context, to))) return
        val now = System.currentTimeMillis()
        synchronized(lastKeyRequest) {
            val key = RatchetStore.key(to)
            val (at, count) = lastKeyRequest[key] ?: (0L to -1)
            if (count >= 0 && now - at in 0 until keyRequestGap(count)) return
            lastKeyRequest[key] = now to count + 1
        }
        try {
            val env = plainEnvelope(myId, to, "$KEYREQ]")
            client.sendMessage(env, address(context, env))
        } catch (_: Exception) {
        }
    }

    /** Der Kontakt wurde über seine Einladung angeschrieben und hat seinen Ausweis noch nicht geschickt. */
    private fun introRunning(contact: Contact?): Boolean = contact?.intro != null && (contact.isPending || contact.intro.accepted)

    /** Adresse des Empfängers beim Server. */
    fun address(context: Context, env: EncryptedMessageEnvelope): String =
        if (env.senderId.isBlank()) env.recipientId else if (env.longId.isNotEmpty()) env.longId else de.devteck.aeroxchat.network.WireId.of(findContact(context, env.recipientId), env.recipientId)

    private fun findContact(context: Context, id: String): Contact? =
        LocalStorageManager.getContacts(context).firstOrNull { it.trivorId.trim().equals(id.trim(), ignoreCase = true) }

    fun hasSession(context: Context, contact: Contact): Boolean =
        contact.publicKeyBase64.isNotBlank() &&
            RatchetStore.of(context, contact.trivorId, contact.publicKeyBase64).hasSession(RatchetStore.key(contact.trivorId))

    /** Kontakt gelöscht: Beim nächsten Kennenlernen darf sofort wieder ein Startpaket hinaus. */
    internal fun forgetBundle(key: String) = synchronized(lastBundleSent) {
        lastBundleSent.remove(key)
        lastBundleTry.remove(key)
        Unit
    }

    /** Schickt dem Kontakt ein Startpaket, höchstens einmal je [gapMs]. Danach kann er mit AX5 antworten. */
    suspend fun sendBundle(context: Context, client: SecureNetworkClient, myId: String, contactId: String, gapMs: Long) {
        val contact = findContact(context, contactId) ?: return
        if (contact.isPending || contact.removedByPeer || contact.publicKeyBase64.isBlank()) return
        val id = RatchetStore.key(contactId)
        val now = System.currentTimeMillis()
        synchronized(lastBundleSent) {
            if (now - (lastBundleSent[id] ?: 0L) < gapMs || now - (lastBundleTry[id] ?: 0L) < BUNDLE_RETRY_MS) return
            lastBundleTry[id] = now
        }
        try {
            val bundle = synchronized(Vault.gate) { RatchetStore.of(context, id, contact.publicKeyBase64).createBundle(id) }
            val text = "$BUNDLE${Base64.getEncoder().encodeToString(bundle)}]"
            val env = plainEnvelope(myId, contact.trivorId, text).copy(msgType = de.devteck.aeroxchat.util.Delivery.MSG_TYPE)
            val sealed = sealWithPreKey(context, client, env, contact) ?: return
            if (deliver(context, client, sealed, openOk = true)) synchronized(lastBundleSent) { lastBundleSent[id] = now }
        } catch (_: Exception) {
        }
    }

    /** Übernimmt das Startpaket eines Kontakts. Ab dann gehen Nachrichten an ihn im Format AX5. */
    fun acceptBundle(context: Context, contact: Contact, text: String): Boolean {
        val ok = try {
            val bundle = Base64.getDecoder().decode(text.removePrefix(BUNDLE).removeSuffix("]"))
            val id = RatchetStore.key(contact.trivorId)
            synchronized(Vault.gate) { RatchetStore.of(context, id, contact.publicKeyBase64).acceptBundle(id, bundle) }
            true
        } catch (e: VaultLockedException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (ok && !contact.readsV5) LocalStorageManager.setReadsV5(context, contact.trivorId)
        return ok
    }

    /**
     * Letzter Schritt direkt vor dem Senden: verpackt den Inhaltsschlüssel mit einem neuen Schlüssel der Sitzung und steckt
     * alles in eine Hülle ohne lesbare Absenderangabe, sobald der Kontakt das kann.
     * null: gerade keine Sitzung oder kein gültiger Ausweis, später erneut versuchen.
     */
    suspend fun wire(context: Context, client: SecureNetworkClient, env: EncryptedMessageEnvelope): EncryptedMessageEnvelope? {
        val payload = env.encryptedPayloadBase64
        val packed = Ratchet.isPacked(payload)
        // Fertige Hüllen und die offene Kontaktaufnahme bleiben, wie sie sind.
        if (!packed && (!MessageCrypto.isSealed(payload) || SealedEnvelope.isSealed(payload))) return env
        val contact = findContact(context, env.recipientId) ?: return if (packed) null else env
        var route = Passes.route(contact)
        if (route == Passes.Route.WAIT) {
            if (env.pass != Passes.OPEN_OK) {
                requestKeys(context, client, env.senderId, env.recipientId)
                return null
            }
            if (introRunning(contact)) return null
            route = Passes.Route.OPEN
        }
        if (!packed) return if (route == Passes.Route.SEALED) Passes.wrap(contact, env, payload) else env
        val id = RatchetStore.key(contact.trivorId)
        try {
            // Nicht, während eine empfangene Nachricht verarbeitet wird: Beides ändert denselben Schlüsselstand.
            return synchronized(Vault.gate) {
                val content = Ratchet.unpack(payload)
                val head = RatchetStore.of(context, id, contact.publicKeyBase64).sealHead(id, content)
                if (route == Passes.Route.SEALED) Passes.wrap(contact, env, Ratchet.PREFIX + head, content.bodyB64)
                else env.copy(encryptedPayloadBase64 = Ratchet.PREFIX + head + content.bodyB64)
            }
        } catch (_: Ratchet.NeedBundle) {
        } catch (_: Exception) {
            return null
        }
        sendBundle(context, client, env.senderId, contact.trivorId, GAP_BROKEN)
        return null
    }

    /**
     * Bereitet einen ausgehenden Umschlag vor. Gibt den vorbereiteten Umschlag zurück oder null,
     * wenn die Schlüssel des Empfängers noch fehlen (dann wird ein Schlüsselaustausch angestoßen).
     * Vor dem Senden muss er noch durch [wire].
     */
    suspend fun prepareOutgoing(context: Context, client: SecureNetworkClient, env: EncryptedMessageEnvelope): EncryptedMessageEnvelope? {
        if (MessageCrypto.isSealed(env.encryptedPayloadBase64) || Ratchet.isPacked(env.encryptedPayloadBase64)) return env
        val kind = kindOfPlainPayload(env.encryptedPayloadBase64)
        // Anfrage, Bestätigung, Ablehnung und Abbruch gehen unverschlüsselt: Die Gegenseite kennt unsere Schlüssel noch nicht.
        if (kind != Kind.OTHER) return env
        val contact = findContact(context, env.recipientId)
        if (contact != null) {
            val ready = try { hasSession(context, contact) } catch (_: Exception) { return null }
            if (ready) return try {
                val out = env.copy(msgType = PaddedBody.outerType(env.msgType), durationMs = 0L)
                val plain = PaddedBody.encode(PaddedBody.Body(env.encryptedPayloadBase64, env.msgType, env.durationMs, env.sentAt))
                val aad = MessageCrypto.aad(out.senderId, out.recipientId, out.messageId, out.msgType)
                val content = RatchetStore.of(context, contact.trivorId, contact.publicKeyBase64).content(plain, aad)
                out.copy(encryptedPayloadBase64 = content.pack())
            } catch (_: Exception) {
                null
            }
            if (contact.readsV5) {
                sendBundle(context, client, env.senderId, contact.trivorId, if (contact.ratchet) GAP_BROKEN else GAP_FIRST)
                if (contact.ratchet) return null
            }
        }
        return sealWithPreKey(context, client, env, contact)
    }

    /** Ältere Formate AX3 und AX4: für Kontakte ohne AX5 und für Startpakete. */
    private suspend fun sealWithPreKey(context: Context, client: SecureNetworkClient, env: EncryptedMessageEnvelope, contact: Contact?): EncryptedMessageEnvelope? {
        val hasPreKey = contact != null && contact.preKeyId > 0L
        // Abgelaufener Schlüssel: nicht ins Leere senden, sondern erst den neuen holen. Nie auf den alten festen Schlüssel zurückfallen.
        val usable = hasPreKey && PreKeys.isUsable(contact!!.preKeyId, System.currentTimeMillis())
        val legacyKey = if (hasPreKey) "" else contact?.encPublicKeyBase64.orEmpty()
        if (!usable && legacyKey.isBlank()) {
            requestKeys(context, client, env.senderId, env.recipientId)
            return null
        }
        return try {
            val identity = CryptoManager.getOrCreateKeyPair(context)
            // Kann der Kontakt AX4 lesen, stehen Art und Dauer nur noch im verschlüsselten, aufgefüllten Inhalt.
            val padded = usable && contact!!.readsV4
            val out = if (padded) env.copy(msgType = PaddedBody.outerType(env.msgType), durationMs = 0L) else env
            val plain = if (padded) PaddedBody.encode(PaddedBody.Body(env.encryptedPayloadBase64, env.msgType, env.durationMs, env.sentAt))
                        else env.encryptedPayloadBase64.toByteArray(Charsets.UTF_8)
            val aad = MessageCrypto.aad(out.senderId, out.recipientId, out.messageId, out.msgType)
            val blob = if (usable) {
                val own = preKeyRing(context).current!!
                MessageCrypto.sealV3(
                    plain = plain,
                    aad = aad,
                    recipientKeyId = contact!!.preKeyId,
                    recipientKey = MessageCrypto.publicKeyFromX509(contact.preKeyBase64),
                    senderKeyId = own.id,
                    senderKey = MessageCrypto.publicKeyFromX509(own.publicB64),
                    signingKey = identity.private,
                    padded = padded
                )
            } else {
                // Übergang: Der Kontakt hat noch nie einen rotierenden Schlüssel geschickt (ältere App-Version).
                MessageCrypto.seal(plain, aad, MessageCrypto.publicKeyFromX509(legacyKey), identity.private)
            }
            out.copy(encryptedPayloadBase64 = blob)
        } catch (_: Exception) {
            null
        }
    }

    sealed class Incoming {
        /** [commit] erst aufrufen, wenn die Nachricht gespeichert ist (siehe [Ratchet]). */
        class Ok(val env: EncryptedMessageEnvelope, val commit: () -> Unit = {}) : Incoming()
        /** [retry]: Ein erneut gesendetes Exemplar derselben Nachricht kann später lesbar sein. */
        class Drop(val notice: String?, val retry: Boolean = false) : Incoming()
        object Handled : Incoming()
    }

    /** Entschlüsselt einen eingehenden Umschlag oder entscheidet, ihn zu verwerfen. */
    fun openIncoming(
        context: Context,
        env: EncryptedMessageEnvelope,
        contact: Contact?,
        onNeedKeys: () -> Unit,
        onNeedBundle: (gapMs: Long) -> Unit,
        onKeysRequested: () -> Unit
    ): Incoming {
        val payload = env.encryptedPayloadBase64
        // Ohne Absenderangabe hat der Server nicht geprüft, von wem die Nachricht kommt. Es zählt nur, was die innere
        // Nachricht selbst beweist. Auf alles andere antwortet die App nicht einmal.
        if (env.anonymous) {
            if (contact == null || contact.isPending || contact.removedByPeer || contact.publicKeyBase64.isBlank()) return Incoming.Drop(null)
            if (env.sealedHead.isNotEmpty()) return openRatchet(context, env, contact, onNeedBundle)
            if (!MessageCrypto.isSealed(payload)) {
                if (kindOfPlainPayload(payload) != Kind.KEYS) return Incoming.Drop(null)
                handleKeys(context, env, contact) // mit der Aerox-Identität unterschrieben
                return Incoming.Handled
            }
        }
        if (MessageCrypto.isSealed(payload)) {
            val idPub = contact?.publicKeyBase64.orEmpty()
            if (contact == null || idPub.isBlank()) {
                // Von Unbekannten nimmt die App keine Schlüssel an, also auch nicht danach fragen.
                if (contact != null && !contact.removedByPeer) onNeedKeys()
                return Incoming.Drop("Eine verschlüsselte Nachricht konnte nicht gelesen werden, weil die Schlüssel noch fehlen. Bitte bitte deinen Kontakt, sie nochmal zu senden.", retry = true)
            }
            if (payload.startsWith(Ratchet.PREFIX)) return openRatchet(context, env, contact, onNeedBundle)
            return try {
                val aad = MessageCrypto.aad(env.senderId, env.recipientId, env.messageId, env.msgType)
                val senderKey = MessageCrypto.publicKeyFromX509(idPub)
                val plain = if (MessageCrypto.isRotating(payload)) {
                    val ring = preKeyRing(context)
                    val opened = MessageCrypto.openV3(
                        blob = payload,
                        aad = aad,
                        privateKeyFor = { id -> ring.find(id)?.let { MessageCrypto.privateKeyFromPkcs8(it.privateB64) } },
                        senderSigningKey = senderKey
                    )
                    if (opened.senderKeyId > contact.preKeyId) {
                        LocalStorageManager.setContactPreKey(context, contact.trivorId, idPub, opened.senderKeyB64, opened.senderKeyId)
                    }
                    if (payload.startsWith(MessageCrypto.PREFIX_V4)) {
                        val body = PaddedBody.decode(opened.plain)
                        // Wer AX4 schickt, kann es auch lesen.
                        if (!contact.readsV4) LocalStorageManager.setReadsV4(context, contact.trivorId)
                        return Incoming.Ok(env.copy(encryptedPayloadBase64 = body.payloadB64, msgType = body.msgType, durationMs = body.durationMs, sentAt = body.sentAt))
                    }
                    opened.plain
                } else {
                    val legacy = legacyKeyPair(context) ?: throw MessageCrypto.DecryptException("alter Schlüssel gelöscht")
                    MessageCrypto.open(blob = payload, aad = aad, ownEncPrivateKey = legacy.private, senderSigningKey = senderKey)
                }
                Incoming.Ok(env.copy(encryptedPayloadBase64 = String(plain, Charsets.UTF_8)))
            } catch (e: Exception) {
                onNeedKeys()
                if (env.anonymous) Incoming.Drop(null, retry = true)
                else Incoming.Drop("Eine Nachricht konnte nicht entschlüsselt oder die Signatur nicht geprüft werden. Sie wurde verworfen.", retry = true)
            }
        }

        return when (kindOfPlainPayload(payload)) {
            Kind.REQUEST -> Incoming.Ok(env)
            Kind.KEYS -> { handleKeys(context, env, contact); Incoming.Handled }
            Kind.KEYREQ -> { if (contact != null && !contact.isPending && !contact.removedByPeer) onKeysRequested(); Incoming.Handled }
            Kind.CONFIRM, Kind.REJECT, Kind.CANCEL ->
                // Verborgen gestellte Anfragen werden nur verborgen beantwortet.
                if (introRunning(contact)) Incoming.Drop(null)
                else if (contact == null || contact.isPending || (contact.restartAsked && kindOfPlainPayload(payload) == Kind.CANCEL) || (contact.encPublicKeyBase64.isBlank() && contact.preKeyId == 0L)) Incoming.Ok(env)
                else Incoming.Drop("Eine unverschlüsselte Steuernachricht wurde verworfen.")
            Kind.OTHER ->
                Incoming.Drop(
                    if (contact != null) "Eine Nachricht von einer veralteten App-Version wurde verworfen. Dein Kontakt muss AeroxChat aktualisieren." else null
                )
        }
    }

    private fun openRatchet(context: Context, env: EncryptedMessageEnvelope, contact: Contact, onNeedBundle: (gapMs: Long) -> Unit): Incoming {
        val id = RatchetStore.key(contact.trivorId)
        return try {
            val aad = MessageCrypto.aad(env.senderId, env.recipientId, env.messageId, env.msgType)
            val opened = RatchetStore.of(context, id, contact.publicKeyBase64).let {
                if (env.sealedHead.isEmpty()) it.open(id, env.encryptedPayloadBase64, aad)
                else it.open(id, env.sealedHead, env.encryptedPayloadBase64, env.bodyAt, aad)
            }
            val body = PaddedBody.decode(opened.value)
            if (!contact.ratchet) LocalStorageManager.setReadsV5(context, contact.trivorId, running = true)
            Incoming.Ok(env.copy(encryptedPayloadBase64 = body.payloadB64, msgType = body.msgType, durationMs = body.durationMs, sentAt = body.sentAt), opened.commit)
        } catch (e: VaultLockedException) {
            throw e
        } catch (_: Ratchet.Duplicate) {
            Incoming.Drop(null)
        } catch (_: Ratchet.NeedBundle) {
            // Eigener Schlüsselstand fehlt: Der Kontakt bekommt ein Startpaket und sendet Offenes von selbst erneut.
            onNeedBundle(GAP_BROKEN)
            Incoming.Drop(null, retry = true)
        } catch (_: Exception) {
            onNeedBundle(GAP_UNREADABLE)
            // Ohne Absenderangabe kann ein anderer Kontakt den Namen nur vorgetäuscht haben: keinen Hinweis in diesen Chat.
            if (env.anonymous) Incoming.Drop(null, retry = true)
            else Incoming.Drop("Eine Nachricht war nicht lesbar oder wurde verändert. Sie wurde verworfen und wird automatisch neu angefordert.", retry = true)
        }
    }

    /** Schlüssel aus einer unterschriebenen Kontaktnachricht (siehe [ContactNote]) übernehmen. */
    fun applyKeys(context: Context, contactId: String, text: String) {
        if (text.startsWith(KEYS3)) handleKeys(context, plainEnvelope(contactId, "", text), findContact(context, contactId))
    }

    /** Prüft und speichert die Schlüssel eines Kontakts. Schlüssel werden nie still ersetzt. */
    private fun handleKeys(context: Context, env: EncryptedMessageEnvelope, contact: Contact?) {
        if (contact == null) return
        try {
            val text = String(Base64.getDecoder().decode(env.encryptedPayloadBase64), Charsets.UTF_8)
            val rotating = text.startsWith(KEYS3)
            val parts = text.removePrefix(if (rotating) KEYS3 else KEYS).removeSuffix("]").split(":")
            if (parts.size != if (rotating) 4 else 3) return
            val idPubB64 = parts[0]
            val encPubB64 = parts[1]
            val sig = parts.last()
            val idBytes = Base64.getDecoder().decode(idPubB64)
            // Die Aerox-ID muss zum Identitätsschlüssel passen, sonst kann sich jemand als anderer ausgeben.
            if (!AeroxId.fromPublicKeyBytes(idBytes).equals(env.senderId, ignoreCase = true)) return
            val idKey = MessageCrypto.publicKeyFromX509(idPubB64)
            val keyId = if (rotating) parts[2].toLong() else 0L
            val valid = if (rotating) MessageCrypto.verifyPreKey(env.senderId, keyId, encPubB64, sig, idKey)
                        else MessageCrypto.verifyKeyBinding(env.senderId, encPubB64, sig, idKey)
            if (!valid) return
            if (!AeroxId.fits(contact.fullId, idPubB64)) {
                // Die App fragt weiter nach dem richtigen Schlüssel. Die Warnung steht trotzdem nur einmal im Chat.
                if (LocalStorageManager.getChatMessages(context, contact.trivorId).none { it.text == WRONG_KEY }) notice(context, contact.trivorId, WRONG_KEY)
                return
            }
            // Fehlt noch sein Ausweis, ist die Anfrage erst halb beantwortet.
            if (Passes.route(contact) != Passes.Route.WAIT) requestAnswered(contact.trivorId)
            MessageCrypto.publicKeyFromX509(encPubB64) // muss ein gültiger Schlüssel sein

            if (contact.publicKeyBase64.isNotBlank() && contact.publicKeyBase64 != idPubB64) {
                notice(context, contact.trivorId, "Der Schlüssel dieses Kontakts hat sich geändert. Er wurde nicht übernommen. Prüfe die Aerox-ID über einen anderen Weg.")
                return
            }
            if (rotating) LocalStorageManager.setContactPreKey(context, contact.trivorId, idPubB64, encPubB64, keyId)
            else LocalStorageManager.setContactKeys(context, contact.trivorId, idPubB64, encPubB64)
        } catch (_: Exception) {
        }
    }

    private const val WRONG_KEY = "Achtung: Der Schlüssel, der für diesen Kontakt ankam, gehört nicht zu der langen Aerox-ID, die du eingegeben hast. " +
        "Er wurde nicht übernommen. Möglich ist, dass sich jemand als dein Kontakt ausgibt. Klärt das persönlich, bevor ihr weiterschreibt."

    /** Warnhinweis im Chat, höchstens einmal pro Minute und Kontakt. */
    fun notice(context: Context, contactId: String, text: String) {
        val now = System.currentTimeMillis()
        synchronized(lastNotice) {
            if (now - (lastNotice[contactId + text] ?: 0L) < 60_000L) return
            lastNotice[contactId + text] = now
        }
        LocalStorageManager.saveChatMessage(
            context, contactId,
            de.devteck.aeroxchat.model.ChatMessage(
                id = "e2ee_" + java.util.UUID.randomUUID(),
                senderId = contactId,
                recipientId = "",
                text = text,
                msgType = "system",
                timestamp = now,
                isFromMe = false
            )
        )
    }
}
