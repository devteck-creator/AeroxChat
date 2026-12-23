package de.devteck.aeroxchat.security

/**
 * Regeln für die Notfall-PIN. Reine JVM-Klasse, damit sie ohne Gerät getestet werden kann.
 * Die Notfall-PIN wird am Sperrbildschirm eingegeben wie die normale PIN, löscht aber sofort alle Daten.
 */
object EmergencyPin {
    /** Gibt einen Hinweistext zurück, wenn die PIN nicht erlaubt ist, sonst null. */
    fun validate(newPin: String, normalPinLength: Int, sameAsNormalPin: Boolean): String? = when {
        normalPinLength <= 0 -> "Richte zuerst eine App-PIN ein."
        newPin.length != normalPinLength || !newPin.all { it in '0'..'9' } ->
            "Die Notfall-PIN muss genau $normalPinLength Ziffern lang sein, wie deine normale PIN."
        sameAsNormalPin -> "Die Notfall-PIN muss sich von deiner normalen PIN unterscheiden."
        else -> null
    }
}
