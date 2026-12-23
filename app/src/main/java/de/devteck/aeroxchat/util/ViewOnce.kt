package de.devteck.aeroxchat.util

/**
 * Einmal ansehbare Medien: Bild oder Video, das der Empfänger genau einmal öffnen kann.
 *
 * Im Netz steht die Eigenschaft im Nachrichtentyp ("image_once", "video_once"). Der Typ ist Teil der
 * authentifizierten Daten der Ende-zu-Ende-Verschlüsselung, der Server kann ihn also nicht unbemerkt ändern.
 */
object ViewOnce {
    private const val SUFFIX = "_once"

    data class Wire(val base: String, val once: Boolean)

    /** Nachrichtentyp für das Netz: nur Bilder und Videos können "einmal" sein. */
    fun wireType(base: String, once: Boolean): String =
        if (once && (base == "image" || base == "video")) base + SUFFIX else base

    /** Zerlegt den Typ aus dem Netz. Unbekannte Typen und "text_once" o. Ä. zählen nicht als einmal. */
    fun parseWire(wire: String): Wire {
        if (wire.endsWith(SUFFIX)) {
            val base = wire.removeSuffix(SUFFIX)
            if (base == "image" || base == "video") return Wire(base, true)
        }
        return Wire(wire, false)
    }

    /** Text der Platzhalter-Blase im Chat. */
    fun label(msgType: String, isFromMe: Boolean, viewed: Boolean): String {
        val noun = if (msgType == "video") "Einmal-Video" else "Einmal-Foto"
        return when {
            viewed -> "$noun · geöffnet"
            isFromMe -> "$noun · gesendet"
            else -> "$noun · zum Öffnen tippen"
        }
    }

    /** Nur der Empfänger öffnet, und nur ein einziges Mal. */
    fun canOpen(isFromMe: Boolean, viewOnce: Boolean, viewed: Boolean, isDeleted: Boolean): Boolean =
        viewOnce && !isFromMe && !viewed && !isDeleted

    /** Steuernachricht, die der Empfänger nach dem Öffnen an den Absender schickt. */
    const val OPENED_PREFIX = "[TRIVOR_ONCE_OPENED:"

    fun openedText(messageId: String): String = "$OPENED_PREFIX$messageId]"

    /** Liest die Nachrichten-ID aus der Geöffnet-Meldung. Null, wenn sie ungültig ist (nur sichere Zeichen, höchstens 64). */
    fun parseOpened(text: String): String? {
        if (!text.startsWith(OPENED_PREFIX) || !text.endsWith("]")) return null
        val id = text.removePrefix(OPENED_PREFIX).removeSuffix("]").trim()
        return if (id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) id else null
    }
}
