package de.devteck.aeroxchat.tor

import android.net.LocalSocket
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Vorrat an fertigen Verbindungen. Jede wird höchstens einmal herausgegeben. Ohne Android-Klassen, per Unit-Test geprüft. */
internal class ReadyPool<T : Any>(
    private val size: Int,
    private val maxAgeMs: () -> Long,
    private val now: () -> Long,
    private val alive: (T) -> Boolean,
    private val close: (T) -> Unit
) {
    private class Item<T>(val value: T, val until: Long)

    private val items = ArrayDeque<Item<T>>()
    private var filling = 0
    private var generation = 0

    @Synchronized
    fun take(): T? {
        prune()
        return items.removeFirstOrNull()?.value
    }

    /** Kennung für [done], oder null, wenn genug bereitliegt oder schon entsteht. */
    @Synchronized
    fun begin(): Int? {
        prune()
        if (items.size + filling >= size) return null
        filling++
        return generation
    }

    /** [value] = null: hat nicht geklappt. Was vor einem [clear] begonnen wurde, zählt nicht mehr. */
    @Synchronized
    fun done(ticket: Int, value: T?) {
        if (ticket != generation) {
            value?.let(close)
            return
        }
        filling--
        value?.let { items.add(Item(it, now() + maxAgeMs())) }
    }

    @Synchronized
    fun clear() {
        generation++
        filling = 0
        items.forEach { close(it.value) }
        items.clear()
    }

    private fun prune() {
        val t = now()
        items.filter { t >= it.until || !alive(it.value) }.forEach {
            items.remove(it)
            close(it.value)
        }
    }
}

/**
 * Hält fertige Wege zum Server bereit, solange die App offen ist. Der Aufbau dauert mehrere Sekunden und soll nicht erst
 * beginnen, wenn jemand auf Senden tippt. Über jeden Weg geht weiterhin nur eine Nachricht, danach ist er verbraucht.
 */
object TorPaths {
    private const val SIZE = 2
    private const val CONNECT_MS = 20_000
    private const val TICK_MS = 15_000L

    /** Kamera und Dateiauswahl schicken die App kurz in den Hintergrund: Die Wege sollen danach noch da sein. */
    private const val LINGER_MS = 2L * 60 * 1000

    private val random = SecureRandom()
    private val pool = ReadyPool<LocalSocket>(
        SIZE,
        maxAgeMs = { 180_000L + random.nextInt(60_000) },
        now = SystemClock::elapsedRealtime,
        alive = ::isOpen,
        close = ::shut
    )
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "tor-vorrat").apply { isDaemon = true } }
    private var tick: ScheduledFuture<*>? = null
    private var until = 0L

    @Synchronized
    fun foreground(on: Boolean) {
        until = if (on) Long.MAX_VALUE else SystemClock.elapsedRealtime() + LINGER_MS
        if (on && tick == null) tick = timer.scheduleWithFixedDelay({ keep() }, 0, TICK_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun keep() {
        if (SystemClock.elapsedRealtime() < until) return fill()
        tick?.cancel(false)
        tick = null
        pool.clear()
    }

    /** Ein fertiger, noch unbenutzter Weg, falls einer da ist. */
    internal fun take(): LocalSocket? = pool.take().also { fill() }

    /** Bisherige Wege sind wertlos (Netzwechsel, Tor neu angesetzt oder aus). */
    fun drop() {
        pool.clear()
        fill()
    }

    @Synchronized
    private fun fill() {
        if (tick == null || !usable()) return
        while (true) {
            val ticket = pool.begin() ?: return
            // Zufällig versetzt: Sonst ließe der Zeitpunkt darauf schließen, welche Wege zum selben Handy gehören.
            val wait = 500L + random.nextInt(3_000)
            thread(name = "tor-vorrat-weg", isDaemon = true) {
                val s = try {
                    Thread.sleep(wait)
                    if (usable()) connectPath(CONNECT_MS * Tor.patience()).also { Tor.worked() } else null
                } catch (_: Exception) {
                    null
                }
                pool.done(ticket, s)
            }
        }
    }

    /** Der Vorrat startet Tor nie selbst, sonst liefe es nach dem Notfall-Löschen wieder an. */
    private fun usable(): Boolean = Tor.isStarted() && Tor.inUse() && Tor.hasNetwork()

    /** Der Server spricht nie zuerst: Gibt es etwas zu lesen, ist es das Ende der Verbindung. */
    private fun isOpen(s: LocalSocket): Boolean = try {
        Os.poll(arrayOf(StructPollfd().apply { fd = s.fileDescriptor; events = OsConstants.POLLIN.toShort() }), 0) == 0
    } catch (_: Exception) {
        false
    }
}
