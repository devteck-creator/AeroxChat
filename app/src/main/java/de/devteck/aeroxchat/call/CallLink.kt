package de.devteck.aeroxchat.call

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Eine Verbindung zum anderen Handy. [close] muss auch wartendes Lesen und Schreiben beenden. */
internal class Wire(val input: InputStream, val output: OutputStream, private val closer: () -> Unit) : Closeable {
    override fun close() = closer()
}

/**
 * Die Wege eines Gesprächs. Jedes Paket geht über alle, das schnellste Exemplar zählt: Einzelne Wege stocken
 * manchmal sekundenlang, selten zwei zugleich. Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal class CallLink(
    private val onPacket: (seq: Int, packet: CallPacket) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private inner class Path(val wire: Wire, val session: CallSession) {
        val queue = ArrayBlockingQueue<ByteArray>(QUEUE)
        val since = now()
        @Volatile var heard = since
        @Volatile var last = -1
        @Volatile var lagMs = 0.0
        @Volatile var slowSince = 0L
        @Volatile var open = true

        fun close() {
            open = false
            synchronized(paths) { paths.remove(this) }
            wire.close()
        }
    }

    private val paths = ArrayList<Path>()
    private var nextSeq = 0

    // Merkt sich die letzten Nummern samt Ankunft, um doppelte zu erkennen und die Wege zu vergleichen.
    private val seen = IntArray(MEMORY) { -1 }
    private val seenAt = LongArray(MEMORY)
    private var highest = -1

    @Volatile
    var heardAt = 0L
        private set
    @Volatile
    private var closed = false

    val count: Int get() = synchronized(paths) { paths.size }

    /** Bis hierhin haben alle bestehenden Wege geliefert. */
    fun passed(): Int = synchronized(paths) { paths.minOfOrNull { it.last } ?: Int.MAX_VALUE }

    /** Übernimmt eine Verbindung, auf der sich beide Seiten schon ausgewiesen haben, und liest, bis sie endet. */
    fun run(wire: Wire, session: CallSession) {
        val path = Path(wire, session)
        val full = synchronized(paths) { closed || paths.size >= MAX_PATHS || !paths.add(path) }
        if (full) return wire.close()
        thread(name = "anruf-senden", isDaemon = true) {
            try {
                while (path.open) {
                    wire.output.write(path.queue.poll(1, TimeUnit.SECONDS) ?: continue)
                    wire.output.flush()
                }
            } catch (_: IOException) {
            }
            path.close()
        }
        try {
            val input = DataInputStream(wire.input)
            while (path.open) receive(path, ByteArray(CallCrypto.FRAME).also { input.readFully(it) })
        } catch (_: IOException) {
        } finally {
            path.close()
        }
    }

    private fun receive(path: Path, frame: ByteArray) {
        val seq = CallSession.seq(frame)
        val t = now()
        val first = synchronized(seen) { if (seq >= 0 && seen[seq % MEMORY] == seq) seenAt[seq % MEMORY] else -1L }
        if (first < 0) {
            // Älter als alles, was wir uns merken: vor langer Zeit stecken geblieben, zählt nur noch als Lebenszeichen.
            val old = synchronized(seen) { seq < 0 || seq <= highest - MEMORY }
            if (!old) {
                val packet = CallPacket.decode(path.session.open(frame) ?: return path.close()) ?: return
                val fresh = synchronized(seen) {
                    val i = seq % MEMORY
                    (seen[i] != seq).also { if (it) { seen[i] = seq; seenAt[i] = t; highest = maxOf(highest, seq) } }
                }
                if (fresh) onPacket(seq, packet)
            }
        }
        path.heard = t
        path.last = seq
        heardAt = t
        path.lagMs += ((if (first < 0) 0L else t - first) - path.lagMs) / 16
        path.slowSince = if (path.lagMs < SLOW_MS) 0L else if (path.slowSince == 0L) t else path.slowSince
    }

    /** Verschlüsselt ein Paket einmal und gibt es auf alle Wege. Stockt einer, verwirft er sein ältestes. */
    fun send(packet: CallPacket) {
        val (targets, seq) = synchronized(paths) {
            // Die Nummer steht für die Zeit und läuft auch ohne Weg weiter. Sonst hielte der andere danach alles für verspätet.
            paths.toList() to nextSeq++
        }
        if (targets.isEmpty()) return
        val plain = packet.encode()
        // Meist gehören alle Wege zu demselben Schlüssel. Kam der Anruf über Tor und über den Server an, können es zwei sein.
        val frames = HashMap<CallSession, ByteArray>(2)
        targets.forEach { p ->
            val frame = frames.getOrPut(p.session) { p.session.seal(seq, plain) }
            while (!p.queue.offer(frame)) p.queue.poll()
        }
    }

    /** Schließt Wege, auf denen nichts mehr kommt. */
    fun prune() {
        val t = now()
        synchronized(paths) { paths.filter { t - it.heard > SILENT_MS } }.forEach { it.close() }
    }

    /** Ein Weg hinkt dem anderen dauerhaft hinterher und nützt nichts. */
    fun hasSlowPath(): Boolean = synchronized(paths) { paths.size > 1 && paths.any { it.isSlow() } }

    /**
     * Schließt den langsamsten Weg, wenn genug andere da sind. [spare]: Auch einen guten, sobald sich alle eine Weile bewährt
     * haben. Mehr als [keep] kosten nur Daten und Akku. Das darf nur eine Seite, sonst schlössen beide je einen anderen.
     */
    fun dropSlowest(keep: Int, spare: Boolean = false) {
        val t = now()
        synchronized(paths) {
            if (paths.size <= keep) return
            paths.maxByOrNull { it.lagMs }?.takeIf { it.isSlow() || spare && paths.all { p -> t - p.since > SPARE_MS } }
        }?.close()
    }

    private fun Path.isSlow() = slowSince > 0L && now() - slowSince > SLOW_FOR_MS

    fun close() {
        closed = true
        synchronized(paths) { paths.toList() }.forEach { it.close() }
    }

    companion object {
        /** Zwei Wege, dazu beim Ersetzen kurz ein dritter. */
        const val MAX_PATHS = 4
        private const val QUEUE = 16 // knapp eine Sekunde
        private const val MEMORY = 1024 // gut eine Minute
        private const val SILENT_MS = 6_000L
        private const val SLOW_MS = 700.0
        private const val SPARE_MS = 10_000L
        private const val SLOW_FOR_MS = 8_000L

        /** Vorstellung durch den Angerufenen, der die Verbindung aufgebaut hat. false: Am anderen Ende ist nicht der Anrufer. */
        fun greet(wire: Wire, callee: CallCrypto.Callee): Boolean {
            val hello = callee.hello()
            wire.output.write(hello)
            wire.output.flush()
            val answer = ByteArray(CallCrypto.FRAME)
            DataInputStream(wire.input).readFully(answer)
            return callee.verify(hello, answer)
        }

        /** Gegenstück beim Anrufer. null: Es hat sich jemand anderes gemeldet. */
        fun welcome(wire: Wire, caller: CallCrypto.Caller): CallSession? {
            val hello = ByteArray(CallCrypto.FRAME)
            DataInputStream(wire.input).readFully(hello)
            wire.output.write(caller.accept(hello) ?: return null)
            wire.output.flush()
            return caller.session
        }
    }
}
