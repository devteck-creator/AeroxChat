package de.devteck.aeroxchat.call

import de.devteck.aeroxchat.crypto.PaddedBody
import de.devteck.aeroxchat.crypto.MessageCrypto
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Mitteilungen rund ums Klingeln. Sie laufen als verborgene Nachricht über den Server und sind mit [filler] so aufgebaut und
 * so groß wie eine kurze Textnachricht.
 */
data class CallSignal(
    val type: Type,
    val callId: String,
    val at: Long,
    /** Nur bei [Type.OFFER]: einmaliger öffentlicher Schlüssel und Tor-Adresse des Anrufers. */
    val key: String = "",
    val onion: String = "",
    /** Statt [onion]: Raumnummer auf dem eigenen Server, siehe [RelayPipe]. Es ist immer genau eines von beiden. */
    val relay: String = ""
) {
    enum class Type { OFFER, CANCEL, DECLINE, BUSY }

    /** Alles, worauf sich beide Seiten beim Verbinden festlegen. */
    fun transcript(callerId: String, calleeId: String): ByteArray =
        (listOf("AXC1", CallKey.norm(callerId), CallKey.norm(calleeId), callId, key, onion) + (if (relay.isEmpty()) emptyList() else listOf(relay)))
            .joinToString("|").toByteArray()

    /** Bis 2.12.0 kennt die App nur [onion] und übergeht alles andere. */
    private fun hasOneWay(): Boolean = if (relay.isEmpty()) ONION.matches(onion) else onion.isEmpty() && Base64.getDecoder().decode(relay).size == RelayPipe.TOKEN

    companion object {
        /** Wurde ein Klingeln von [at] schon losgeschickt, bevor das letzte Gespräch mit demselben Kontakt begann? */
        fun isLeftover(talk: Pair<String, Long>?, contactId: String, at: Long): Boolean =
            talk != null && talk.first == contactId && talk.second - at in 0..60_000L

        /** Art im Inneren der Hülle. Außen steht wie immer nur „text“. */
        const val MSG_TYPE = "call"
        private const val PREFIX = "AXC1:"

        private fun key(root: ByteArray, sender: String) = CallCrypto.hkdf(root, ByteArray(0), "signal|${CallKey.norm(sender)}".toByteArray(), 32)
        private fun aad(sender: String, recipient: String, messageId: String) =
            "$PREFIX${CallKey.norm(sender)}|${CallKey.norm(recipient)}|$messageId".toByteArray()

        fun seal(s: CallSignal, root: ByteArray, sender: String, recipient: String, messageId: String): String {
            val json = JSONObject().put("t", s.type.name).put("c", s.callId).put("at", s.at)
            if (s.type == Type.OFFER) json.put("k", s.key).apply { if (s.relay.isEmpty()) put("o", s.onion) else put("r", s.relay) }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = CallCrypto.gcm(Cipher.ENCRYPT_MODE, key(root, sender), iv, aad(sender, recipient, messageId))
            return PREFIX + Base64.getEncoder().encodeToString(iv + c.doFinal(json.toString().toByteArray()))
        }

        /** Zufall anstelle des verschlüsselten Inhalts einer kurzen Textnachricht. Ohne ihn wäre ein Klingeln für den Server erkennbar. */
        fun filler(): String =
            Base64.getEncoder().encodeToString(ByteArray(12 + PaddedBody.paddedSize(1) + 16).also { SecureRandom().nextBytes(it) })

        /** null: nicht von diesem Kontakt oder verändert. */
        fun open(payload: String, root: ByteArray, sender: String, recipient: String, messageId: String): CallSignal? = try {
            require(payload.startsWith(PREFIX))
            val raw = Base64.getDecoder().decode(payload.substring(PREFIX.length))
            val c = CallCrypto.gcm(Cipher.DECRYPT_MODE, key(root, sender), raw.copyOf(12), aad(sender, recipient, messageId))
            val o = JSONObject(String(c.doFinal(raw, 12, raw.size - 12)))
            val s = CallSignal(Type.valueOf(o.getString("t")), o.getString("c"), o.getLong("at"), o.optString("k"), o.optString("o"), o.optString("r"))
            s.takeIf { Base64.getDecoder().decode(it.callId).size == 16 && (it.type != Type.OFFER || it.hasOneWay()) }
        } catch (_: Exception) {
            null
        }

        private val ONION = Regex("[a-z2-7]{56}")
    }
}

/**
 * Verschlüsselung eines Gesprächs. Jeder Anruf bekommt aus zwei einmaligen Schlüsseln einen neuen, der danach vergessen ist:
 * Mitgeschnittenes bleibt auch dann unlesbar, wenn der Anruf-Schlüssel des Kontakts später bekannt wird. Dieser dauerhafte
 * Schlüssel geht mit ein, damit sich niemand dazwischensetzen kann. Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal object CallCrypto {
    /** Jedes Paket ist gleich groß, egal ob jemand spricht. Passt in eine einzelne Zelle des Tor-Netzes. */
    const val FRAME = 300
    const val PLAIN = FRAME - 4 - 16
    private const val POINT = 65
    private const val HELLO_FIELDS = 1 + 16 + POINT + 16

    fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, size: Int): ByteArray {
        val prk = MessageCrypto.hmac(salt, ikm)
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < size) {
            t = MessageCrypto.hmac(prk, t + info + byteArrayOf(i++.toByte()))
            out.write(t)
        }
        return out.toByteArray().copyOf(size)
    }

    fun gcm(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(aad)
    }

    fun newKeyPair(): KeyPair = MessageCrypto.generateEncryptionKeyPair()
    fun encode(key: PublicKey): String = Base64.getEncoder().encodeToString(MessageCrypto.encodePoint(key))

    private fun derive(root: ByteArray, transcript: ByteArray, own: PrivateKey, other: PublicKey, calleeKey: ByteArray, caller: Boolean): CallSession {
        val shared = KeyAgreement.getInstance("ECDH").run { init(own); doPhase(other, true); generateSecret() }
        val k = hkdf(root, shared, transcript + calleeKey, 96)
        val toCallee = k.copyOfRange(0, 32)
        val toCaller = k.copyOfRange(32, 64)
        return CallSession(if (caller) toCallee else toCaller, if (caller) toCaller else toCallee, k.copyOfRange(64, 96))
    }

    private fun helloMac(root: ByteArray, transcript: ByteArray, fields: ByteArray) =
        MessageCrypto.hmac(hkdf(root, ByteArray(0), "hello".toByteArray(), 32), transcript + fields)

    /** Seite des Angerufenen. Er baut die Verbindungen auf und stellt sich auf jeder zuerst vor. */
    class Callee(private val root: ByteArray, private val offer: CallSignal, callerId: String, calleeId: String) {
        private val transcript = offer.transcript(callerId, calleeId)
        private val pair = newKeyPair()
        private val point = MessageCrypto.encodePoint(pair.public)
        val session = derive(root, transcript, pair.private, MessageCrypto.decodePoint(Base64.getDecoder().decode(offer.key)), point, caller = false)

        fun hello(): ByteArray {
            val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val fields = byteArrayOf(1) + Base64.getDecoder().decode(offer.callId) + point + nonce
            return (fields + helloMac(root, transcript, fields)).copyOf(FRAME)
        }

        /** Beweist, dass am anderen Ende wirklich der Anrufer ist. */
        fun verify(hello: ByteArray, welcome: ByteArray): Boolean =
            MessageDigest.isEqual(session.welcome(hello), welcome.copyOf(32))
    }

    /** Seite des Anrufers. */
    class Caller(private val root: ByteArray, private val offer: CallSignal, private val key: PrivateKey, callerId: String, calleeId: String) {
        private val transcript = offer.transcript(callerId, calleeId)
        private var point: ByteArray? = null
        var session: CallSession? = null
            private set

        /** Antwort auf eine Vorstellung, null: nicht vom Angerufenen. */
        @Synchronized
        fun accept(hello: ByteArray): ByteArray? {
            if (hello.size != FRAME || hello[0].toInt() != 1) return null
            val fields = hello.copyOf(HELLO_FIELDS)
            if (!MessageDigest.isEqual(helloMac(root, transcript, fields), hello.copyOfRange(HELLO_FIELDS, HELLO_FIELDS + 32))) return null
            if (!fields.copyOfRange(1, 17).contentEquals(Base64.getDecoder().decode(offer.callId))) return null
            val p = fields.copyOfRange(17, 17 + POINT)
            val s = session ?: try {
                derive(root, transcript, key, MessageCrypto.decodePoint(p), p, caller = true)
            } catch (_: Exception) {
                return null
            }
            // Alle Wege eines Anrufs gehören zu demselben Schlüssel.
            if (point?.contentEquals(p) == false) return null
            point = p
            session = s
            return s.welcome(hello).copyOf(FRAME)
        }
    }
}

/** Die Schlüssel eines laufenden Gesprächs, je Richtung einer. */
internal class CallSession(private val sendKey: ByteArray, private val receiveKey: ByteArray, private val welcomeKey: ByteArray) {
    fun welcome(hello: ByteArray): ByteArray = MessageCrypto.hmac(welcomeKey, hello)

    /** [seq] darf je Gespräch nur einmal vorkommen. Über mehrere Wege geht dasselbe fertige Paket. */
    fun seal(seq: Int, plain: ByteArray): ByteArray {
        require(plain.size == CallCrypto.PLAIN)
        val head = ByteBuffer.allocate(4).putInt(seq).array()
        return head + CallCrypto.gcm(javax.crypto.Cipher.ENCRYPT_MODE, sendKey, iv(seq), head).doFinal(plain)
    }

    /** null: verändert oder nicht vom Gesprächspartner. */
    fun open(frame: ByteArray): ByteArray? = try {
        CallCrypto.gcm(javax.crypto.Cipher.DECRYPT_MODE, receiveKey, iv(seq(frame)), frame.copyOf(4)).doFinal(frame, 4, frame.size - 4)
    } catch (_: java.security.GeneralSecurityException) {
        null
    }

    private fun iv(seq: Int): ByteArray = ByteBuffer.allocate(12).putInt(8, seq).array()

    companion object {
        fun seq(frame: ByteArray): Int = ByteBuffer.wrap(frame).int
    }
}

/** Inhalt eines Pakets: Stand des Anrufs und bis zu drei Tonstücke von je 20 ms. */
internal class CallPacket(val state: State, val muted: Boolean, /** Sonst AMR-WB. Jede Seite nimmt, was ihr Handy aufnehmen kann, abspielen kann jedes beides. */ val opus: Boolean, val audio: List<ByteArray>) {
    enum class State { CALLING, RINGING, ACTIVE, ENDED, DECLINED, BUSY }

    fun encode(): ByteArray {
        val out = ByteArray(CallCrypto.PLAIN)
        out[0] = state.ordinal.toByte()
        out[1] = ((if (muted) 1 else 0) or (if (opus) 2 else 0)).toByte()
        var at = HEAD
        audio.filter { it.size <= MAX_AUDIO }.take(PARTS).forEachIndexed { i, a ->
            out[2 + i] = a.size.toByte()
            a.copyInto(out, at)
            at += a.size
        }
        return out
    }

    companion object {
        const val PARTS = 3
        const val PART_MS = 20
        const val STEP_MS = PARTS * PART_MS
        private const val HEAD = 8
        const val MAX_AUDIO = (CallCrypto.PLAIN - HEAD) / PARTS

        fun decode(b: ByteArray): CallPacket? {
            if (b.size != CallCrypto.PLAIN) return null
            val state = State.entries.getOrNull(b[0].toInt()) ?: return null
            var at = HEAD
            val audio = ArrayList<ByteArray>(PARTS)
            for (i in 0 until PARTS) {
                val n = b[2 + i].toInt() and 0xff
                if (n == 0) continue
                if (n > MAX_AUDIO) return null
                audio.add(b.copyOfRange(at, at + n))
                at += n
            }
            return CallPacket(state, b[1].toInt() and 1 != 0, b[1].toInt() and 2 != 0, audio)
        }
    }
}
