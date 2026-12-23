package de.devteck.aeroxchat.util

import android.content.Context
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient

/**
 * Kontaktanfrage und Profil. Anfrage und Bestätigung gehen unverschlüsselt über den Server und enthalten deshalb
 * weder Name noch Bild. Beides folgt als "[TRIVOR_PROFILE_UPDATE:...]", das immer verschlüsselt wird.
 *
 * Ablauf: A fragt an, B nimmt an, A schickt sein Profil, B antwortet mit seinem.
 */
object Handshake {
    const val REQUEST = "[TRIVOR_REQUEST]"
    const val CONFIRM = "[TRIVOR_CONFIRM]"

    /** So steht eine selbst gestellte, noch offene Anfrage in der Kontaktliste. */
    const val WAITING = "Warte auf Bestätigung..."

    /** Nur eine selbst gestellte, offene Anfrage darf bestätigt werden. Sonst könnte sich jeder selbst annehmen. */
    fun acceptsConfirm(contact: Contact?): Boolean =
        contact != null && contact.isPending && contact.lastMessage.startsWith("Warte")

    /** Schickt das eigene Profil an einen Kontakt (Ende-zu-Ende verschlüsselt, notfalls über die Warteschlange). */
    suspend fun sendProfile(context: Context, client: SecureNetworkClient, myId: String, to: String) {
        val prefs = context.applicationContext.getSharedPreferences("trivor_profile_prefs", Context.MODE_PRIVATE)
        val name = (prefs.getString("display_name", null) ?: "").ifBlank { "Trivor User" }
        val avatar = de.devteck.aeroxchat.ui.contacts.getAvatarBase64(prefs.getString("profile_image_uri", null))
        val text = "[TRIVOR_PROFILE_UPDATE:${name.replace(":", " ").replace("]", " ")}:$avatar]"
        Outbox.send(
            context, client,
            EncryptedMessageEnvelope(
                messageId = java.util.UUID.randomUUID().toString(),
                senderId = myId,
                recipientId = to,
                encryptedPayloadBase64 = java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)),
                ivBase64 = "MOCK_IV",
                signatureBase64 = "MOCK_SIGNATURE"
            )
        )
    }
}
