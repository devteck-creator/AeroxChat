package de.devteck.aeroxchat.security

/** Regeln für falsch eingegebene App-PINs (reine Funktionen, per Unit-Test geprüft). */
object PinAttemptPolicy {
    /** Beim 7. falschen Versuch wird alles auf dem Gerät gelöscht. */
    const val MAX_ATTEMPTS = 7

    fun shouldWipe(attempts: Int): Boolean = attempts >= MAX_ATTEMPTS

    /** Wartezeit nach dem [attempts]-ten falschen Versuch in Sekunden (0 = keine). */
    fun cooldownSeconds(attempts: Int): Long = when (attempts) {
        3 -> 30L
        4 -> 60L
        5 -> 120L
        6 -> 300L
        else -> 0L
    }
}
