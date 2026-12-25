package de.devteck.aeroxchat.crypto

import org.json.JSONObject
import java.security.interfaces.ECPublicKey
import java.util.Base64

/**
 * Inhalt des eigenen QR-Codes: Aerox-ID und vollständiger Identitätsschlüssel.
 *
 * Die Aerox-ID allein ist nur 48 Bit lang. Mit viel Rechenleistung lässt sich ein zweiter Schlüssel mit derselben ID
 * finden. Deshalb steht der ganze Schlüssel im Code: Wer ihn scannt, akzeptiert danach nur noch genau diesen.
 *
 * Dazu kommt ab 2.2.0 die [Invitation] ("i"). Ältere App-Versionen lesen den Code trotzdem und überspringen sie.
 * Ab 2.5.0 steht auch der Name darin, soweit er ohne größere Kästchenzahl passt. Den ganzen schickt die App beim Annehmen.
 *
 * Das Format {"id":...,"key":...} lesen auch ältere App-Versionen. Reine Funktionen, per Unit-Test geprüft.
 */
object ContactQr {
    private val ID = Regex("AER-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}")

    sealed class Result {
        /** ID und dazu passender Schlüssel. [invite]: Einladung in Kurzform, leer bei älteren Codes oder wenn sie nicht stimmt. */
        data class Full(val id: String, val name: String, val keyB64: String, val invite: String = "") : Result()

        /** Nur die ID, der Schlüssel kommt später über den Server. [fullId]: lange Form, leer, wenn nur die kurze bekannt ist. */
        data class IdOnly(val id: String, val name: String, val fullId: String = "") : Result()

        /** Der Schlüssel im Code gehört nicht zur ID. */
        object KeyMismatch : Result()

        object Invalid : Result()
    }

    // Von Hand gebaut: JSONObject würde "/" im Schlüssel maskieren und den Code unnötig vergrößern.
    fun encode(id: String, keyB64: String, invite: String = "", name: String = ""): String {
        val base = "{\"id\":\"$id\",\"key\":\"$keyB64\"" + (if (invite.isEmpty()) "" else ",\"i\":\"$invite\"")
        val room = MAX_LENGTH - base.length - NAME_FIELD.length - 2
        val shown = StringBuilder()
        for (c in ContactNote.cleanName(name)) {
            // Nur ASCII im Code, siehe QrCodeGenerator.
            val next = if (c == '"' || c == '\\') "\\$c" else if (c in ' '..'~') "$c" else "\\u%04x".format(java.util.Locale.ROOT, c.code)
            // Hälften eines Emojis gehören zusammen.
            val need = if (c.isHighSurrogate()) next.length * 2 else next.length
            if (shown.length + need > room) break
            shown.append(next)
        }
        return base + (if (shown.isBlank()) "" else "$NAME_FIELD$shown\"") + "}"
    }

    private const val NAME_FIELD = ",\"name\":\""

    /** So viele Zeichen passen in einen Code mit 65 × 65 Kästchen (Version 12, Stufe L). Größere sind schwerer zu scannen. */
    internal const val MAX_LENGTH = 367

    fun parse(text: String): Result {
        val raw = text.trim()
        if (!raw.startsWith("{")) {
            val id = raw.uppercase()
            if (AeroxId.isFull(id)) return Result.IdOnly(AeroxId.short(id), "", id)
            return if (ID.matches(id)) Result.IdOnly(id, "") else Result.Invalid
        }
        val json = try { JSONObject(raw) } catch (_: Exception) { return Result.Invalid }
        val id = json.optString("id", "").trim().uppercase()
        val name = ContactNote.cleanName(json.optString("name", ""))
        val key = json.optString("key", "").trim()
        if (!ID.matches(id)) return Result.Invalid
        if (key.isEmpty()) return Result.IdOnly(id, name)
        return try {
            val der = Base64.getDecoder().decode(key)
            val pub = MessageCrypto.publicKeyFromX509(key) as ECPublicKey
            if (pub.params.curve.field.fieldSize != 256 || AeroxId.fromPublicKeyBytes(der) != id) Result.KeyMismatch
            else Base64.getEncoder().encodeToString(der).let { k ->
                val invite = json.optString("i", "")
                Result.Full(id, name, k, if (Invitation.parse(invite, id, k) != null) invite else "")
            }
        } catch (_: Exception) {
            Result.KeyMismatch
        }
    }

    /**
     * Vergleicht einen gescannten Kontakt-Code mit dem gespeicherten Schlüssel des Kontakts.
     * null: Der Text ist kein Kontakt-Code mit Schlüssel.
     */
    fun compare(contactId: String, knownKeyB64: String, text: String): SafetyNumber.QrResult? =
        when (val r = parse(text)) {
            is Result.Full ->
                if (r.id.equals(contactId.trim(), ignoreCase = true) && r.keyB64 == knownKeyB64) SafetyNumber.QrResult.MATCH
                else SafetyNumber.QrResult.MISMATCH
            Result.KeyMismatch -> SafetyNumber.QrResult.MISMATCH
            else -> null
        }
}
