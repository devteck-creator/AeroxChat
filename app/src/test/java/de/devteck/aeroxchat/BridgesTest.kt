package de.devteck.aeroxchat

import de.devteck.aeroxchat.tor.BridgeMode
import de.devteck.aeroxchat.tor.Bridges
import de.devteck.aeroxchat.tor.TorProgress
import de.devteck.aeroxchat.tor.TorWay
import de.devteck.aeroxchat.tor.WaySearch
import de.devteck.aeroxchat.util.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgesTest {
    private val print = "A".repeat(40)
    private val tunnel = "webtunnel [2001:db8::1]:443 $print url=https://example.com/geheim ver=0.0.1"

    /** Läuft sekundenweise weiter und liefert jeden Wechsel mit seiner Zeit. */
    private fun run(s: WaySearch, seconds: Int, from: Int = 0, circuits: Boolean = false, busy: Boolean = false, percent: (Int) -> Int = { 5 }): List<Pair<Int, TorWay>> =
        (from + 1..from + seconds).mapNotNull { t -> if (s.tick(t * 1000L, true, circuits, percent(t), busy)) t to s.way else null }

    @Test
    fun mitgelieferteBridgesSindGueltig() {
        (Bridges.OBFS4 + Bridges.SNOWFLAKE).forEach { assertEquals(it, Bridges.parse(it)) }
        assertTrue(Bridges.OBFS4.all { it.startsWith("obfs4 ") } && Bridges.SNOWFLAKE.all { it.startsWith("snowflake ") })
        assertEquals(Bridges.OBFS4.size, Bridges.OBFS4.distinct().size)
    }

    @Test
    fun liestEigeneBridges() {
        assertEquals(tunnel, Bridges.parse("  Bridge   $tunnel "))
        assertEquals(listOf(tunnel, Bridges.OBFS4[0]), Bridges.parseAll("$tunnel\r\n\n${Bridges.OBFS4[0]}\n$tunnel"))
        assertNull(Bridges.parseAll(""))
        assertNull(Bridges.parseAll("$tunnel\nirgendwas"))
        assertNull(Bridges.parseAll(List(Bridges.MAX_OWN + 1) { tunnel.replace("db8::1", "db8::${it + 1}") }.joinToString("\n")))
    }

    /** Eine Zeile landet in der Einstellungsdatei von Tor: Nichts darin darf dort etwas anderes bedeuten. */
    @Test
    fun lehntUnbrauchbaresAb() {
        listOf(
            "192.0.2.1:443 $print", "vanilla 192.0.2.1:443 $print a=b", "obfs4 192.0.2.1:443 $print", "obfs4 192.0.2.1:443 $print cert=abc",
            "obfs4 192.0.2.1:0 $print cert=abc iat-mode=0", "obfs4 192.0.2.1:70000 $print cert=abc iat-mode=0", "obfs4 192.0.2.999:443 $print cert=abc iat-mode=0",
            "obfs4 example.com:443 $print cert=abc iat-mode=0", "obfs4 192.0.2.1:443 ABC cert=abc iat-mode=0", "obfs4 192.0.2.1:443 $print cert=a\"b iat-mode=0",
            "obfs4 192.0.2.1:443 $print cert=a\\b iat-mode=0", "obfs4 192.0.2.1:443 $print cert=abc iat-mode=0 UseBridges", "webtunnel 192.0.2.1:443 $print url=http://example.com/",
            "webtunnel 192.0.2.1:443 $print url=https://example.com/${"x".repeat(600)}", "obfs4 192.0.2.1:443 $print cert=ä iat-mode=0", ""
        ).forEach { assertNull(it, Bridges.parse(it)) }
    }

    @Test
    fun automatischErstDirektDannUeberBridges() {
        val s = WaySearch(BridgeMode.AUTO, null, 0)
        assertEquals(TorWay.DIRECT, s.way)
        assertEquals(listOf(13 to TorWay.OBFS4, 34 to TorWay.SNOWFLAKE, 95 to TorWay.DIRECT), run(s, 95))
    }

    @Test
    fun fortschrittGibtMehrZeit() {
        val s = WaySearch(BridgeMode.AUTO, null, 0)
        assertTrue(run(s, 60) { it }.isEmpty())
        assertTrue(s.trying(60_000))
        assertEquals(listOf(72 to TorWay.OBFS4), run(s, 15, from = 60) { 60 })
    }

    @Test
    fun ohneNetzWirdNichtsGewechselt() {
        val s = WaySearch(BridgeMode.AUTO, null, 0)
        (1..600).forEach { assertFalse(s.tick(it * 1000L, false, false, 0, false)) }
        assertEquals(TorWay.DIRECT, s.way)
    }

    @Test
    fun jedeErfolgloseRundeDauertLaenger() {
        val s = WaySearch(BridgeMode.AUTO, null, 0)
        val direct = run(s, 3_000).filter { it.second == TorWay.DIRECT }.map { it.first }
        val gaps = direct.zipWithNext { a, b -> b - a }
        assertTrue("$gaps", gaps[0] > 150 && gaps.zipWithNext().all { (a, b) -> b >= a } && gaps.last() < 800)
    }

    /** Wer Bridges immer oder eigene will, darf nie direkt verbunden werden. */
    @Test
    fun nieDirektWennNichtGewollt() {
        for (mode in listOf(BridgeMode.ALWAYS, BridgeMode.OWN)) {
            val s = WaySearch(mode, TorWay.DIRECT, 0)
            val seen = mutableSetOf(s.way)
            for (t in 1..100_000) {
                s.tick(t * 1000L, t % 1_000 > 50, t % 5_000 < 900, t % 101, t % 3 == 0)
                if (t % 1_111 == 0) s.networkChanged(t * 1000L, t % 2 == 0)
                seen += s.way
            }
            assertEquals(if (mode == BridgeMode.OWN) setOf(TorWay.OWN) else setOf(TorWay.OBFS4, TorWay.SNOWFLAKE), seen)
        }
    }

    @Test
    fun merktSichDenWegUndProbiertSpaeterWiederDirekt() {
        val s = WaySearch(BridgeMode.AUTO, TorWay.SNOWFLAKE, 0)
        assertEquals(TorWay.SNOWFLAKE, s.way)
        assertFalse(s.tick(1_000, true, true, 100, false))
        assertTrue(s.works)
        assertFalse(s.tick(WaySearch.RECHECK_MS + 1, true, true, 100, busy = true))
        assertTrue(s.tick(WaySearch.RECHECK_MS + 2, true, true, 100, busy = false))
        assertEquals(TorWay.DIRECT, s.way)
    }

    @Test
    fun neuesNetzBeginntDirektAusserImAnruf() {
        val s = WaySearch(BridgeMode.AUTO, TorWay.OBFS4, 0)
        s.tick(1_000, true, true, 100, false)
        assertFalse(s.networkChanged(2_000, busy = true))
        assertEquals(TorWay.OBFS4, s.way)
        s.tick(3_000, true, true, 100, false)
        assertTrue(s.networkChanged(4_000, busy = false))
        assertEquals(TorWay.DIRECT, s.way)
        // Eben ging es nur über eine Bridge: nicht lange warten.
        assertEquals(listOf(13 to TorWay.OBFS4), run(s, 10, from = 4))
    }

    @Test
    fun einstellungBleibtErhaltenUndIstImZweifelStreng() {
        assertEquals(BridgeMode.AUTO, AppSettings.fromJson("{}").bridgeMode)
        val v = AppSettings.Values(bridgeMode = BridgeMode.OWN, ownBridges = listOf(tunnel, Bridges.OBFS4[1]))
        assertEquals(v, AppSettings.fromJson(AppSettings.toJson(v)))
        assertEquals(BridgeMode.ALWAYS, AppSettings.fromJson("{\"bridgeMode\":\"NEU\"}").bridgeMode)
        assertEquals(BridgeMode.ALWAYS, AppSettings.fromJson("{\"bridgeMode\":\"OWN\",\"ownBridges\":\"kaputt\"}").bridgeMode)
    }

    @Test
    fun torProzessLiestDieWahl() {
        assertEquals(BridgeMode.AUTO to emptyList<String>(), Bridges.read(null))
        assertEquals(BridgeMode.OWN to listOf(tunnel), Bridges.read(Bridges.write(BridgeMode.OWN, listOf(tunnel))))
        assertEquals(BridgeMode.AUTO to listOf(tunnel), Bridges.read(Bridges.write(BridgeMode.AUTO, listOf(tunnel))))
        listOf("", "Quatsch", "OWN\nkaputt").forEach { assertEquals(BridgeMode.ALWAYS, Bridges.read(it).first) }
    }

    @Test
    fun anzeigeNenntDieBridge() {
        val p = TorProgress(TorProgress.Phase.STARTING, 10, 30, way = TorWay.OBFS4)
        assertEquals("Tor startet über eine Bridge … 10 %", p.title())
        assertTrue(p.detail().contains("obfs4"))
        assertTrue(TorProgress(TorProgress.Phase.READY, 100, 30, way = TorWay.SNOWFLAKE).detail().endsWith("Läuft über eine Bridge (Snowflake)."))
    }
}
