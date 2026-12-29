package de.devteck.aeroxchat.call

import java.util.TreeMap

/**
 * Gleicht schwankende Laufzeiten aus. Pakete warten so lange, dass fast alle rechtzeitig da sind, und nicht länger.
 * Kommt eines zu spät, entsteht eine Pause und das Gespräch läuft danach weiter, statt etwas zu verschlucken.
 * Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal class PlayBuffer(private val stepMs: Int = CallPacket.STEP_MS) {
    private val waiting = TreeMap<Int, CallPacket>()
    private var next = -1

    /** Ankunft minus Sendezeit der letzten Pakete. Die Uhren der Handys müssen dafür nicht gleich gehen. */
    private val offsets = LongArray(WINDOW)
    private var count = 0
    private var base = 0L
    private var arrived = 0L

    /** So viel Vorlauf braucht dieser Weg gerade. */
    var targetMs = START_MS
        private set

    @Synchronized
    fun put(seq: Int, packet: CallPacket, now: Long) {
        val offset = now - seq.toLong() * stepMs
        base = if (count == 0) offset else minOf(base, offset)
        // Nach einem Stocken kommt vieles auf einmal an. Das zählt als ein Ereignis, sonst bliebe die Verzögerung lange hoch.
        if (count == 0 || now - arrived >= stepMs / 2) {
            offsets[count++ % WINDOW] = offset
            if (count % 8 == 0) measure()
        }
        arrived = now
        if (next >= 0 && seq < next) return // zu spät
        waiting[seq] = packet
    }

    private fun measure() {
        val sorted = offsets.copyOf(minOf(count, WINDOW)).apply { sort() }
        base = sorted[0]
        val late = sorted[(sorted.size - 1) * 98 / 100] - base
        targetMs = (late + SPARE_MS).coerceIn(MIN_MS, MAX_MS).toInt()
    }

    private fun delay(now: Long) = now - (base + next.toLong() * stepMs)

    /**
     * Nächstes Paket oder null, solange es noch nicht so weit ist. [passed]: Bis zu dieser Nummer haben alle bestehenden Wege
     * geliefert. Was darunter fehlt, kommt nicht mehr.
     */
    @Synchronized
    fun take(now: Long, passed: Int): CallPacket? {
        if (waiting.isEmpty()) return null
        if (next < 0) {
            val first = waiting.firstKey()
            if (now - (base + first.toLong() * stepMs) < targetMs) return null
            next = first
        }
        // Nach einem langen Aussetzer kommt alles auf einmal. Niemand will dann sekundenlang hinterherhören.
        if (delay(now) > targetMs + JUMP_MS) {
            val to = ((now - base - targetMs) / stepMs).toInt()
            while (waiting.isNotEmpty() && waiting.firstKey() < to && waiting.size > 1) waiting.pollFirstEntry()
            next = waiting.firstKey()
        }
        val first = waiting.firstKey()
        if (first > next) {
            if (passed <= next && waiting.size * stepMs < GIVE_UP_MS) return null
            next = first
        }
        next++
        return waiting.pollFirstEntry()!!.value
    }

    /** Größer als 0: Es wartet mehr als nötig. Kleiner: Der Vorlauf ist zu knapp. */
    @Synchronized
    fun surplusMs(now: Long): Int = if (next < 0) 0 else (delay(now) - targetMs).coerceIn(-MAX_MS, 100_000L).toInt()

    companion object {
        private const val WINDOW = 256 // gut 15 Sekunden
        const val START_MS = 240
        private const val SPARE_MS = 60L
        private const val MIN_MS = 120L
        private const val MAX_MS = 1_200L
        private const val JUMP_MS = 1_200
        private const val GIVE_UP_MS = 900
    }
}
