package de.devteck.aeroxchat.util

/**
 * Was die App über Sprachnachrichten im Arbeitsspeicher hält: die Wellenformen und die laufende Wiedergabe.
 * Nichts davon kommt auf den Speicher des Handys. Beim Sperren und Löschen räumt [clear] alles weg.
 */
object VoiceMemory {
    /** [peaks]: Lautstärke von 0 bis 1 über die ganze Länge. */
    class Wave(val peaks: FloatArray, val durationMs: Long)

    private const val MAX = 200

    private val waves = object : LinkedHashMap<String, Wave>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Wave>?): Boolean = size > MAX
    }

    /** Hält die Wiedergabe an und gibt den Ton frei. */
    @Volatile
    var onClear: (() -> Unit)? = null

    fun get(id: String): Wave? = synchronized(waves) { waves[id] }

    fun put(id: String, wave: Wave) {
        synchronized(waves) { waves[id] = wave }
    }

    fun clear() {
        synchronized(waves) { waves.clear() }
        onClear?.invoke()
    }
}
