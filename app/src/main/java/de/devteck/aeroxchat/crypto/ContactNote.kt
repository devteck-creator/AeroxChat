package de.devteck.aeroxchat.crypto

import org.json.JSONObject
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64

/**
 * Nachrichten der Kontaktaufnahme: Anfrage, Annahme, Ablehnung, Abbruch. Sie stecken immer in einer Hülle ([SealedEnvelope]) für
 * die [Invitation] des Empfängers. Dort ist der Absender nicht bewiesen, deshalb unterschreibt ihn hier seine Aerox-Identität.
 *
 * Aufbau: "AXC1." + Base64(Signatur) + "." + JSON. Unterschrieben sind auch der Empfänger und die Zufallszahl [Note.ref] der Anfrage,
 * auf die sich alles Weitere bezieht. So lässt sich nichts umlenken oder für eine andere Anfrage wiederverwenden.
 *
 * Reine Funktionen, per Unit-Test geprüft.
 */
object ContactNote {
    const val PREFIX = "AXC1."

    /** Alle Hüllen der Kontaktaufnahme sind gleich groß: Der Server soll Annahme und Ablehnung nicht unterscheiden können. */
    const val PLAIN_SIZE = 8192
    private const val NAME_MAX = 40

    enum class Type { REQUEST, ACCEPT, REJECT, CANCEL }

    data class Note(
        val type: Type,
        val from: String,
        val keyB64: String,
        val ref: Long,
        /** Anfrage und Annahme: selbst gewählter, unbewiesener Name. */
        val name: String = "",
        /** Anfrage und Annahme: eigener Empfangsschlüssel ("[TRIVOR_KEYS3:...]"). */
        val keys: String = "",
        /** Anfrage: Startpaket für AX5. */
        val bundle: String = "",
        /** Anfrage: eigene Einladung in Kurzform, damit die Antwort ohne Absenderangabe zurückkommen kann. */
        val invite: String = "",
        /** Annahme: AX5-Nachricht mit dem Zustellausweis und ihre Nummer. */
        val messageId: String = "",
        val sealed: String = "",
        /** Anfrage: eigener Zustellausweis. Damit kann der Kontakt gleich nach dem Annehmen schreiben. */
        val pass: String = ""
    )

    fun isNote(payload: String): Boolean = payload.startsWith(PREFIX)

    private fun signedBytes(to: String, json: String) = "AEROX-CONTACT-v1\n${to.trim().uppercase()}\n$json".toByteArray(Charsets.UTF_8)

    fun encode(n: Note, to: String, signingKey: PrivateKey): String {
        val json = JSONObject().put("t", n.type.name).put("from", n.from).put("key", n.keyB64).put("ref", n.ref).apply {
            mapOf("name" to n.name, "keys" to n.keys, "bundle" to n.bundle, "inv" to n.invite, "mid" to n.messageId, "msg" to n.sealed, "pass" to n.pass)
                .forEach { (k, v) -> if (v.isNotEmpty()) put(k, v) }
        }.toString().replace("\\/", "/")
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(signingKey); update(signedBytes(to, json)); sign() }
        return PREFIX + Base64.getEncoder().encodeToString(sig) + "." + json
    }

    /** [claimedFrom]: Absender auf der Hülle. null: nicht von ihm oder nicht für [me] bestimmt. */
    fun open(text: String, me: String, claimedFrom: String): Note? = try {
        require(isNote(text))
        val dot = text.indexOf('.', PREFIX.length)
        val json = text.substring(dot + 1)
        val o = JSONObject(json)
        val key = o.getString("key")
        val from = o.getString("from")
        require(from == claimedFrom && AeroxId.fromPublicKeyBytes(Base64.getDecoder().decode(key)) == from)
        val ok = Signature.getInstance("SHA256withECDSA").run {
            initVerify(MessageCrypto.publicKeyFromX509(key)); update(signedBytes(me, json)); verify(Base64.getDecoder().decode(text.substring(PREFIX.length, dot)))
        }
        require(ok)
        val note = Note(
            Type.valueOf(o.getString("t")), from, key, o.getLong("ref"), cleanName(o.optString("name")),
            o.optString("keys"), o.optString("bundle"), o.optString("inv"), o.optString("mid"), o.optString("msg"), o.optString("pass")
        )
        require(note.ref > 0L)
        note
    } catch (_: Exception) {
        null
    }

    /** Der Name kommt von einem Unbekannten: keine Steuerzeichen, keine umgekehrte Schreibrichtung, begrenzte Länge. */
    fun cleanName(name: String): String =
        name.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it == '\u2028' || it == '\u2029' }.trim().take(NAME_MAX).trim()
}
