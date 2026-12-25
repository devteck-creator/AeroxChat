package de.devteck.aeroxchat

import de.devteck.aeroxchat.tor.ReadyPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReadyPoolTest {
    private var time = 0L
    private val dead = mutableSetOf<String>()
    private val closed = mutableListOf<String>()
    private val pool = ReadyPool<String>(2, { 100L }, { time }, { it !in dead }, { closed.add(it) })

    private fun add(v: String) = pool.done(pool.begin()!!, v)

    @Test
    fun eachPathIsHandedOutOnlyOnce() {
        add("a"); add("b")
        assertNull("voll", pool.begin())
        assertEquals(listOf("a", "b", null), listOf(pool.take(), pool.take(), pool.take()))
        assertEquals(emptyList<String>(), closed)
    }

    @Test
    fun countsPathsThatAreStillBeingBuilt() {
        val t = pool.begin()!!
        assertNotNull(pool.begin())
        assertNull(pool.begin())
        pool.done(t, null) // gescheitert: Platz wird wieder frei
        assertNotNull(pool.begin())
    }

    @Test
    fun deadAndOldPathsAreNeverUsed() {
        add("a"); add("b")
        dead.add("a")
        assertEquals("b", pool.take())
        add("c")
        time = 100
        assertNull(pool.take())
        assertEquals(listOf("a", "c"), closed)
    }

    @Test
    fun afterANetworkChangeOnlyNewPathsCount() {
        add("alt")
        val before = pool.begin()!!
        pool.clear()
        val after = pool.begin()!!
        pool.done(before, "spät")
        assertNull(pool.take())
        pool.done(after, "neu")
        assertEquals("neu", pool.take())
        assertEquals(listOf("alt", "spät"), closed)
    }
}
