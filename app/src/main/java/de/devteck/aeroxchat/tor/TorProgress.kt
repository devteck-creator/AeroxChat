package de.devteck.aeroxchat.tor

/** Misst, wie lange ein Aufbau dauert. Ohne Android-Klassen, per Unit-Test geprüft. */
internal class Stopwatch {
    private var since = 0L
    private var took = -1L

    /** Ein Aufbau beginnt. Läuft schon einer, zählt der von vorn. */
    @Synchronized
    fun begin(now: Long) {
        since = now
        took = -1L
    }

    /** Fertig. Jede weitere Meldung ändert nichts mehr. */
    @Synchronized
    fun done(now: Long) { if (took < 0) took = (now - since).coerceAtLeast(0L) }

    @Synchronized
    fun isDone(): Boolean = took >= 0

    /** Bisherige Dauer, nach dem Ende die gesamte. */
    @Synchronized
    fun seconds(now: Long): Long = (if (took >= 0) took else (now - since).coerceAtLeast(0L)) / 1_000
}

/** Stand des Verbindungsaufbaus über Tor, für die Anzeige. [percent] zählt nur bei [Phase.STARTING]. */
data class TorProgress(val phase: Phase, val percent: Int = 0, val seconds: Long = 0L, val receiving: Boolean = false, val way: TorWay = TorWay.DIRECT) {
    enum class Phase { OFF, NO_NETWORK, STARTING, CONNECTING, READY }

    val waiting: Boolean get() = phase == Phase.STARTING || phase == Phase.CONNECTING

    fun title(): String = when (phase) {
        Phase.OFF -> "Tor ist aus"
        Phase.NO_NETWORK -> "Kein Netz"
        Phase.STARTING -> (if (way == TorWay.DIRECT) "Tor startet" else "Tor startet über eine Bridge") + " … $percent %"
        Phase.CONNECTING -> "Weg zum Server wird aufgebaut …"
        Phase.READY -> if (receiving) "Verbunden" else "Bereit zum Senden"
    }

    fun detail(): String = when (phase) {
        Phase.OFF -> "Der Server sieht deine IP-Adresse."
        Phase.NO_NETWORK -> "Tor verbindet sich, sobald wieder ein Netz da ist."
        Phase.STARTING, Phase.CONNECTING -> "Seit ${time(seconds)}. " +
            if (way != TorWay.DIRECT) "Über eine Bridge (${way.label}) kann es ein bis zwei Minuten dauern."
            else if (seconds < USUAL_S) "Meist dauert es unter $USUAL_S Sekunden." else "Das dauert länger als üblich, zum Beispiel beim ersten Mal oder in schwachem Netz."
        Phase.READY -> "Aufbau hat ${time(seconds)} gedauert." + if (way == TorWay.DIRECT) "" else " Läuft über eine Bridge (${way.label})."
    }

    companion object {
        const val USUAL_S = 20L

        fun time(s: Long): String = when {
            s < 1 -> "unter 1 s"
            s < 60 -> "$s s"
            s < 3_600 -> "${s / 60} min ${s % 60} s"
            else -> "über ${s / 3_600} h"
        }
    }
}
