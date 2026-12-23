package de.devteck.aeroxchat.crypto

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ende-zu-Ende-Verschlüsselung der Nachrichten (Format "AX2").
 *
 * Pro Nachricht: frischer Einmalschlüssel (ECDH P-256) mit dem Verschlüsselungsschlüssel des Empfängers,
 * Schlüsselableitung per HKDF-SHA256, Verschlüsselung mit AES-256-GCM. Zusätzlich signiert der Absender
 * mit seinem Identitätsschlüssel (ECDSA), damit der Empfänger weiß, von wem sie stammt.
 *
 * Reine Funktionen ohne Android-Abhängigkeit, damit sie per Unit-Test geprüft werden können.
 * Forward Secrecy: Neue Nachrichten (AX3, unten) gehen an rotierende Schlüssel des Empfängers, deren
 * private Teile nach gut drei Wochen gelöscht werden. AX2 wird nur noch für Übergänge gelesen und gesendet.
 * AX4 ist AX3 mit aufgefülltem Inhalt (siehe PaddedBody) und geht an Kontakte, deren App es lesen kann.
 * Kein Double Ratchet: Innerhalb dieser Zeit schützt ein Schlüsseldiebstahl nicht.
 */
object MessageCrypto {

    const val PREFIX = "AX2."
    private const val VERSION: Byte = 2
    private const val EPH_LEN = 65 // unkomprimierter P-256-Punkt
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    class DecryptException(message: String) : Exception(message)

    fun generateEncryptionKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun publicKeyFromX509(b64: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(b64)))

    fun privateKeyFromPkcs8(b64: String): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(b64)))

    fun aad(senderId: String, recipientId: String, messageId: String, msgType: String): ByteArray =
        "AX2|$senderId|$recipientId|$messageId|$msgType".toByteArray(Charsets.UTF_8)

    /** Verschlüsselt [plain] für den Empfänger und signiert mit [signingKey]. Ergibt "AX2." + Base64. */
    fun seal(
        plain: ByteArray,
        aad: ByteArray,
        recipientEncKey: PublicKey,
        signingKey: PrivateKey
    ): String {
        val eph = generateEncryptionKeyPair()
        val ephPub = encodePoint(eph.public)
        val key = deriveKey(eph.private, recipientEncKey, ephPub)
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plain)

        val signed = signedBytes(aad, ephPub, iv, ct)
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(signingKey)
            update(signed)
            sign()
        }
        require(sig.size < 256)
        val out = ByteArray(1 + EPH_LEN + IV_LEN + 1 + sig.size + ct.size)
        var p = 0
        out[p++] = VERSION
        System.arraycopy(ephPub, 0, out, p, EPH_LEN); p += EPH_LEN
        System.arraycopy(iv, 0, out, p, IV_LEN); p += IV_LEN
        out[p++] = sig.size.toByte()
        System.arraycopy(sig, 0, out, p, sig.size); p += sig.size
        System.arraycopy(ct, 0, out, p, ct.size)
        java.util.Arrays.fill(key, 0)
        return PREFIX + Base64.getEncoder().encodeToString(out)
    }

    /** Prüft die Signatur des Absenders und entschlüsselt. Wirft [DecryptException] bei jedem Fehler. */
    fun open(
        blob: String,
        aad: ByteArray,
        ownEncPrivateKey: PrivateKey,
        senderSigningKey: PublicKey
    ): ByteArray {
        if (!blob.startsWith(PREFIX)) throw DecryptException("kein AX2-Format")
        val data = try {
            Base64.getDecoder().decode(blob.removePrefix(PREFIX))
        } catch (_: Exception) {
            throw DecryptException("ungültige Kodierung")
        }
        if (data.size < 1 + EPH_LEN + IV_LEN + 1 + 16 || data[0] != VERSION) throw DecryptException("ungültiges Format")
        var p = 1
        val ephPub = data.copyOfRange(p, p + EPH_LEN); p += EPH_LEN
        val iv = data.copyOfRange(p, p + IV_LEN); p += IV_LEN
        val sigLen = data[p++].toInt() and 0xFF
        if (sigLen == 0 || p + sigLen + 16 > data.size) throw DecryptException("ungültige Signaturlänge")
        val sig = data.copyOfRange(p, p + sigLen); p += sigLen
        val ct = data.copyOfRange(p, data.size)

        val sigOk = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(senderSigningKey)
                update(signedBytes(aad, ephPub, iv, ct))
                verify(sig)
            }
        } catch (_: Exception) {
            false
        }
        if (!sigOk) throw DecryptException("Signatur ungültig")

        val key = try {
            deriveKey(ownEncPrivateKey, decodePoint(ephPub), ephPub)
        } catch (_: Exception) {
            throw DecryptException("Schlüssel ungültig")
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ct)
        } catch (_: Exception) {
            throw DecryptException("Entschlüsselung fehlgeschlagen")
        } finally {
            java.util.Arrays.fill(key, 0)
        }
    }

    // ---- Format "AX3": wie AX2, aber an einen rotierenden Schlüssel des Empfängers (siehe PreKeys) -------------
    //
    // Aufbau: Version(1) | Nummer des Empfängerschlüssels(8) | Einmalschlüssel(65) | IV(12)
    //         | Nummer des Absenderschlüssels(8) | Absenderschlüssel(65) | Signaturlänge(1) | Signatur | Chiffretext
    // Der Absender schickt so in jeder Nachricht seinen aktuellen Empfangsschlüssel mit. Alles ist signiert.

    const val PREFIX_V3 = "AX3."
    private const val VERSION_V3: Byte = 3
    const val PREFIX_V4 = "AX4."
    private const val VERSION_V4: Byte = 4
    private const val HEAD_V3 = 1 + 8 + EPH_LEN + IV_LEN + 8 + EPH_LEN

    fun isSealed(payload: String): Boolean = payload.startsWith(PREFIX) || isRotating(payload) || payload.startsWith(Ratchet.PREFIX) || payload.startsWith(SealedEnvelope.PREFIX)

    /** AX3 oder AX4: an einen rotierenden Schlüssel verschlüsselt. */
    fun isRotating(payload: String): Boolean = payload.startsWith(PREFIX_V3) || payload.startsWith(PREFIX_V4)

    data class Opened(val plain: ByteArray, val senderKeyId: Long, val senderKeyB64: String)

    fun sealV3(
        plain: ByteArray,
        aad: ByteArray,
        recipientKeyId: Long,
        recipientKey: PublicKey,
        senderKeyId: Long,
        senderKey: PublicKey,
        signingKey: PrivateKey,
        /** AX4: [plain] ist ein aufgefüllter Inhalt aus [PaddedBody]. */
        padded: Boolean = false
    ): String {
        val eph = generateEncryptionKeyPair()
        val ephPub = encodePoint(eph.public)
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val head = byteArrayOf(if (padded) VERSION_V4 else VERSION_V3) + longBytes(recipientKeyId) + ephPub + iv + longBytes(senderKeyId) + encodePoint(senderKey)
        val key = deriveKey(eph.private, recipientKey, ephPub)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        cipher.updateAAD(head)
        val ct = cipher.doFinal(plain)
        java.util.Arrays.fill(key, 0)
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(signingKey)
            update(aad); update(0.toByte()); update(head); update(ct)
            sign()
        }
        require(sig.size < 256)
        return (if (padded) PREFIX_V4 else PREFIX_V3) + Base64.getEncoder().encodeToString(head + byteArrayOf(sig.size.toByte()) + sig + ct)
    }

    /**
     * Prüft die Signatur und entschlüsselt. [privateKeyFor] liefert den eigenen Schlüssel zur Nummer oder null,
     * wenn er schon gelöscht ist. Wirft [DecryptException] bei jedem Fehler.
     */
    fun openV3(blob: String, aad: ByteArray, privateKeyFor: (Long) -> PrivateKey?, senderSigningKey: PublicKey): Opened {
        if (!isRotating(blob)) throw DecryptException("kein AX3- oder AX4-Format")
        val version = if (blob.startsWith(PREFIX_V4)) VERSION_V4 else VERSION_V3
        val data = try {
            Base64.getDecoder().decode(blob.substring(PREFIX_V3.length))
        } catch (_: Exception) {
            throw DecryptException("ungültige Kodierung")
        }
        if (data.size < HEAD_V3 + 1 + 16 || data[0] != version) throw DecryptException("ungültiges Format")
        val head = data.copyOfRange(0, HEAD_V3)
        var p = 1
        val recipientKeyId = longFrom(data, p); p += 8
        val ephPub = data.copyOfRange(p, p + EPH_LEN); p += EPH_LEN
        val iv = data.copyOfRange(p, p + IV_LEN); p += IV_LEN
        val senderKeyId = longFrom(data, p); p += 8
        val senderPoint = data.copyOfRange(p, p + EPH_LEN); p += EPH_LEN
        val sigLen = data[p++].toInt() and 0xFF
        if (sigLen == 0 || p + sigLen + 16 > data.size) throw DecryptException("ungültige Signaturlänge")
        val sig = data.copyOfRange(p, p + sigLen); p += sigLen
        val ct = data.copyOfRange(p, data.size)

        val sigOk = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(senderSigningKey)
                update(aad); update(0.toByte()); update(head); update(ct)
                verify(sig)
            }
        } catch (_: Exception) {
            false
        }
        if (!sigOk) throw DecryptException("Signatur ungültig")

        val own = privateKeyFor(recipientKeyId) ?: throw DecryptException("Schlüssel nicht mehr vorhanden")
        return try {
            val key = deriveKey(own, decodePoint(ephPub), ephPub)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.updateAAD(head)
            val plain = cipher.doFinal(ct)
            java.util.Arrays.fill(key, 0)
            Opened(plain, senderKeyId, Base64.getEncoder().encodeToString(decodePoint(senderPoint).encoded))
        } catch (_: Exception) {
            throw DecryptException("Entschlüsselung fehlgeschlagen")
        }
    }

    private fun longBytes(v: Long): ByteArray = java.nio.ByteBuffer.allocate(8).putLong(v).array()

    private fun longFrom(data: ByteArray, at: Int): Long = java.nio.ByteBuffer.wrap(data, at, 8).long

    /** Signierte Ankündigung eines rotierenden Schlüssels für die Schlüssel-Steuernachricht. */
    fun preKeyBindingBytes(senderId: String, keyId: Long, keyB64: String): ByteArray =
        "AXKEYS3|$senderId|$keyId|$keyB64".toByteArray(Charsets.UTF_8)

    fun signPreKey(senderId: String, keyId: Long, keyB64: String, signingKey: PrivateKey): String =
        Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").run {
                initSign(signingKey)
                update(preKeyBindingBytes(senderId, keyId, keyB64))
                sign()
            }
        )

    fun verifyPreKey(senderId: String, keyId: Long, keyB64: String, sigB64: String, identityKey: PublicKey): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(identityKey)
            update(preKeyBindingBytes(senderId, keyId, keyB64))
            verify(Base64.getDecoder().decode(sigB64))
        }
    } catch (_: Exception) {
        false
    }

    /** Signierte Bindung des Verschlüsselungsschlüssels an die Aerox-ID. */
    fun keyBindingBytes(senderId: String, encPubB64: String): ByteArray =
        "AXKEYS1|$senderId|$encPubB64".toByteArray(Charsets.UTF_8)

    fun signKeyBinding(senderId: String, encPubB64: String, signingKey: PrivateKey): String {
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(signingKey)
            update(keyBindingBytes(senderId, encPubB64))
            sign()
        }
        return Base64.getEncoder().encodeToString(sig)
    }

    fun verifyKeyBinding(senderId: String, encPubB64: String, sigB64: String, identityKey: PublicKey): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(identityKey)
            update(keyBindingBytes(senderId, encPubB64))
            verify(Base64.getDecoder().decode(sigB64))
        }
    } catch (_: Exception) {
        false
    }

    private fun signedBytes(aad: ByteArray, ephPub: ByteArray, iv: ByteArray, ct: ByteArray): ByteArray =
        aad + byteArrayOf(0) + ephPub + iv + ct

    private fun deriveKey(priv: PrivateKey, pub: PublicKey, ephPub: ByteArray): ByteArray {
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(priv)
            doPhase(pub, true)
            generateSecret()
        }
        // HKDF-SHA256 (Extract und ein Expand-Block = 32 Byte)
        val prk = hmac("AeroxChat-AX2-salt".toByteArray(), shared)
        val okm = hmac(prk, "AeroxChat AX2 message key".toByteArray() + ephPub + byteArrayOf(1))
        java.util.Arrays.fill(shared, 0)
        return okm
    }

    internal fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    internal fun encodePoint(pub: PublicKey): ByteArray {
        val point = (pub as java.security.interfaces.ECPublicKey).w
        val x = unsigned32(point.affineX)
        val y = unsigned32(point.affineY)
        return byteArrayOf(4) + x + y
    }

    internal fun decodePoint(bytes: ByteArray): PublicKey {
        if (bytes.size != EPH_LEN || bytes[0] != 4.toByte()) throw IllegalArgumentException("Punkt ungültig")
        val params = (generateEncryptionKeyPair().public as java.security.interfaces.ECPublicKey).params
        val x = java.math.BigInteger(1, bytes.copyOfRange(1, 33))
        val y = java.math.BigInteger(1, bytes.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(
            java.security.spec.ECPublicKeySpec(java.security.spec.ECPoint(x, y), params)
        )
    }

    private fun unsigned32(v: java.math.BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }
}
