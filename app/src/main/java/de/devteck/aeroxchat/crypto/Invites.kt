package de.devteck.aeroxchat.crypto

import android.content.Context
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * Verbindet [Invitation] mit dem Gerät: eigene Einladungen und schon beantwortete Anfragen.
 * Liegt wie die Ausweise außerhalb des Tresors, damit die App auch gesperrt eine Anfrage melden kann (siehe [Passes]).
 */
object Invites {
    private const val FILE = "trivor_invites.json"
    const val REJECTED = "rej"
    const val DONE = "ok"

    /** [answered]: "Aerox-ID|Zufallszahl" → Ergebnis und Zeitpunkt. Verhindert, dass alte Anfragen erneut eingespielt werden. */
    private data class State(val ring: DeliveryPass.Ring = DeliveryPass.Ring(), val answered: Map<String, Pair<String, Long>> = emptyMap())

    private var cached: State? = null

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun load(f: File): State {
        if (!f.exists()) { cached = null; return State() } // alles gelöscht: nichts aus dem Speicher weiterleben lassen
        return cached ?: try {
            val o = JSONObject(SecureFileStore.readText(f))
            val a = o.getJSONObject("answered")
            State(DeliveryPass.fromJson(o.getString("ring")), a.keys().asSequence().associateWith { k -> a.getJSONObject(k).run { getString("r") to getLong("at") } })
        } catch (_: Exception) {
            State()
        }
    }

    private fun save(f: File, s: State) {
        val a = JSONObject()
        s.answered.forEach { (k, v) -> a.put(k, JSONObject().put("r", v.first).put("at", v.second)) }
        SecureFileStore.writeText(f, JSONObject().put("ring", DeliveryPass.toJson(s.ring)).put("answered", a).toString())
        cached = s
    }

    private fun generator(): (Long) -> DeliveryPass.Own = { id ->
        val identity = CryptoManager.getKeyPair() ?: throw IllegalStateException("keine Identität")
        Invitation.create(CryptoManager.generateTrivorId(identity.public), id, identity.private)
    }

    @Synchronized
    fun ring(context: Context, now: Long = System.currentTimeMillis()): DeliveryPass.Ring {
        val f = file(context)
        val before = load(f)
        val after = Invitation.maintain(before.ring, now, generator())
        if (after != before.ring || !f.exists()) save(f, before.copy(ring = after)) else cached = before
        return after
    }

    /** Aktuelle eigene Einladung in Kurzform, leer wenn das gerade nicht geht. */
    fun current(context: Context): String = try {
        ring(context).current?.let { Invitation.encode(it) }.orEmpty()
    } catch (_: Exception) {
        ""
    }

    /** „Neuen QR-Code erstellen“. */
    @Synchronized
    fun revoke(context: Context, now: Long = System.currentTimeMillis()) {
        ring(context, now)
        val f = file(context)
        val s = load(f)
        save(f, s.copy(ring = Invitation.revoke(s.ring, now, generator())))
    }

    /** Für die Abfrage beim Server: älteste noch gültige Einladung, 0 = keine Einschränkung. */
    @Synchronized
    fun minimum(context: Context): Long = try { load(file(context)).ring.revokedBefore } catch (_: Exception) { 0L }

    private fun key(contactId: String, ref: Long) = "${contactId.trim().uppercase()}|$ref"

    @Synchronized
    fun answer(context: Context, contactId: String, ref: Long): String? = load(file(context)).answered[key(contactId, ref)]?.first

    @Synchronized
    fun setAnswer(context: Context, contactId: String, ref: Long, result: String, now: Long = System.currentTimeMillis()) {
        if (ref <= 0L) return
        val f = file(context)
        val s = load(f)
        // Älteres kann nicht mehr eintreffen: Der Schlüssel zum Öffnen ist dann gelöscht.
        val kept = s.answered.filterValues { now - it.second < Invitation.RETAIN_MS }
        save(f, s.copy(answered = kept + (key(contactId, ref) to (result to now))))
    }

    /** Öffnet eine Hülle, die an eine eigene Einladung geht. Darin ist nur eine [ContactNote] erlaubt. */
    @Synchronized
    fun unwrap(context: Context, env: EncryptedMessageEnvelope): EncryptedMessageEnvelope? = try {
        val ring = load(file(context)).ring
        val opened = SealedEnvelope.open(env.encryptedPayloadBase64, env.recipientId) { id ->
            ring.find(id)?.let {
                SealedEnvelope.Own(MessageCrypto.publicKeyFromX509(it.publicB64), MessageCrypto.privateKeyFromPkcs8(it.privateB64), Base64.getDecoder().decode(it.secretB64))
            }
        }
        val inner = opened.inner
        if (opened.bodyAt >= 0 || !ContactNote.isNote(inner.payload)) null
        else env.copy(
            messageId = inner.messageId, senderId = inner.senderId, msgType = "text", durationMs = 0L,
            encryptedPayloadBase64 = inner.payload, anonymous = true, viaInvite = true, sealedHead = "", bodyAt = 0
        )
    } catch (_: Exception) {
        null
    }
}
