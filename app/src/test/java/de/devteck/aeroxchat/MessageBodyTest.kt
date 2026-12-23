package de.devteck.aeroxchat

import de.devteck.aeroxchat.network.MessageBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageBodyTest {
    private fun roundTrip(payload: String): JSONObject {
        val fields = JSONObject().put("recipientId", "AER-B").put("senderId", "AER-A").put("msgType", "text").put("messageId", "x\"1").put("durationMs", 5L)
        val b = Buffer().also { MessageBody(fields.toString(), payload).writeTo(it) }
        return JSONObject(b.readUtf8())
    }

    @Test
    fun allFieldsArrive() {
        val o = roundTrip("AX5.ab+/==")
        assertEquals("AX5.ab+/==", o.getString("encryptedData"))
        assertEquals("AER-B|AER-A|text|x\"1|5", listOf("recipientId", "senderId", "msgType", "messageId", "durationMs").joinToString("|") { o.get(it).toString() })
    }

    @Test
    fun bigAndUnusualPayloads() {
        val big = "AX5." + "Ab9/".repeat(100_000)
        assertEquals(big, roundTrip(big).getString("encryptedData"))
        listOf("", "a\"b\\c\n", "ü".repeat(70_000), "x" + "😀".repeat(40_000)).forEach { assertEquals(it, roundTrip(it).getString("encryptedData")) }
    }
}
