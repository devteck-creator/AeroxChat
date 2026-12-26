package de.devteck.aeroxchat.util

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.model.Contact

/**
 * Entscheidet, was beim Hinzufügen eines Kontakts (eingetippt oder gescannt) passiert.
 * Bekannte Schlüssel gehen dabei nie verloren und werden nie ersetzt. Reine Funktion, per Unit-Test geprüft.
 */
object AddContact {
    sealed class Plan {
        /** Kontakt speichern und Anfrage senden. */
        data class Request(val contact: Contact) : Plan()

        /** Kontakt gibt es schon: nur speichern, keine neue Anfrage. [incoming]: Er wartet auf deine Annahme. */
        data class Known(val contact: Contact, val incoming: Boolean) : Plan()

        /** Für diese ID ist schon ein anderer Schlüssel gespeichert. */
        object KeyConflict : Plan()

        object OwnId : Plan()

        /** Nur die kurze ID ist bekannt: Sie lässt sich nachahmen, und der Server stellt dorthin nichts mehr zu. */
        object ShortId : Plan()
    }

    /**
     * @param keyB64 Schlüssel aus dem QR-Code, sonst leer
     * @param verifiedNumber Sicherheitsnummer, wenn der Code persönlich mit der Kamera gescannt wurde, sonst leer
     * @param fullId lange Aerox-ID, wenn sie eingegeben wurde, sonst leer
     */
    fun plan(existing: Contact?, myId: String, id: String, name: String, keyB64: String, verifiedNumber: String, now: Long, fullId: String = ""): Plan {
        if (id.equals(myId.trim(), ignoreCase = true)) return Plan.OwnId
        if (existing == null) {
            if (keyB64.isBlank() && fullId.isBlank()) return Plan.ShortId
            return Plan.Request(
                Contact(
                    id = now.toString(),
                    name = name.ifBlank { id },
                    trivorId = id,
                    publicKeyBase64 = keyB64,
                    lastMessage = Handshake.WAITING,
                    lastMessageTime = "Gerade eben",
                    isPending = true,
                    verifiedSafetyNumber = verifiedNumber,
                    fullId = fullId
                )
            )
        }
        // Lange ID und Schlüssel müssen zusammenpassen, egal in welcher Reihenfolge sie bekannt wurden.
        if (fullId.isNotBlank() && existing.fullId.isNotBlank() && fullId != existing.fullId) return Plan.KeyConflict
        val expected = existing.fullId.ifBlank { fullId }
        if (listOf(keyB64, existing.publicKeyBase64).any { it.isNotBlank() && !AeroxId.fits(expected, it) }) return Plan.KeyConflict
        if (keyB64.isNotBlank() && existing.publicKeyBase64.isNotBlank() && keyB64 != existing.publicKeyBase64) return Plan.KeyConflict
        val merged = existing.copy(
            name = if (existing.name == existing.trivorId) name.ifBlank { existing.name } else existing.name,
            publicKeyBase64 = existing.publicKeyBase64.ifBlank { keyB64 },
            verifiedSafetyNumber = verifiedNumber.ifBlank { existing.verifiedSafetyNumber },
            fullId = expected
        )
        val waitingForPeer = existing.isPending && existing.lastMessage.startsWith("Warte")
        val gone = existing.removedByPeer || !existing.isVerified
        if (!waitingForPeer && !gone) return Plan.Known(merged, incoming = existing.isPending)
        if (de.devteck.aeroxchat.network.WireId.isUnknown(merged)) return Plan.ShortId
        return Plan.Request(
            merged.copy(
                isVerified = true,
                removedByPeer = false,
                isPending = true,
                lastMessage = Handshake.WAITING,
                lastMessageTime = "Gerade eben"
            )
        )
    }
}
