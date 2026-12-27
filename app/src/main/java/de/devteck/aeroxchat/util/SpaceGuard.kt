package de.devteck.aeroxchat.util

import java.io.File

/** Die Nachricht steht nicht auf dem Gerät, meist weil der Speicher voll ist. Sie darf dann nicht als angekommen gelten. */
class NotStoredException(cause: Throwable? = null) : Exception("nicht gespeichert", cause)

/**
 * Freier Speicherplatz für den Empfang. Reicht er nicht, bleiben Nachrichten auf dem Server. Nachgesehen wird in länger
 * werdenden Abständen, damit nicht dieselben Daten laufend neu geladen werden, und sofort, sobald Platz frei geworden ist.
 */
class SpaceGuard(private val free: () -> Long, private val total: () -> Long) {
    constructor(dir: File) : this({ dir.usableSpace }, { dir.totalSpace })

    private val retry = LargeRetry()
    private var freeThen = 0L
    private var short = false

    /** Doppelt gerechnet: Gesperrt liegt die Nachricht erst im Briefkasten und beim Entpacken kurz an beiden Stellen. */
    fun enough(payload: Int): Boolean = total() <= 0L || free() >= RESERVE + 2L * payload

    @Synchronized
    fun failed(now: Long) {
        if (waits(now)) return
        short = true
        freeThen = free()
        retry.failed(now)
    }

    @Synchronized
    fun waits(now: Long): Boolean = retry.isPaused(now) && free() < freeThen + RESERVE / 2

    /** true: Bis eben fehlte Platz. */
    @Synchronized
    fun succeeded(): Boolean {
        val was = short
        short = false
        retry.succeeded()
        return was
    }

    val isShort: Boolean @Synchronized get() = short

    companion object {
        const val RESERVE = 10L * 1024 * 1024
    }
}
