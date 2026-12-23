package de.devteck.aeroxchat.network

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject

/**
 * JSON einer Nachricht, das direkt in die Verbindung geschrieben wird. So entsteht von großen Medien keine weitere
 * Kopie im Speicher.
 *
 * @param fields fertiges JSON-Objekt mit den übrigen Angaben
 */
class MessageBody(fields: String, payload: String) : RequestBody() {
    // Base64 und Punkte brauchen keine Maskierung, alles andere (sollte nicht vorkommen) schon.
    private val value = if (payload.all { it in ' '..'~' && it != '"' && it != '\\' }) payload else JSONObject.quote(payload).let { it.substring(1, it.length - 1) }
    private val head = "{\"encryptedData\":\""
    private val tail = "\"," + fields.substring(1)

    override fun contentType(): MediaType = "application/json; charset=utf-8".toMediaType()

    override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8(head)
        var at = 0
        while (at < value.length) {
            var end = minOf(at + CHUNK, value.length)
            if (end < value.length && value[end - 1].isHighSurrogate()) end--
            sink.writeUtf8(value, at, end)
            at = end
        }
        sink.writeUtf8(tail)
    }

    private companion object {
        const val CHUNK = 64 * 1024
    }
}
