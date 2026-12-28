package de.devteck.aeroxchat.util

import org.json.JSONObject

/**
 * Antwort mit Zitat auf der Leitung.
 *
 * Gesendet wird JSON: Das lesen auch ältere Fassungen der App. Die frühere Form "[TRIVOR_REPLY:Zitat]Text" haben
 * Empfänger bis 2.9.1 als unbekannte Steuernachricht verworfen. Gelesen werden beide Formen.
 */
object ReplyText {
    private const val OLD_PREFIX = "[TRIVOR_REPLY:"

    fun encode(text: String, quote: String): String = JSONObject().put("text", text).put("quote", quote).toString()

    /** Unbekannte Steuernachricht einer neueren Fassung, die nicht im Chat erscheinen soll. */
    fun isUnknownControl(payload: String): Boolean = payload.startsWith("[TRIVOR_") && !payload.startsWith(OLD_PREFIX)

    /** Text und Zitat (null: keine Antwort). */
    fun decode(payload: String): Pair<String, String?> {
        if (payload.startsWith(OLD_PREFIX)) {
            val content = payload.removePrefix(OLD_PREFIX)
            val end = content.indexOf(']')
            return if (end == -1) payload to null else content.substring(end + 1) to content.substring(0, end)
        }
        return try {
            val o = JSONObject(payload)
            o.optString("text", o.optString("message", payload)) to o.optString("quote", "").ifBlank { null }
        } catch (_: Exception) {
            payload to null
        }
    }
}
