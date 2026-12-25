package de.devteck.aeroxchat.model

import org.json.JSONObject

/** Stand einer Kontaktaufnahme ohne lesbare Absenderangabe (siehe util/Intros). Verschwindet, sobald der Zustellausweis da ist. */
data class Intro(
    /** Zufallszahl der eigenen Anfrage, 0 = keine gestellt. */
    val myRef: Long = 0L,
    /** Zufallszahl der Anfrage des Kontakts, 0 = keine bekommen. */
    val peerRef: Long = 0L,
    /** Anfrage des Kontakts angenommen, sein Zustellausweis fehlt noch. */
    val accepted: Boolean = false,
    /** Einladung des Kontakts in Kurzform (siehe Invitation). */
    val invite: String = "",
    /** Aus seiner Anfrage: Startpaket und Empfangsschlüssel, gebraucht beim Annehmen. */
    val bundle: String = "",
    val keys: String = "",
    /** Aus seiner Anfrage: sein Zustellausweis, falls seine Version ihn schon mitschickt. */
    val pass: String = "",
    /** Letzter erfolgreicher Versand und Zahl der Wiederholungen. */
    val sentAt: Long = 0L,
    val tries: Int = 0,
    /** Welche eigene Einladung in der Anfrage stand. */
    val replyId: Long = 0L,
    /** Der Server nimmt die Einladung des Kontakts nicht mehr an. */
    val dead: Boolean = false
) {
    fun toJson(): String = JSONObject().put("my", myRef).put("peer", peerRef).put("ok", accepted).put("inv", invite).put("bundle", bundle)
        .put("keys", keys).put("pass", pass).put("at", sentAt).put("n", tries).put("reply", replyId).put("dead", dead).toString()

    companion object {
        fun fromJson(text: String): Intro? = if (text.isBlank()) null else try {
            JSONObject(text).run {
                Intro(getLong("my"), getLong("peer"), getBoolean("ok"), getString("inv"), getString("bundle"), getString("keys"), optString("pass"),
                    getLong("at"), getInt("n"), getLong("reply"), getBoolean("dead"))
            }
        } catch (_: Exception) {
            null
        }
    }
}
