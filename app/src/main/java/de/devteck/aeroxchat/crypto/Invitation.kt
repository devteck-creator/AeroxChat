package de.devteck.aeroxchat.crypto

import java.math.BigInteger
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64

/**
 * Einladung im eigenen QR-Code (siehe docs/sealed-sender.md): Wer sie hat, darf eine Kontaktanfrage ohne lesbare
 * Absenderangabe schicken, aber keine Nachrichten. Dazu gehören wie beim [DeliveryPass] ein Umschlagschlüssel und ein Geheimwert.
 *
 * Alle [ROTATE_MS] entsteht eine neue. Sie gilt [VALID_MS] lang, den privaten Schlüssel löscht die App nach [RETAIN_MS]
 * (Gültigkeit, 7 Tage Warteschlange auf dem Server, Reserve). „Neuen QR-Code erstellen“ macht alle bisherigen sofort ungültig.
 *
 * Reine Funktionen, per Unit-Test geprüft.
 */
object Invitation {
    private const val DAY = 24L * 60 * 60 * 1000
    const val ROTATE_MS = 7 * DAY
    const val VALID_MS = 30 * DAY
    const val RETAIN_MS = 38 * DAY
    private const val CLOCK_MS = 10 * 60_000L
    private const val SECRET = 16

    /** Einladung eines anderen. */
    data class Peer(val id: Long, val sigB64: String, val key: PublicKey, val secret: ByteArray) {
        fun header(ownerPubB64: String): String = "2.$ownerPubB64.$id.$sigB64"
    }

    fun signedBytes(aeroxId: String, id: Long): ByteArray = "AEROX-INVITE-v1\n$aeroxId\n$id".toByteArray(Charsets.UTF_8)

    fun create(aeroxId: String, id: Long, signingKey: PrivateKey): DeliveryPass.Own {
        val kp = MessageCrypto.generateEncryptionKeyPair()
        val secret = ByteArray(SECRET).also { SecureRandom().nextBytes(it) }
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(signingKey); update(signedBytes(aeroxId, id)); sign() }
        val b64 = Base64.getEncoder()
        return DeliveryPass.Own(id, b64.encodeToString(kp.public.encoded), b64.encodeToString(kp.private.encoded), b64.encodeToString(secret), b64.encodeToString(sig))
    }

    /** Wirft Altes weg und legt bei Bedarf eine neue an. */
    fun maintain(ring: DeliveryPass.Ring, now: Long, generate: (Long) -> DeliveryPass.Own): DeliveryPass.Ring {
        val kept = ring.passes.filter { now - it.id < RETAIN_MS && (it.id <= now + CLOCK_MS || it.id == ring.revokedBefore) }
        val newest = kept.lastOrNull()
        return ring.copy(passes = if (newest == null || now - newest.id >= ROTATE_MS) kept + generate(maxOf(now, ring.revokedBefore)) else kept)
    }

    /** Neuer QR-Code: Die alten Schlüssel verschwinden sofort, damit ist auch jede schon abgeschickte Anfrage damit unlesbar. */
    fun revoke(ring: DeliveryPass.Ring, now: Long, generate: (Long) -> DeliveryPass.Own): DeliveryPass.Ring {
        val id = maxOf(now, (ring.current?.id ?: 0L) + 1)
        return DeliveryPass.Ring(listOf(generate(id)), revokedBefore = id, revokedAt = now)
    }

    fun isUsable(id: Long, now: Long): Boolean = id > 0L && now < id + VALID_MS

    // ---- Kurzform für den QR-Code: Jedes Zeichen zählt, sonst werden die Kästchen zu klein ---------------------

    private val enc = Base64.getEncoder().withoutPadding()

    /** Nummer (Basis 36) "." Signatur(64), Schlüssel(33) und Geheimwert(16) zusammen in Base64. */
    fun encode(own: DeliveryPass.Own): String {
        val d = Base64.getDecoder()
        val raw = rawSignature(d.decode(own.sigB64)) + compress(MessageCrypto.publicKeyFromX509(own.publicB64)) + d.decode(own.secretB64)
        return own.id.toString(36) + "." + enc.encodeToString(raw)
    }

    /** Prüft Aufbau und Unterschrift. null: ungültig. */
    fun parse(text: String, ownerId: String, ownerKeyB64: String): Peer? = try {
        val id = text.substringBefore('.').toLong(36)
        val raw = Base64.getDecoder().decode(text.substringAfter('.'))
        require(id > 0L && raw.size == 64 + 33 + SECRET)
        val sig = derSignature(raw.copyOfRange(0, 64))
        val ok = Signature.getInstance("SHA256withECDSA").run {
            initVerify(MessageCrypto.publicKeyFromX509(ownerKeyB64)); update(signedBytes(ownerId.trim().uppercase(), id)); verify(sig)
        }
        if (ok) Peer(id, Base64.getEncoder().encodeToString(sig), decompress(raw.copyOfRange(64, 97)), raw.copyOfRange(97, raw.size)) else null
    } catch (_: Exception) {
        null
    }

    internal fun rawSignature(der: ByteArray): ByteArray {
        require(der[0].toInt() == 0x30 && der[1] in 0..127)
        var at = 2
        fun number(): ByteArray {
            require(der[at].toInt() == 2)
            val n = der[at + 1].toInt()
            val v = BigInteger(1, der.copyOfRange(at + 2, at + 2 + n))
            at += 2 + n
            return fixed(v)
        }
        return number() + number()
    }

    internal fun derSignature(raw: ByteArray): ByteArray {
        fun number(from: Int) = BigInteger(1, raw.copyOfRange(from, from + 32)).toByteArray().let { byteArrayOf(2, it.size.toByte()) + it }
        val body = number(0) + number(32)
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    private fun fixed(v: BigInteger): ByteArray {
        val b = v.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        require(b.size <= 32)
        return ByteArray(32 - b.size) + b
    }

    internal fun compress(key: PublicKey): ByteArray {
        val p = MessageCrypto.encodePoint(key)
        return byteArrayOf((2 + (p[64].toInt() and 1)).toByte()) + p.copyOfRange(1, 33)
    }

    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    /** Rechnet y aus x zurück und prüft dabei, dass der Punkt auf der Kurve P-256 liegt. */
    internal fun decompress(b: ByteArray): PublicKey {
        require(b.size == 33 && (b[0].toInt() == 2 || b[0].toInt() == 3))
        val x = BigInteger(1, b.copyOfRange(1, 33))
        require(x < P)
        val right = x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(B).mod(P)
        val root = right.modPow(P.add(BigInteger.ONE).shiftRight(2), P)
        require(root.multiply(root).mod(P) == right)
        val y = if (root.testBit(0) == (b[0].toInt() == 3)) root else P.subtract(root)
        return MessageCrypto.decodePoint(byteArrayOf(4) + fixed(x) + fixed(y))
    }
}
