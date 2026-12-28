package de.devteck.aeroxchat.ui.chat

import kotlin.math.pow

/** Rechnen für Sprachnachrichten. Reine Logik, damit sie ohne Gerät getestet werden kann. */
object VoiceLogic {
    /** So fein wird die Wellenform gespeichert. Gezeichnet werden je nach Breite weniger Balken. */
    const val BUCKETS = 96
    const val FLOOR = 0.06f

    private val SPEEDS = floatArrayOf(1f, 1.5f, 2f)

    fun nextSpeed(now: Float): Float = SPEEDS.firstOrNull { it > now + 0.01f } ?: SPEEDS[0]

    fun speedLabel(speed: Float): String =
        (if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString().replace('.', ',')) + "×"

    fun time(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** Position in der Nachricht zu einer Stelle auf der Wellenform (0 = Anfang, 1 = Ende). */
    fun positionAt(fraction: Float, durationMs: Long): Long =
        if (fraction.isNaN() || durationMs <= 0L) 0L else (fraction.coerceIn(0f, 1f).toDouble() * durationMs).toLong()

    fun fraction(positionMs: Long, durationMs: Long): Float =
        if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /**
     * Macht aus gemessenen Lautstärken Balkenhöhen von [FLOOR] bis 1. Leise Aufnahmen werden angehoben, Stille bleibt flach.
     * Negative Werte heißen „nicht gemessen“ und übernehmen den Nachbarn.
     */
    fun normalize(raw: FloatArray): FloatArray {
        val out = FloatArray(raw.size)
        var last = raw.firstOrNull { it >= 0f } ?: 0f
        for (i in raw.indices) {
            if (raw[i] >= 0f) last = raw[i]
            out[i] = last
        }
        val max = out.maxOrNull() ?: 0f
        for (i in out.indices) out[i] = if (max < 0.004f) FLOOR else (out[i] / max).pow(0.75f).coerceIn(FLOOR, 1f)
        return out
    }

    /** Passt die Wellenform an die Zahl der Balken an. Beim Verkleinern zählt der lauteste Wert. */
    fun resample(values: FloatArray, count: Int): FloatArray {
        if (count <= 0) return FloatArray(0)
        if (values.isEmpty()) return FloatArray(count) { FLOOR }
        return FloatArray(count) { i ->
            val from = (i.toLong() * values.size / count).toInt()
            val to = ((i + 1L) * values.size / count).toInt().coerceIn(from + 1, maxOf(values.size, from + 1))
            var m = 0f
            for (k in from until minOf(to, values.size)) m = maxOf(m, values[k])
            m
        }
    }

    /** Lautstärke des Mikrofons (0 bis 32767) als Balkenhöhe. */
    fun level(amplitude: Int): Float = (amplitude.coerceIn(0, 32767) / 32767f).pow(0.55f).coerceIn(FLOOR, 1f)

    /** Was nach dem Loslassen des Mikrofon-Knopfs passiert. */
    enum class Release { HANDS_FREE, SEND, CANCEL }

    /** Kurzes Antippen nimmt freihändig weiter auf, Halten sendet beim Loslassen, nach links wischen verwirft. */
    fun release(heldMs: Long, dragLeft: Float, cancelAt: Float): Release = when {
        dragLeft >= cancelAt -> Release.CANCEL
        heldMs < HOLD_MS -> Release.HANDS_FREE
        else -> Release.SEND
    }

    const val HOLD_MS = 500L
}
