package de.devteck.aeroxchat.crypto

import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Format "AX6": Hülle um eine fertig verschlüsselte Nachricht. Absender, Nachrichtennummer, Art und der Kopf der inneren
 * Nachricht stehen nur noch verschlüsselt darin. Der Server sieht den Empfänger und die ungefähre Größe.
 *
 * Aufbau: "AX6." + Base64(Kopf) + "." + Inhalt
 *   Kopf:   Version(1) | Nummer des Umschlagschlüssels(8) | Einmalschlüssel(65) | IV(12) | Chiffretext
 *   Inhalt: der Inhalt einer AX5-Nachricht unverändert (er ist schon verschlüsselt und verrät nichts), sonst leer.
 *
 * Der Schlüssel entsteht aus ECDH mit dem Umschlagschlüssel des Empfängers (siehe [DeliveryPass]) und einem Geheimwert, den
 * nur seine Kontakte kennen. Wer den Server betreibt, kann den Absender damit auch dann nicht lesen, wenn ECDH einmal durch
 * Quantencomputer fällt.
 *
 * Die Hülle beweist nicht, von wem eine Nachricht stammt. Das tut nur die innere Nachricht.
 * Reine Funktionen, per Unit-Test geprüft.
 */
object SealedEnvelope {
    const val PREFIX = "AX6."
    private const val VERSION: Byte = 6
    private const val POINT = 65
    private const val IV = 12
    private const val HEAD = 1 + 8 + POINT + IV
    private const val MIN_PLAIN = 1024
    private val random = SecureRandom()

    /** [payload]: ganze innere Nachricht, oder nur ihr Kopf, wenn der Inhalt außerhalb steht. */
    data class Inner(
        val senderId: String, val messageId: String, val msgType: String, val payload: String,
        /** Ab 2.14.0, siehe [ArrivalProof.ask]. Ältere Versionen überlesen das Feld, von ihnen kommt es leer. */
        val ask: String = ""
    )

    /** [bodyAt]: ab hier steht der Inhalt im Text, -1: Es gibt keinen. */
    class Opened(val inner: Inner, val bodyAt: Int)

    fun isSealed(payload: String): Boolean = payload.startsWith(PREFIX)

    /** [minPlain]: Mindestgröße der verschlüsselten Kopfdaten. */
    fun seal(inner: Inner, bodyB64: String, recipientId: String, keyId: Long, key: PublicKey, secret: ByteArray, minPlain: Int = MIN_PLAIN): String {
        val fields = listOf(inner.senderId, inner.messageId, inner.msgType, inner.payload, inner.ask).map { it.toByteArray(Charsets.UTF_8) }
        val used = fields.sumOf { 4 + it.size }
        val plain = ByteBuffer.allocate(maxOf(minPlain, PaddedBody.paddedSize(used)))
        fields.forEach { plain.putInt(it.size).put(it) }

        val eph: KeyPair = MessageCrypto.generateEncryptionKeyPair()
        val ephPub = MessageCrypto.encodePoint(eph.public)
        val iv = ByteArray(IV).also { random.nextBytes(it) }
        val head = ByteBuffer.allocate(HEAD).put(VERSION).putLong(keyId).put(ephPub).put(iv).array()
        val k = derive(eph.private, key, ephPub, MessageCrypto.encodePoint(key), secret)
        val ct = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
            updateAAD(head)
            updateAAD(recipientId.uppercase().toByteArray(Charsets.UTF_8))
            doFinal(plain.array())
        }
        java.util.Arrays.fill(k, 0)
        val headB64 = Base64.getEncoder().encodeToString(head + ct)
        return StringBuilder(PREFIX.length + headB64.length + 1 + bodyB64.length)
            .append(PREFIX).append(headB64).append('.').append(bodyB64).toString()
    }

    /** Welcher Umschlagschlüssel benutzt wurde. */
    class Own(val publicKey: PublicKey, val privateKey: PrivateKey, val secret: ByteArray)

    /** Wirft [MessageCrypto.DecryptException] bei jedem Fehler. */
    fun open(text: String, recipientId: String, keyFor: (Long) -> Own?): Opened {
        try {
            require(isSealed(text))
            val dot = text.indexOf('.', PREFIX.length)
            require(dot > 0)
            val data = Base64.getDecoder().decode(text.substring(PREFIX.length, dot))
            require(data.size > HEAD + 16 && data[0] == VERSION)
            val head = data.copyOfRange(0, HEAD)
            val buf = ByteBuffer.wrap(head, 1, HEAD - 1)
            val own = keyFor(buf.getLong()) ?: throw MessageCrypto.DecryptException("Umschlagschlüssel nicht mehr vorhanden")
            val ephPub = ByteArray(POINT).also { buf.get(it) }
            val iv = ByteArray(IV).also { buf.get(it) }
            val k = derive(own.privateKey, MessageCrypto.decodePoint(ephPub), ephPub, MessageCrypto.encodePoint(own.publicKey), own.secret)
            val plain = ByteBuffer.wrap(Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
                updateAAD(head)
                updateAAD(recipientId.uppercase().toByteArray(Charsets.UTF_8))
                doFinal(data, HEAD, data.size - HEAD)
            })
            java.util.Arrays.fill(k, 0)
            fun field(): String {
                val n = plain.getInt()
                require(n in 0..plain.remaining())
                return String(ByteArray(n).also { plain.get(it) }, Charsets.UTF_8)
            }
            return Opened(Inner(field(), field(), field(), field(), if (plain.remaining() >= 4) field() else ""), if (dot + 1 < text.length) dot + 1 else -1)
        } catch (e: MessageCrypto.DecryptException) {
            throw e
        } catch (_: Exception) {
            throw MessageCrypto.DecryptException("Umschlag nicht lesbar")
        }
    }

    /**
     * Nummer auf der Hülle. Beim Neuversand gleich (der Server ersetzt dann seine wartende Kopie), aber ohne den Geheimwert
     * nicht mit der inneren Nummer in Verbindung zu bringen.
     */
    fun outerId(senderId: String, messageId: String, secret: ByteArray): String =
        MessageCrypto.hmac(secret, "AX6-ID|${senderId.uppercase()}|$messageId".toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it) }

    private fun derive(priv: PrivateKey, pub: PublicKey, ephPub: ByteArray, ownerPub: ByteArray, secret: ByteArray): ByteArray {
        val shared = KeyAgreement.getInstance("ECDH").run { init(priv); doPhase(pub, true); generateSecret() }
        val prk = MessageCrypto.hmac("AeroxChat-AX6-salt".toByteArray(), shared + secret)
        java.util.Arrays.fill(shared, 0)
        return MessageCrypto.hmac(prk, "AeroxChat AX6 envelope key".toByteArray() + ephPub + ownerPub + byteArrayOf(1))
    }
}
