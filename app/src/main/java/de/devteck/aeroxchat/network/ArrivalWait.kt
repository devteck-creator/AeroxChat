package de.devteck.aeroxchat.network

import android.os.SystemClock
import de.devteck.aeroxchat.crypto.ArrivalProof
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Wartet nach dem Senden kurz auf derselben anonymen Verbindung, ob die Nachricht beim Empfänger angekommen ist. So erscheint der
 * zweite Haken sofort, und der Server erfährt nicht, für wen er bestimmt ist. Klappt es nicht, kommt er wie bisher mit der
 * verschlüsselten Bestätigung ([de.devteck.aeroxchat.util.Delivery]).
 */
internal object ArrivalWait {
    private const val SMALL_MS = 45_000L
    private const val LARGE_MS = 150_000L
    /** Jede wartende Verbindung belegt bei Tor einen eigenen Weg. */
    private const val MAX = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = "application/json".toMediaType()

    private class Wait {
        @Volatile var call: Call? = null
        @Volatile var over = false
    }

    private val running = ArrayDeque<Wait>()

    /** [http]: der Client, über den die Nachricht [messageId] eben hinausging. */
    fun start(http: OkHttpClient, api: String, messageId: String, proof: String, large: Boolean, arrived: () -> Unit) {
        val w = Wait()
        val oldest = synchronized(running) {
            running.addLast(w)
            if (running.size > MAX) running.removeFirst() else null
        }
        oldest?.let { it.over = true; it.call?.cancel() }
        // Der Server antwortet spätestens nach 45 Sekunden.
        val client = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
        scope.launch {
            try {
                val end = SystemClock.elapsedRealtime() + if (large) LARGE_MS else SMALL_MS
                do {
                    val request = Request.Builder().url("$api/arrived")
                        .post(JSONObject().put("messageId", messageId).toString().toRequestBody(json))
                        .header("User-Agent", "AeroxChat-Android/1.2")
                        .build()
                    val call = client.newCall(request)
                    w.call = call
                    if (w.over) break
                    val got = call.execute().use { r -> if (r.isSuccessful) JSONObject(r.body.string()).let { if (it.isNull("proof")) "" else it.optString("proof") } else null } ?: break
                    if (got.isNotEmpty()) {
                        if (ArrivalProof.same(proof, got)) arrived()
                        break
                    }
                } while (SystemClock.elapsedRealtime() < end - 5_000L)
            } catch (_: Exception) {
                // Dann kommt die verschlüsselte Bestätigung.
            } finally {
                synchronized(running) { running.remove(w) }
                client.connectionPool.evictAll()
            }
        }
    }
}
