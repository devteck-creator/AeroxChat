package de.devteck.aeroxchat

import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.network.SendError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Antworten des Servers bei Größen- und Warteschlangenlimits und die Texte dazu. */
class SendErrorTest {

    @Test
    fun serverAnswers_areClassified() {
        assertEquals(SendError.TOO_LARGE, SendError.fromHttp(413, """{"detail":"too_large"}"""))
        assertEquals(SendError.TOO_LARGE, SendError.fromHttp(413, ""))   // auch vom Proxy davor
        assertEquals(SendError.QUEUE_FULL, SendError.fromHttp(429, """{"detail":"queue_full"}"""))
        assertEquals(SendError.SERVER_FULL, SendError.fromHttp(503, """{"detail":"server_full"}"""))
    }

    @Test
    fun otherFailures_stayOther() {
        assertEquals(SendError.OTHER, SendError.fromHttp(503, "Service Unavailable"))   // Proxy, Server startet neu
        assertEquals(SendError.OTHER, SendError.fromHttp(429, "Too Many Requests"))
        assertEquals(SendError.OTHER, SendError.fromHttp(500, ""))
        assertEquals(SendError.OTHER, SendError.fromHttp(401, ""))
    }

    @Test
    fun status_andLabels() {
        assertEquals(SendStatus.PENDING_QUEUE_FULL, SendStatus.pendingFor(SendError.QUEUE_FULL))
        assertEquals(SendStatus.PENDING_SERVER_FULL, SendStatus.pendingFor(SendError.SERVER_FULL))
        assertEquals(SendStatus.PENDING, SendStatus.pendingFor(SendError.OTHER))
        assertTrue(SendStatus.isFailed(SendStatus.FAILED))
        assertTrue(SendStatus.isFailed(SendStatus.FAILED_TOO_LARGE))
        assertFalse(SendStatus.isFailed(SendStatus.PENDING_QUEUE_FULL))
        assertEquals("nicht zugestellt", SendStatus.label(SendStatus.FAILED))
        assertEquals("wird gesendet …", SendStatus.label(SendStatus.PENDING))
        assertEquals("zu groß, nicht zugestellt", SendStatus.label(SendStatus.FAILED_TOO_LARGE))
    }
}
