package de.devteck.aeroxchat.util

/**
 * Teilt Kontakten verschlüsselt mit, welche Formate diese App lesen kann. Vorher bekommt ein Kontakt das ältere.
 *
 * Gesendet wird als Antwort auf eine Nachricht im älteren Format, höchstens einmal am Tag je Kontakt. Geht die
 * Mitteilung verloren, kommt sie dadurch von selbst wieder. Ältere Versionen ignorieren sie.
 */
object Caps {
    const val PREFIX = "[TRIVOR_CAPS:"
    private const val AX4 = 4
    private const val AX5 = 5
    private const val GAP_MS = 24L * 60 * 60 * 1000

    fun text(): String = "$PREFIX$AX5]"

    private fun level(text: String): Int =
        if (text.startsWith(PREFIX) && text.endsWith("]")) text.substring(PREFIX.length, text.length - 1).toIntOrNull() ?: 0 else 0

    fun readsV4(text: String): Boolean = level(text) >= AX4

    fun readsV5(text: String): Boolean = level(text) >= AX5

    /** lastSentAt > now: Uhr wurde zurückgestellt, dann nicht ewig warten. */
    fun isDue(lastSentAt: Long, now: Long): Boolean = lastSentAt > now || now - lastSentAt >= GAP_MS
}
