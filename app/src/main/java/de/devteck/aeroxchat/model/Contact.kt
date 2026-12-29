package de.devteck.aeroxchat.model

data class Contact(
    val id: String,
    val name: String,
    val trivorId: String,
    val publicKeyBase64: String,
    val isVerified: Boolean = true,
    val lastMessage: String = "",
    val lastMessageTime: String = "",
    val isPending: Boolean = false,
    val avatarPath: String? = null,
    val unreadCount: Int = 0,
    val isPinned: Boolean = false,
    val pinnedTimestamp: Long = 0L,
    val note: String = "",
    /** Selbstlöschende Nachrichten in diesem Chat: 0 = aus, sonst Dauer in Millisekunden. */
    val disappearAfterMs: Long = 0L,
    /** Verschlüsselungsschlüssel des Kontakts (X.509, Base64). Leer = Schlüsselaustausch steht noch aus. */
    val encPublicKeyBase64: String = "",
    /** Aktueller rotierender Empfangsschlüssel des Kontakts (X.509, Base64) und seine Nummer (= Erstellzeit). Siehe PreKeys. */
    val preKeyBase64: String = "",
    val preKeyId: Long = 0L,
    /** Der Kontakt hat dich aus seiner Liste entfernt. Der Chat bleibt lesbar, Senden ist nicht mehr möglich. */
    val removedByPeer: Boolean = false,
    /** Sicherheitsnummer, die du als verglichen markiert hast. Weicht sie von der aktuellen ab, gilt der Kontakt wieder als nicht verglichen. */
    val verifiedSafetyNumber: String = "",
    /** Anfrage angenommen, eigenes Profil noch nicht geschickt: folgt, sobald das Profil des Kontakts da ist. */
    val profileOwed: Boolean = false,
    /** Die App des Kontakts hat schon eine Empfangsbestätigung geschickt: unbestätigte Nachrichten erneut senden. */
    val sendsReceipts: Boolean = false,
    /** Die App des Kontakts kann das aufgefüllte Format AX4 lesen. */
    val readsV4: Boolean = false,
    /** Wann dem Kontakt zuletzt mitgeteilt wurde, welche Formate diese App lesen kann (siehe Caps). */
    val capsSentAt: Long = 0L,
    /** Die App des Kontakts kann AX5 (Schlüssel je Nachricht, siehe Ratchet). */
    val readsV5: Boolean = false,
    /** Mit diesem Kontakt lief AX5 schon: nie mehr auf ein älteres Format zurückfallen. */
    val ratchet: Boolean = false,
    /** Der Kontakt hat schon einen Zustellausweis geschickt: nie mehr mit offener Absenderangabe senden (siehe Passes). */
    val sealedSender: Boolean = false,
    /** Zustellausweis des Kontakts. passId 0: gerade keiner, ein neuer ist angefragt. */
    val passId: Long = 0L,
    val passSig: String = "",
    val passKeyBase64: String = "",
    val passSecretBase64: String = "",
    /** Welchen eigenen Ausweis der Kontakt zuletzt bekommen und bestätigt hat. */
    val passSentId: Long = 0L,
    val passSentAt: Long = 0L,
    val passAckedId: Long = 0L,
    /** Laufende Kontaktaufnahme ohne lesbare Absenderangabe. */
    val intro: Intro? = null,
    /** Dieser bestehende Kontakt hat eine neue Anfrage geschickt. Bis zur Annahme bleibt alles, wie es ist. */
    val restartAsked: Boolean = false,
    /** Lange Aerox-ID, mit der du diesen Kontakt hinzugefügt hast oder mit der er sich zuerst gemeldet hat, sonst leer. Nur ein Schlüssel, der dazu passt, wird angenommen. */
    val fullId: String = "",
    /** Schlüssel für Anrufe. null: noch keiner erzeugt. */
    val call: de.devteck.aeroxchat.call.CallKey? = null
)
