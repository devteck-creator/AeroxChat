package de.devteck.aeroxchat.crypto

import org.json.JSONArray
import org.json.JSONObject
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

/**
 * Zustellausweis: Damit dürfen Kontakte Nachrichten ohne Absenderangabe schicken (siehe docs/sealed-sender.md).
 *
 * Alle Kontakte bekommen denselben Ausweis, sonst könnte der Server sie daran unterscheiden. Dazu gehören ein
 * Umschlagschlüssel und ein Geheimwert für [SealedEnvelope]. Die Nummer ist der Ausstellzeitpunkt.
 *
 * Alle [ROTATE_MS] entsteht ein neuer, benutzen darf man ihn [VALID_MS] lang. Den privaten Schlüssel löscht die App nach
 * [RETAIN_MS]: Gültigkeit plus 7 Tage Warteschlange auf dem Server plus Reserve.
 *
 * Reine Funktionen ohne Android, per Unit-Test geprüft.
 */
object DeliveryPass {
    private const val DAY = 24L * 60 * 60 * 1000
    const val ROTATE_MS = 14 * DAY
    const val VALID_MS = 45 * DAY
    const val RETAIN_MS = 53 * DAY
    private const val CLOCK_MS = 10 * 60_000L

    /** Nach dem Entfernen eines Kontakts gelten alte Ausweise noch so lange, damit die übrigen den neuen in Ruhe bekommen. */
    const val GRACE_MS = 60 * 60_000L

    const val PREFIX = "[TRIVOR_PASS:"
    const val OK_PREFIX = "[TRIVOR_PASS_OK:"

    data class Own(val id: Long, val publicB64: String, val privateB64: String, val secretB64: String, val sigB64: String)

    /** [revokedBefore]: Ältere Ausweise sind gesperrt, seit [revokedAt]. */
    data class Ring(val passes: List<Own> = emptyList(), val revokedBefore: Long = 0L, val revokedAt: Long = 0L) {
        val current: Own? get() = passes.lastOrNull()
        fun find(id: Long): Own? = passes.firstOrNull { it.id == id }
    }

    /** Ausweis eines Kontakts. */
    data class Peer(val id: Long, val sigB64: String, val publicB64: String, val secretB64: String)

    fun signedBytes(aeroxId: String, id: Long): ByteArray = "AEROX-PASS-v1\n$aeroxId\n$id".toByteArray(Charsets.UTF_8)

    fun create(aeroxId: String, id: Long, signingKey: PrivateKey): Own {
        val kp = MessageCrypto.generateEncryptionKeyPair()
        val secret = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(signingKey); update(signedBytes(aeroxId, id)); sign() }
        val b64 = Base64.getEncoder()
        return Own(id, b64.encodeToString(kp.public.encoded), b64.encodeToString(kp.private.encoded), b64.encodeToString(secret), b64.encodeToString(sig))
    }

    /** Wirft Altes weg und legt bei Bedarf einen neuen Ausweis an. */
    fun maintain(ring: Ring, now: Long, generate: (Long) -> Own): Ring {
        // In der Zukunft ausgestellt (Uhr wurde zurückgestellt): Der Server nimmt ihn nicht an.
        val passes = ring.passes.filter { now - it.id < RETAIN_MS && it.id <= now + CLOCK_MS }
        val newest = passes.lastOrNull()
        val next = if (newest == null || now - newest.id >= ROTATE_MS) passes + generate(now) else passes
        return ring.copy(passes = next)
    }

    /** Ein Kontakt wurde entfernt: neuer Ausweis für alle übrigen, der bisherige läuft ab. */
    fun revoke(ring: Ring, now: Long, generate: (Long) -> Own): Ring {
        val id = maxOf(now, (ring.current?.id ?: 0L) + 1)
        return Ring(ring.passes + generate(id), revokedBefore = id, revokedAt = now)
    }

    /** Was der Server als ältesten gültigen Ausweis kennen soll, 0 = keine Einschränkung. */
    fun minimum(ring: Ring, now: Long): Long =
        if (ring.revokedBefore > 0L && (now - ring.revokedAt >= GRACE_MS || now < ring.revokedAt)) ring.revokedBefore else 0L

    fun isUsable(id: Long, now: Long): Boolean = id > 0L && now < id + VALID_MS

    /** Kopfzeile für den Server. [ownerPubB64]: Aerox-Schlüssel des Empfängers. */
    fun header(ownerPubB64: String, id: Long, sigB64: String): String = "1.$ownerPubB64.$id.$sigB64"

    // ---- Mitteilungen von App zu App (immer im Format AX5) --------------------------------------------------

    fun text(p: Own): String = "$PREFIX${p.id}:${p.sigB64}:${p.publicB64}:${p.secretB64}]"

    /** Prüft den Ausweis eines Kontakts. null: ungültig. */
    fun parse(text: String, contactId: String, contactKey: PublicKey): Peer? = try {
        require(text.startsWith(PREFIX) && text.endsWith("]"))
        val parts = text.substring(PREFIX.length, text.length - 1).split(":")
        require(parts.size == 4)
        val id = parts[0].toLong()
        require(id > 0L)
        MessageCrypto.publicKeyFromX509(parts[2])
        require(Base64.getDecoder().decode(parts[3]).size == 32)
        val ok = Signature.getInstance("SHA256withECDSA").run {
            initVerify(contactKey); update(signedBytes(contactId.trim().uppercase(), id)); verify(Base64.getDecoder().decode(parts[1]))
        }
        if (ok) Peer(id, parts[1], parts[2], parts[3]) else null
    } catch (_: Exception) {
        null
    }

    fun okText(id: Long): String = "$OK_PREFIX$id]"

    fun parseOk(text: String): Long? =
        if (text.startsWith(OK_PREFIX) && text.endsWith("]")) text.substring(OK_PREFIX.length, text.length - 1).toLongOrNull() else null

    // ---- Verteilen ------------------------------------------------------------------------------------------

    /** Muss der Kontakt den Ausweis [currentId] (noch einmal) bekommen? */
    fun isDue(currentId: Long, ackedId: Long, sentId: Long, sentAt: Long, now: Long): Boolean =
        ackedId != currentId && (sentId != currentId || sentAt > now || now - sentAt >= DAY)

    // ---- Ablage ---------------------------------------------------------------------------------------------

    fun toJson(r: Ring): String = JSONObject()
        .put("passes", JSONArray().apply {
            r.passes.forEach { put(JSONObject().put("id", it.id).put("pub", it.publicB64).put("priv", it.privateB64).put("secret", it.secretB64).put("sig", it.sigB64)) }
        }).put("revokedBefore", r.revokedBefore).put("revokedAt", r.revokedAt).toString()

    fun fromJson(json: String): Ring {
        val o = JSONObject(json)
        val arr = o.getJSONArray("passes")
        return Ring(
            (0 until arr.length()).map { arr.getJSONObject(it).run { Own(getLong("id"), getString("pub"), getString("priv"), getString("secret"), getString("sig")) } },
            o.optLong("revokedBefore", 0L), o.optLong("revokedAt", 0L)
        )
    }
}
