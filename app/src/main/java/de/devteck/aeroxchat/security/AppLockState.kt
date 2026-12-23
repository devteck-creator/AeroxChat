package de.devteck.aeroxchat.security

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Prozessweiter Sperrzustand. Überlebt Drehen des Geräts (Activity-Neustart),
 * sperrt aber nach einer Zeit im Hintergrund wieder.
 */
object AppLockState {
    const val RELOCK_AFTER_MS = 30_000L

    /** Aktuelle Sperrzeit, aus den Einstellungen gesetzt. */
    @Volatile
    var relockAfterMs: Long = RELOCK_AFTER_MS

    /** So lange darf eine selbst geöffnete Kamera oder Dateiauswahl dauern, ohne dass gesperrt wird. */
    const val AWAIT_RESULT_MS = 5 * 60_000L

    private var awaitingResult = false

    var unlocked by mutableStateOf(false)
    private var initialized = false
    private var stoppedAt = 0L

    fun onCreate(hasPin: Boolean) {
        if (!initialized) {
            initialized = true
            unlocked = !hasPin
        }
    }

    fun onStop(isChangingConfigurations: Boolean) {
        if (!isChangingConfigurations) stoppedAt = SystemClock.elapsedRealtime()
    }

    fun onStart(hasPin: Boolean) {
        if (hasPin && unlocked && stoppedAt > 0L &&
            SystemClock.elapsedRealtime() - stoppedAt >= if (awaitingResult) maxOf(relockAfterMs, AWAIT_RESULT_MS) else relockAfterMs
        ) {
            unlocked = false
        }
        stoppedAt = 0L
        awaitingResult = false
    }

    /** Die App hat selbst Kamera oder Dateiauswahl geöffnet und wartet auf das Ergebnis. */
    fun expectResult() {
        awaitingResult = true
    }
}
