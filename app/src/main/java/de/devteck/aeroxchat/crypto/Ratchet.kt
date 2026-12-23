package de.devteck.aeroxchat.crypto

import org.signal.libsignal.protocol.DuplicateMessageException
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.KyberPreKeyStore
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyStore
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Ablage für Schlüsselstände (auf dem Gerät verschlüsselte Dateien, im Test eine Map). */
interface Blobs {
    fun get(name: String): ByteArray?
    /** null löscht den Eintrag. */
    fun put(name: String, data: ByteArray?)
}

/**
 * Format "AX5": Jede Nachricht hat einen eigenen Schlüssel (Triple Ratchet aus libsignal: Double Ratchet
 * plus ML-KEM). Durch das Ratsche-Verfahren läuft nur ein zufälliger Inhaltsschlüssel, der Inhalt selbst ist
 * AES-256-GCM. Der Ratsche-Schlüssel jedes Geräts ist mit der bisherigen Aerox-Identität (P-256) unterschrieben.
 *
 * Schlüsselstände werden erst mit [Result.commit] gespeichert. Der Empfänger ruft es auf, NACHDEM die Nachricht im
 * Verlauf steht: Stürzt die App dazwischen ab, lässt sich der Neuversand noch entschlüsseln.
 *
 * Zwischen [open] und [Result.commit] darf niemand senden, sonst würde ein Schlüsselstand überschrieben.
 * Dafür sorgt die App mit [Vault.gate], und [changes] fängt Verstöße ab.
 */
class Ratchet(
    private val myId: String,
    private val blobs: Blobs,
    /** Unterschreibt mit der Aerox-Identität. */
    private val sign: (ByteArray) -> ByteArray,
    /** Prüft eine Unterschrift mit der bekannten Aerox-Identität des Kontakts. */
    private val verify: (contactId: String, data: ByteArray, sig: ByteArray) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis
) {
    class Result<T>(val value: T, val commit: () -> Unit)

    /** Kein gemeinsamer Schlüsselstand (Neuinstallation, zu lange keine Antwort): neues Startpaket nötig. */
    class NeedBundle(msg: String) : Exception(msg)
    class Duplicate : Exception("schon entschlüsselt")
    class Rejected(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    /**
     * Verschlüsselter Inhalt mit seinem Schlüssel. Wird aufgehoben, bis der Empfänger bestätigt: Nach einem Neustart
     * der Sitzung wird nur der Schlüssel neu verpackt. Verlässt das Gerät nie in dieser Form.
     */
    class Content(val key: ByteArray, val bodyB64: String) {
        fun pack(): String = PACKED + Base64.getEncoder().encodeToString(key) + "." + bodyB64
    }

    /** Zählt gespeicherte Änderungen an Sitzungen. */
    private var changes = 0L

    // ---- Öffentliche Funktionen -------------------------------------------------------------------------------

    /** Startpaket für genau einen Kontakt. Es enthält nur Einmal-Schlüssel. */
    @Synchronized
    fun createBundle(contactId: String): ByteArray {
        val me = identity()
        val id = nextId()
        // Aufsteigend, damit ein altes Startpaket nicht erneut eingespielt werden kann.
        val stamp = maxOf(now(), (blobs.get("bundle_sent_$contactId")?.let { String(it).toLong() } ?: 0L) + 1)
        blobs.put("bundle_sent_$contactId", stamp.toString().toByteArray())
        val pre = ECKeyPair.generate()
        val signed = ECKeyPair.generate()
        val kem = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val signedSig = me.privateKey.calculateSignature(signed.publicKey.serialize())
        val kemSig = me.privateKey.calculateSignature(kem.publicKey.serialize())
        blobs.put("pre_$id", PreKeyRecord(id, pre).serialize())
        blobs.put("sig_$id", SignedPreKeyRecord(id, now(), signed, signedSig).serialize())
        blobs.put("kem_$id", KyberPreKeyRecord(id, now(), kem, kemSig).serialize())
        // Höchstens drei offene Startpakete je Kontakt aufheben.
        val open = (blobs.get("open_$contactId")?.let { String(it).split(',') }.orEmpty() + "$id")
        open.dropLast(3).forEach { old -> listOf("pre_", "sig_", "kem_").forEach { blobs.put(it + old, null) } }
        blobs.put("open_$contactId", open.takeLast(3).joinToString(",").toByteArray())
        return bytes {
            writeByte(BUNDLE_VERSION)
            writeLong(stamp)
            blob(cert())
            writeInt(registrationId())
            writeInt(id)
            blob(pre.publicKey.serialize())
            blob(signed.publicKey.serialize()); blob(signedSig)
            blob(kem.publicKey.serialize()); blob(kemSig)
        }
    }

    /** Startet (oder erneuert) die Sitzung mit dem Startpaket des Kontakts. */
    @Synchronized
    fun acceptBundle(contactId: String, bundle: ByteArray) {
        val tx = Tx(blobs)
        try {
            val d = DataInputStream(ByteArrayInputStream(bundle))
            require(d.readByte().toInt() == BUNDLE_VERSION)
            val stamp = d.readLong()
            if (stamp <= (tx.get("bundle_got_$contactId")?.let { String(it).toLong() } ?: 0L)) throw Rejected("altes Startpaket")
            tx.put("bundle_got_$contactId", stamp.toString().toByteArray())
            val theirs = trustCert(contactId, d.blob(), tx)
            val reg = d.readInt(); val id = d.readInt()
            val pre = ECPublicKey(d.blob())
            val signed = ECPublicKey(d.blob()); val signedSig = d.blob()
            val kem = KEMPublicKey(d.blob()); val kemSig = d.blob()
            val st = Stores(tx)
            SessionBuilder(st, st, st, st, address(contactId), address(myId)).process(
                PreKeyBundle(reg, DEVICE, id, pre, id, signed, signedSig, theirs, id, kem, kemSig), Instant.ofEpochMilli(now())
            )
        } catch (e: Rejected) {
            throw e
        } catch (e: Exception) {
            if (e is VaultLockedException) throw e
            throw Rejected("ungültiges Startpaket", e)
        }
        tx.commit()
        changes++
    }

    fun hasSession(contactId: String): Boolean =
        blobs.get("ses_$contactId")?.let { SessionRecord(it).hasSenderChain(Instant.ofEpochMilli(now())) } ?: false

    fun content(plain: ByteArray, aad: ByteArray): Content {
        val key = ByteArray(32).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val body = ByteArray(iv.size + plain.size + 16)
        iv.copyInto(body)
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad)
            check(doFinal(plain, 0, plain.size, body, iv.size) == plain.size + 16)
        }
        return Content(key, Base64.getEncoder().encodeToString(body))
    }

    /** Der neue Schlüsselstand ist gespeichert, bevor der Umschlag zurückkommt: Kein Schlüssel wird zweimal benutzt. */
    @Synchronized
    fun seal(contactId: String, content: Content): String = PREFIX + sealHead(contactId, content) + content.bodyB64

    /** Nur der Kopf (Base64, ohne [PREFIX]). Der Inhalt gehört direkt dahinter. */
    @Synchronized
    fun sealHead(contactId: String, content: Content): String {
        val tx = Tx(blobs)
        val st = Stores(tx)
        val msg = try {
            SessionCipher(st, st, st, st, st, address(myId), address(contactId)).encrypt(content.key, Instant.ofEpochMilli(now()))
        } catch (e: NoSessionException) {
            throw NeedBundle("keine Sitzung")
        }
        val head = bytes {
            writeByte(msg.type)
            // Solange der Kontakt noch nie geantwortet hat, kennt er unseren Ratsche-Schlüssel vielleicht nicht.
            blob(if (msg.type == CiphertextMessage.PREKEY_TYPE) cert() else ByteArray(0))
            blob(msg.serialize())
            // Kopf auf Vielfache von 3 auffüllen: Dann lässt sich der (große) Inhalt anhängen, ohne ihn umzurechnen.
            val pad = (3 - (size() + 1) % 3) % 3
            writeByte(pad); write(ByteArray(pad))
        }
        tx.commit()
        changes++
        return Base64.getEncoder().encodeToString(head)
    }

    fun open(contactId: String, sealed: String, aad: ByteArray): Result<ByteArray> {
        if (!sealed.startsWith(PREFIX)) throw Rejected("kein AX5-Format")
        return openParts(contactId, null, sealed, PREFIX.length, aad)
    }

    /** Kopf und Inhalt getrennt (AX6): [head] mit [PREFIX], der Inhalt steht in [text] ab [bodyAt]. */
    fun open(contactId: String, head: String, text: String, bodyAt: Int, aad: ByteArray): Result<ByteArray> {
        if (!head.startsWith(PREFIX)) throw Rejected("kein AX5-Format")
        return openParts(contactId, head, text, bodyAt, aad)
    }

    @Synchronized
    private fun openParts(contactId: String, separateHead: String?, text: String, from: Int, aad: ByteArray): Result<ByteArray> {
        val tx = Tx(blobs)
        try {
            // Ohne Zwischenkopie des Textes: Bei großen Medien wären das leicht 50 MB.
            val data = text.toByteArray(Charsets.ISO_8859_1).let { b ->
                val out = Base64.getDecoder().decode(java.nio.ByteBuffer.wrap(b, from, b.size - from))
                if (out.arrayOffset() == 0 && out.remaining() == out.array().size) out.array() else ByteArray(out.remaining()).also { out.get(it) }
            }
            val input = ByteArrayInputStream(separateHead?.let { Base64.getDecoder().decode(it.substring(PREFIX.length)) } ?: data)
            val d = DataInputStream(input)
            val type = d.readByte().toInt()
            val cert = d.blob()
            val wire = d.blob()
            val pad = d.readByte().toInt()
            require(pad in 0..2)
            repeat(pad) { require(d.readByte().toInt() == 0) }
            if (separateHead != null) require(input.available() == 0)
            val at = if (separateHead != null) 0 else data.size - input.available()
            val st = Stores(tx)
            val cipher = SessionCipher(st, st, st, st, st, address(myId), address(contactId))
            val key = when (type) {
                CiphertextMessage.PREKEY_TYPE -> {
                    val m = PreKeySignalMessage(wire)
                    if (trustCert(contactId, cert, tx) != m.identityKey) throw Rejected("Schlüssel passt nicht zur Unterschrift")
                    cipher.decrypt(m)
                }
                CiphertextMessage.WHISPER_TYPE -> cipher.decrypt(SignalMessage(wire))
                else -> throw Rejected("unbekannte Art")
            }
            val iv = data.copyOfRange(at, at + 12)
            // Passt der Inhalt nicht (verändert), wird nichts gespeichert und das Original bleibt lesbar.
            val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD(aad)
                doFinal(data, at + 12, data.size - at - 12)
            }
            val seen = changes
            return Result(plain) {
                synchronized(this) {
                    // Inzwischen geändert (z. B. Kontakt gelöscht): den neueren Stand nicht überschreiben.
                    if (seen == changes) { tx.commit(); changes++ }
                }
            }
        } catch (e: Rejected) {
            throw e
        } catch (e: DuplicateMessageException) {
            throw Duplicate()
        } catch (e: NoSessionException) {
            throw NeedBundle("keine Sitzung")
        } catch (e: InvalidKeyIdException) {
            throw NeedBundle("Startpaket nicht mehr vorhanden")
        } catch (e: Exception) {
            if (e is VaultLockedException) throw e
            throw Rejected("nicht lesbar", e)
        }
    }

    /** Vergisst alles über einen Kontakt. */
    @Synchronized
    fun forget(contactId: String) {
        changes++
        blobs.get("open_$contactId")?.let { String(it).split(',') }.orEmpty()
            .forEach { id -> listOf("pre_", "sig_", "kem_").forEach { blobs.put(it + id, null) } }
        listOf("ses_", "open_", "peer_", "bundle_sent_", "bundle_got_").forEach { blobs.put(it + contactId, null) }
    }

    // ---- Identität --------------------------------------------------------------------------------------------

    private fun identity(): IdentityKeyPair {
        blobs.get("identity")?.let { return IdentityKeyPair(it) }
        return IdentityKeyPair.generate().also {
            blobs.put("cert", null)
            blobs.put("identity_at", bytes { writeLong(now()) })
            blobs.put("identity", it.serialize())
        }
    }

    private fun registrationId(): Int = (identity().publicKey.hashCode() and 0x3FFF).coerceAtLeast(1)

    private fun cert(): ByteArray {
        blobs.get("cert")?.let { return it }
        val pub = identity().publicKey.serialize()
        val at = DataInputStream(ByteArrayInputStream(blobs.get("identity_at")!!)).readLong()
        return bytes { writeLong(at); blob(pub); blob(sign(certBytes(myId, at, pub))) }.also { blobs.put("cert", it) }
    }

    /** Prüft die Unterschrift und merkt sich den Schlüssel. Ein älterer als der bekannte wird nie wieder angenommen. */
    private fun trustCert(contactId: String, cert: ByteArray, tx: Tx): IdentityKey {
        val d = DataInputStream(ByteArrayInputStream(cert))
        val at = d.readLong(); val pub = d.blob(); val sig = d.blob()
        if (!verify(contactId, certBytes(contactId, at, pub), sig)) throw Rejected("Unterschrift ungültig")
        val known = tx.get("peer_$contactId")?.let { DataInputStream(ByteArrayInputStream(it)) }
        if (known != null) {
            val knownAt = known.readLong(); val knownPub = known.blob()
            if (!knownPub.contentEquals(pub) && at <= knownAt) throw Rejected("veralteter Schlüssel")
        }
        tx.put("peer_$contactId", bytes { writeLong(at); blob(pub) })
        return IdentityKey(pub)
    }

    private fun certBytes(id: String, at: Long, pub: ByteArray) =
        "AX5-ID|${id.uppercase()}|$at|".toByteArray() + pub

    private fun nextId(): Int {
        val n = (blobs.get("counter")?.let { String(it).toInt() } ?: random.nextInt(0xFFFF)) % 0xFFFFF0 + 1
        blobs.put("counter", n.toString().toByteArray())
        return n
    }

    private fun address(id: String) = SignalProtocolAddress(id.uppercase(), DEVICE)

    // ---- Ablage für libsignal ---------------------------------------------------------------------------------

    private class Tx(private val base: Blobs) : Blobs {
        private val changes = LinkedHashMap<String, ByteArray?>()
        override fun get(name: String) = if (name in changes) changes[name] else base.get(name)
        override fun put(name: String, data: ByteArray?) { changes[name] = data }
        /** Erst neue Stände schreiben, dann Einmal-Schlüssel löschen. */
        fun commit() {
            changes.filterValues { it != null }.forEach { (k, v) -> base.put(k, v) }
            changes.filterValues { it == null }.forEach { (k, _) -> base.put(k, null) }
            changes.clear()
        }
    }

    private inner class Stores(private val b: Blobs) : SessionStore, PreKeyStore, SignedPreKeyStore, KyberPreKeyStore, IdentityKeyStore {
        private fun need(name: String) = b.get(name) ?: throw InvalidKeyIdException("fehlt")

        override fun loadSession(address: SignalProtocolAddress): SessionRecord? = b.get("ses_${address.name}")?.let { SessionRecord(it) }
        override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
            addresses.map { loadSession(it) ?: throw NoSessionException("keine Sitzung") }
        override fun getSubDeviceSessions(name: String): List<Int> = emptyList()
        override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) = b.put("ses_${address.name}", record.serialize())
        override fun containsSession(address: SignalProtocolAddress) = b.get("ses_${address.name}") != null
        override fun deleteSession(address: SignalProtocolAddress) = b.put("ses_${address.name}", null)
        override fun deleteAllSessions(name: String) = b.put("ses_$name", null)

        override fun loadPreKey(id: Int) = PreKeyRecord(need("pre_$id"))
        override fun storePreKey(id: Int, record: PreKeyRecord) = b.put("pre_$id", record.serialize())
        override fun containsPreKey(id: Int) = b.get("pre_$id") != null
        override fun removePreKey(id: Int) = b.put("pre_$id", null)

        override fun loadSignedPreKey(id: Int) = SignedPreKeyRecord(need("sig_$id"))
        override fun loadSignedPreKeys(): List<SignedPreKeyRecord> = emptyList()
        override fun storeSignedPreKey(id: Int, record: SignedPreKeyRecord) = b.put("sig_$id", record.serialize())
        override fun containsSignedPreKey(id: Int) = b.get("sig_$id") != null
        override fun removeSignedPreKey(id: Int) = b.put("sig_$id", null)

        override fun loadKyberPreKey(id: Int) = KyberPreKeyRecord(need("kem_$id"))
        override fun loadKyberPreKeys(): List<KyberPreKeyRecord> = emptyList()
        override fun storeKyberPreKey(id: Int, record: KyberPreKeyRecord) = b.put("kem_$id", record.serialize())
        override fun containsKyberPreKey(id: Int) = b.get("kem_$id") != null
        /** Jedes Startpaket gilt für einen Kontakt und einen Start: nach Gebrauch alles löschen. */
        override fun markKyberPreKeyUsed(id: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
            b.put("kem_$id", null); b.put("sig_$signedPreKeyId", null)
        }

        override fun getIdentityKeyPair() = identity()
        override fun getLocalRegistrationId() = registrationId()
        override fun saveIdentity(address: SignalProtocolAddress, key: IdentityKey) = IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        /** Vertraut wird nur dem Schlüssel, den [trustCert] geprüft hat. */
        override fun isTrustedIdentity(address: SignalProtocolAddress, key: IdentityKey, direction: IdentityKeyStore.Direction) = getIdentity(address) == key
        override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
            b.get("peer_${address.name}")?.let { DataInputStream(ByteArrayInputStream(it)).run { readLong(); IdentityKey(blob()) } }
    }

    companion object {
        const val PREFIX = "AX5."
        private const val PACKED = "AX5C."
        private const val BUNDLE_VERSION = 1
        private const val DEVICE = 1
        private val random = SecureRandom()

        fun isPacked(payload: String): Boolean = payload.startsWith(PACKED)

        fun unpack(payload: String): Content {
            require(isPacked(payload))
            val dot = payload.indexOf('.', PACKED.length)
            require(dot > 0)
            return Content(Base64.getDecoder().decode(payload.substring(PACKED.length, dot)), payload.substring(dot + 1))
        }

        private fun bytes(write: DataOutputStream.() -> Unit): ByteArray =
            ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

        private fun DataOutputStream.blob(b: ByteArray) { writeInt(b.size); write(b) }
        private fun DataInputStream.blob(): ByteArray {
            val n = readInt()
            require(n in 0..available()) { "ungültige Länge" }
            return ByteArray(n).also { readFully(it) }
        }
    }
}
