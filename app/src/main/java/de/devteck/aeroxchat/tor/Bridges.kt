package de.devteck.aeroxchat.tor

/** Wahl des Nutzers: erst direkt und nur im Notfall über Bridges, nie direkt, oder nur über die selbst eingetragenen. */
enum class BridgeMode { AUTO, ALWAYS, OWN }

/** Wie Tor ins Tor-Netz kommt. [patienceMs]: So lange darf es ohne Fortschritt dauern. */
enum class TorWay(val label: String, internal val patienceMs: Long) {
    DIRECT("", 12_000L),
    OBFS4("obfs4", 20_000L),
    SNOWFLAKE("Snowflake", 60_000L),
    OWN("eigene", 45_000L)
}

/** Bridges: Zugänge zum Tor-Netz, die nicht als solche zu erkennen sind. Ohne Android-Klassen, per Unit-Test geprüft. */
object Bridges {
    fun label(mode: BridgeMode): String = when (mode) {
        BridgeMode.AUTO -> "Automatisch"
        BridgeMode.ALWAYS -> "Immer"
        BridgeMode.OWN -> "Eigene Bridge"
    }

    const val MAX_OWN = 10

    /** Tor reicht die Angaben nach der Adresse in zwei Feldern zu je 255 Zeichen weiter. */
    private const val MAX_ARGS = 510

    /** Öffentliche Bridges, die auch der Tor Browser und Orbot mitbringen. Stand Dezember 2026. */
    internal val OBFS4 = listOf(
        "obfs4 212.83.43.95:443 BFE712113A72899AD685764B211FACD30FF52C31 cert=ayq0XzCwhpdysn5o0EyDUbmSOx3X/oTEbzDMvczHOdBJKlvIdHHLJGkZARtT4dcBFArPPg iat-mode=1",
        "obfs4 209.148.46.65:443 74FAD13168806246602538555B5521A0383A1875 cert=ssH+9rP8dG2NLDN2XuFw63hIO/9MNNinLmxQDpVa+7kTOa9/m+tGWT1SmSYpQ9uTBGa6Hw iat-mode=0",
        "obfs4 212.83.43.74:443 39562501228A4D5E27FCA4C0C81A01EE23AE3EE4 cert=PBwr+S8JTVZo6MPdHnkTwXJPILWADLqfMGoVvhZClMq/Urndyd42BwX9YFJHZnBB3H0XCw iat-mode=1",
        "obfs4 37.218.245.14:38224 D9A82D2F9C2F65A18407B1D2B764F130847F8B5D cert=bjRaMrr1BRiAW8IE9U5z27fQaYgOhX1UCmOpg2pFpoMvo6ZgQMzLsaTzzQNTlm7hNcb+Sg iat-mode=0",
        "obfs4 51.222.13.177:80 5EDAC3B810E12B01F6FD8050D2FD3E277B289A08 cert=2uplIpLQ0q9+0qMFrK5pkaYRDOe460LL9WHBvatgkuRr/SL31wBOEupaMMJ6koRE6Ld0ew iat-mode=0"
    )

    /** 192.0.2.x ist nur ein Platzhalter: Den Weg vermittelt der Dienst hinter [url], [ice] findet die eigene Adresse heraus. */
    internal val SNOWFLAKE = listOf(
        "snowflake 192.0.2.4:80 8838024498816A039FCBBAB14E6F40A0843051FA fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA url=https://1098762253.rsc.cdn77.org/ fronts=app.datapacket.com,www.datapacket.com ice=stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478,stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478,stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478,stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478 utls-imitate=hellorandomizedalpn",
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 url=https://1098762253.rsc.cdn77.org/ fronts=app.datapacket.com,www.datapacket.com ice=stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478,stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478,stun:stun.telnyx.com:3478,stun:stun.hot-chilli.net:3478,stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478 utls-imitate=hellorandomizedalpn"
    )

    private val FINGERPRINT = Regex("[0-9A-Fa-f]{40}")
    private val ARG = Regex("[A-Za-z][A-Za-z0-9-]*=[!#-\\[\\]-~]+")

    /** Prüft eine Zeile, wie sie das Tor-Projekt ausgibt. null: keine brauchbare Bridge. */
    fun parse(line: String): String? {
        val parts = line.trim().split(Regex("\\s+")).let { if (it.first().equals("Bridge", ignoreCase = true)) it.drop(1) else it }
        if (parts.size < 4) return null
        val (kind, address, print) = parts
        val args = parts.drop(3)
        if (!isAddress(address) || !FINGERPRINT.matches(print) || !args.all(ARG::matches) || args.sumOf { it.length + 1 } > MAX_ARGS) return null
        val names = args.associate { it.substringBefore('=') to it.substringAfter('=') }
        val complete = when (kind) {
            "obfs4" -> "cert" in names && names["iat-mode"] in setOf("0", "1", "2")
            "webtunnel" -> names["url"].orEmpty().startsWith("https://")
            "snowflake" -> names["url"].orEmpty().startsWith("https://") && "ice" in names
            else -> false
        }
        return if (complete) parts.joinToString(" ") else null
    }

    private fun isAddress(s: String): Boolean {
        val host = s.substringBeforeLast(':', "")
        if ((s.substringAfterLast(':').takeIf { it.length <= 5 }?.toIntOrNull() ?: 0) !in 1..65_535) return false
        if (host.startsWith("[") && host.endsWith("]")) return host.length > 4 && host.drop(1).dropLast(1).all { it in "0123456789abcdefABCDEF:." }
        val numbers = host.split('.')
        return numbers.size == 4 && numbers.all { n -> n.length in 1..3 && n.all { it in '0'..'9' } && n.toInt() <= 255 }
    }

    /** Alle Zeilen aus einem eingefügten Text, oder null, wenn eine davon nicht stimmt. */
    fun parseAll(text: String): List<String>? {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty() || lines.size > MAX_OWN) return null
        return lines.map { parse(it) ?: return null }.distinct()
    }

    internal fun lines(way: TorWay, own: List<String>): List<String> = when (way) {
        TorWay.DIRECT -> emptyList()
        TorWay.OBFS4 -> OBFS4
        TorWay.SNOWFLAKE -> SNOWFLAKE
        TorWay.OWN -> own
    }

    /** Eine Wahl zum Weiterreichen an den Tor-Prozess. */
    internal fun write(mode: BridgeMode, own: List<String>): String = (listOf(mode.name) + own).joinToString("\n")

    /** Unlesbar: im Zweifel nie direkt. */
    internal fun read(text: String?): Pair<BridgeMode, List<String>> {
        if (text == null) return BridgeMode.AUTO to emptyList()
        val lines = text.lines()
        val own = lines.drop(1).mapNotNull(::parse)
        val mode = BridgeMode.entries.find { it.name == lines.first() } ?: BridgeMode.ALWAYS
        return (if (mode == BridgeMode.OWN && own.isEmpty()) BridgeMode.ALWAYS else mode) to own
    }
}

/**
 * Sucht einen Weg ins Tor-Netz: Kommt einer nicht voran, ist der nächste an der Reihe. Direkt geht es nur bei [BridgeMode.AUTO].
 * Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal class WaySearch(mode: BridgeMode, first: TorWay?, now: Long) {
    private val ways = when (mode) {
        BridgeMode.AUTO -> listOf(TorWay.DIRECT, TorWay.OBFS4, TorWay.SNOWFLAKE)
        BridgeMode.ALWAYS -> listOf(TorWay.OBFS4, TorWay.SNOWFLAKE)
        BridgeMode.OWN -> listOf(TorWay.OWN)
    }
    var way: TorWay = first?.takeIf { it in ways } ?: ways.first()
        private set
    var works = false
        private set
    private var since = now
    private var chosenAt = now
    private var percent = -1
    private var failed = 0
    /** Vor dem Netzwechsel ging es nur über Bridges: Der direkte Weg bekommt weniger Zeit. */
    private var hurry = false

    /** Klappt gar nichts, dauert jede Runde länger. Sonst liefe das Handy in einem toten Netz ständig heiß. */
    private fun patience(): Long =
        (if (hurry && way == TorWay.DIRECT) HURRY_MS else way.patienceMs) shl minOf(failed / ways.size, MAX_DOUBLE)

    /** Der jetzige Versuch hat noch Zeit. */
    fun trying(now: Long): Boolean = !works && now - since < patience()

    /** true: Ab jetzt gilt ein anderer [way]. [circuits]: Tor hat eine Verbindung durch das Netz. [busy]: Ein Anruf läuft. */
    fun tick(now: Long, online: Boolean, circuits: Boolean, percent: Int, busy: Boolean): Boolean {
        if (!online) {
            since = now
            return false
        }
        if (circuits) {
            works = true
            failed = 0
            since = now
            if (way == TorWay.DIRECT) hurry = false
            // Die Sperre kann längst vorbei sein, und direkt geht es schneller.
            if (way == ways.first() || ways.first() != TorWay.DIRECT || busy || now - chosenAt < RECHECK_MS) return false
            hurry = true
            return go(ways.first(), now)
        }
        if (works) {
            works = false
            since = now
        }
        if (percent > this.percent) {
            this.percent = percent
            since = now
        }
        if (ways.size == 1 || now - since < patience()) return false
        failed++
        return go(ways[(ways.indexOf(way) + 1) % ways.size], now)
    }

    /** Ein anderes Netz sperrt vielleicht nichts. Während eines Anrufs bleibt der bewährte Weg der erste. */
    fun networkChanged(now: Long, busy: Boolean): Boolean {
        since = now
        failed = 0
        if (busy || way == ways.first()) {
            works = false
            return false
        }
        hurry = works
        return go(ways.first(), now)
    }

    private fun go(next: TorWay, now: Long): Boolean {
        way = next
        works = false
        since = now
        chosenAt = now
        percent = -1
        return true
    }

    companion object {
        private const val HURRY_MS = 8_000L
        private const val MAX_DOUBLE = 3
        const val RECHECK_MS = 6L * 60 * 60 * 1000
    }
}
