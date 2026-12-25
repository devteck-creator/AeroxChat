package de.devteck.aeroxchat.crypto

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/**
 * „Einladung teilen“: derselbe Inhalt wie im QR-Code ([ContactQr]) als Text für andere Messenger.
 *
 * Nur Buchstaben und Ziffern (Base32), damit unterwegs nichts als Link oder Formatierung gedeutet wird. Die Länge steht fest:
 * Umbrüche und Text davor oder danach stören nicht, ein fehlendes oder verändertes Stück fällt durch die Prüfsumme auf.
 * Die Aerox-ID steht nicht darin, sie ergibt sich aus dem Schlüssel.
 *
 * Inhalt: Identitätsschlüssel(33) | Nummer(6) | Signatur, Umschlagschlüssel, Geheimwert(113) | Prüfsumme(4)
 *
 * Reine Funktionen, per Unit-Test geprüft.
 */
object InviteText {
    const val PREFIX = "AEROX1"

    /** Mehr Text liest die App nicht ein. */
    const val MAX_INPUT = 20_000

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val INVITE = 64 + 33 + 16
    private const val PLAIN = 33 + 6 + INVITE
    private const val SUM = 4
    private const val CHARS = ((PLAIN + SUM) * 8 + 4) / 5

    sealed class Result {
        data class Found(val contact: ContactQr.Result) : Result()

        /** Eine Einladung, aber unvollständig oder verändert. */
        object Damaged : Result()

        /** Eine lange Aerox-ID mit Tippfehler oder fehlendem Teil. */
        object BadId : Result()

        object None : Result()
    }

    /** [invite]: Kurzform aus [Invitation.encode]. */
    fun encode(keyB64: String, invite: String): String {
        val body = Base64.getDecoder().decode(invite.substringAfter('.'))
        require(body.size == INVITE)
        val number = ByteBuffer.allocate(8).putLong(invite.substringBefore('.').toLong(36)).array()
        require(number[0].toInt() == 0 && number[1].toInt() == 0)
        val plain = Invitation.compress(MessageCrypto.publicKeyFromX509(keyB64)) + number.copyOfRange(2, 8) + body
        return PREFIX + base32(plain + checksum(plain))
    }

    /** Die Nachricht, die verschickt wird. */
    fun message(code: String): String =
        "Füge mich in AeroxChat hinzu (ab Version 2.3.0): Kopiere diese ganze Nachricht, tippe in AeroxChat auf „Kontakt“ und dann auf „Einladung einfügen“.\n\n$code"

    /** Sucht in eingefügtem oder geteiltem Text nach Einladung, QR-Inhalt oder Aerox-ID, in dieser Reihenfolge. */
    fun read(text: String): Result {
        val raw = text.take(MAX_INPUT).trim()
        var damaged = false
        var at = raw.indexOf(PREFIX, ignoreCase = true)
        while (at >= 0) {
            decode(raw, at + PREFIX.length)?.let { return Result.Found(it) }
            damaged = true
            at = raw.indexOf(PREFIX, at + 1, ignoreCase = true)
        }
        // Nicht auf die ID ausweichen: Sonst würde aus einer verborgenen Anfrage unbemerkt eine offene.
        if (damaged) return Result.Damaged
        if (raw.startsWith("{")) return ContactQr.parse(raw).let { if (it == ContactQr.Result.Invalid) Result.Damaged else Result.Found(it) }
        val found = ID.find(raw) ?: return Result.None
        val groups = GROUP.findAll(found.groupValues[1]).map { it.value.uppercase() }.toList()
        if (groups.size >= FULL_GROUPS) {
            val id = groups.take(FULL_GROUPS).joinToString("-", "AER-")
            return if (AeroxId.isFull(id)) Result.Found(ContactQr.Result.IdOnly(AeroxId.short(id), "", id)) else Result.BadId
        }
        // Nie von einer unvollständigen langen auf die kurze ID ausweichen: Dann fehlte die Prüfung des Schlüssels.
        if (groups.size > SHORT_GROUPS || CONTINUES.find(raw, found.range.last + 1)?.range?.first == found.range.last + 1) return Result.BadId
        return Result.Found(ContactQr.Result.IdOnly(groups.joinToString("-", "AER-"), ""))
    }

    private const val SHORT_GROUPS = 3
    private const val FULL_GROUPS = 8

    /** Obergrenze, damit ein absichtlich überlanger Text die Suche nicht zum Absturz bringt. */
    private const val MAX_GROUPS = 9

    /** Auch mit anderen Strichen, Leerzeichen, Zeilenumbruch oder ganz ohne Trennung, wie Menschen sie abtippen. */
    private const val BREAK = "(?:\\s{0,2}[-–—]\\s{0,2}|\\s{1,2})?"
    private val GROUP = Regex("[0-9A-F]{4}", RegexOption.IGNORE_CASE)
    private val ID = Regex("(?<![A-Za-z0-9])AER((?:$BREAK[0-9A-F]{4}){$SHORT_GROUPS,$MAX_GROUPS})(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)

    /** Nach drei Gruppen geht es weiter: mit einem Strich oder mit vier Zeichen, die nach einer vertippten Gruppe aussehen. */
    private val CONTINUES = Regex("\\s{0,2}[-–—]\\s{0,2}[A-Za-z0-9]|\\s{1,2}(?=[A-Za-z]{0,3}[0-9])[A-Za-z0-9]{4}(?![A-Za-z0-9])")

    private fun decode(text: String, from: Int): ContactQr.Result.Full? = try {
        val chars = StringBuilder(CHARS)
        var i = from
        while (i < text.length && chars.length < CHARS) {
            val c = text[i++].uppercaseChar()
            if (c in ALPHABET) chars.append(c)
            // Umbrüche, unsichtbare Trennzeichen und die Zitatzeichen mancher E-Mail-Programme überspringen.
            else require(c.isWhitespace() || c == '>' || c == '\u00AD' || c in '\u200B'..'\u200F' || c == '\u2060' || c == '\uFEFF')
        }
        require(chars.length == CHARS)
        val all = unbase32(chars)
        val plain = all.copyOf(PLAIN)
        require(checksum(plain).contentEquals(all.copyOfRange(PLAIN, PLAIN + SUM)))
        val der = Invitation.decompress(plain.copyOf(33)).encoded
        val key = Base64.getEncoder().encodeToString(der)
        val id = AeroxId.fromPublicKeyBytes(der)
        val number = ByteBuffer.wrap(byteArrayOf(0, 0) + plain.copyOfRange(33, 39)).long
        val invite = number.toString(36) + "." + Base64.getEncoder().withoutPadding().encodeToString(plain.copyOfRange(39, PLAIN))
        require(Invitation.parse(invite, id, key) != null)
        ContactQr.Result.Full(id, "", key, invite)
    } catch (_: Exception) {
        null
    }

    private fun checksum(plain: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(PREFIX.toByteArray(Charsets.US_ASCII) + plain).copyOf(SUM)

    private fun base32(data: ByteArray): String {
        val out = StringBuilder(CHARS)
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(ALPHABET[(buffer shr bits) and 31])
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    private fun unbase32(text: CharSequence): ByteArray {
        val out = ByteArray(text.length * 5 / 8)
        var buffer = 0
        var bits = 0
        var n = 0
        for (c in text) {
            buffer = (buffer shl 5) or ALPHABET.indexOf(c)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out[n++] = (buffer shr bits).toByte()
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        require(buffer == 0)
        return out
    }
}
