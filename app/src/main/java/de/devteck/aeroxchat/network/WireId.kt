package de.devteck.aeroxchat.network

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.model.Contact
import java.security.PublicKey

/**
 * Übersetzt zwischen der App und dem Server: Auf der Leitung steht ab 2.6.0 die lange Aerox-ID, denn zu ihr lässt sich kein
 * zweiter Schlüssel finden. In der App bleibt die kurze Form der Name eines Kontakts, siehe docs/long-id.md.
 */
internal object WireId {
    /** Die eigene Adresse. Passt der Schlüssel nicht zu [shortId], bleibt sie, wie sie ist. */
    fun own(shortId: String, key: PublicKey? = CryptoManager.getKeyPair()?.public): String =
        key?.let { AeroxId.fullFromPublicKeyBytes(it.encoded) }?.takeIf { AeroxId.short(it).equals(shortId.trim(), ignoreCase = true) } ?: shortId

    /** Die Adresse eines Kontakts: lang, sobald sein Schlüssel oder seine lange ID bekannt ist. */
    fun of(contact: Contact?, id: String): String = contact?.let(AeroxId::shown) ?: id

    /** Ausweis und Einladung enthalten den ganzen Schlüssel des Empfängers. */
    fun fromPass(pass: String, id: String): String = AeroxId.full(pass.split(".").getOrNull(1).orEmpty()).ifBlank { id }

    /** Absender einer angekommenen Nachricht. */
    fun incoming(id: String): String = if (AeroxId.isFull(id)) AeroxId.short(id) else id
}
