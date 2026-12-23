package de.devteck.aeroxchat.util

/** Regeln für selbstlöschende Nachrichten (reine Funktionen, per Unit-Test geprüft). */
object Disappearing {
    const val SECOND_MS = 1000L
    const val MINUTE_MS = 60 * SECOND_MS
    const val HOUR_MS = 60 * MINUTE_MS
    const val DAY_MS = 24 * HOUR_MS
    const val WEEK_MS = 7 * DAY_MS

    /** 0 = aus. */
    val OPTIONS = listOf(0L, 10 * SECOND_MS, MINUTE_MS, 5 * MINUTE_MS, HOUR_MS, DAY_MS, WEEK_MS)

    fun isValid(ms: Long): Boolean = ms in OPTIONS

    fun label(ms: Long): String = when (ms) {
        0L -> "Aus"
        10 * SECOND_MS -> "10 Sekunden"
        MINUTE_MS -> "1 Minute"
        5 * MINUTE_MS -> "5 Minuten"
        HOUR_MS -> "1 Stunde"
        DAY_MS -> "1 Tag"
        WEEK_MS -> "1 Woche"
        else -> "Unbekannt"
    }

    /** Zeitpunkt, an dem eine neue Nachricht verschwindet. 0 = nie. */
    fun expiresAt(createdAt: Long, afterMs: Long): Long = if (afterMs > 0L) createdAt + afterMs else 0L

    fun isExpired(expiresAt: Long, now: Long): Boolean = expiresAt > 0L && expiresAt <= now

    const val CONTROL_PREFIX = "[TRIVOR_DISAPPEAR:"

    const val READ_PREFIX = "[TRIVOR_READ:"

    fun readReceiptText(ids: List<String>): String = READ_PREFIX + ids.joinToString(",") + "]"

    /** Liest die Nachrichten-IDs aus einer Lesebestätigung (nur sichere Zeichen, höchstens 50). */
    fun parseReadReceipt(text: String): Set<String> {
        if (!text.startsWith(READ_PREFIX) || !text.endsWith("]")) return emptySet()
        return text.removePrefix(READ_PREFIX).removeSuffix("]").split(",")
            .map { it.trim() }.filter { it.isNotEmpty() && it.length <= 64 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
            .take(50).toSet()
    }

    fun controlText(ms: Long): String = "$CONTROL_PREFIX$ms]"

    /** Liest die Zeit aus einer Steuernachricht. Null, wenn sie ungültig ist. */
    /** Restzeit als Text: "8 s", "4:05 min", "3 Std", "2 Tage". */
    fun remainingLabel(expiresAt: Long, now: Long): String {
        val left = (expiresAt - now).coerceAtLeast(0L)
        val s = (left + 999) / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60}:${(s % 60).toString().padStart(2, '0')} min"
            s < 86_400 -> "${(s + 3599) / 3600} Std"
            else -> "${(s + 86_399) / 86_400} Tage"
        }
    }

    fun parseControl(text: String): Long? {
        if (!text.startsWith(CONTROL_PREFIX) || !text.endsWith("]")) return null
        val ms = text.removePrefix(CONTROL_PREFIX).removeSuffix("]").trim().toLongOrNull() ?: return null
        return if (isValid(ms)) ms else null
    }
}
