package de.devteck.aeroxchat.network

import android.util.Log
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min

class TrivorWebSocketClient(
    private val trivorId: String,
    private val onMessageReceived: (EncryptedMessageEnvelope) -> Unit,
    /** true: nur vorsorglich erneuert, siehe [renew]. */
    private val onConnected: (Boolean) -> Unit = {},
    /** Eine bestehende Verbindung ist abgerissen. */
    private val onLost: () -> Unit = {},
    /** Ältester noch gültiger Zustellausweis, 0 = keine Einschränkung. */
    private val passMin: () -> Long = { 0L },
    /** Älteste noch gültige Einladung, 0 = keine Einschränkung. */
    private val inviteMin: () -> Long = { 0L }
) {
    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var connectedAt: Long = 0L
        private set

    /** Nummern der zuletzt hierüber empfangenen Nachrichten. */
    private val pushed = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > 500
    }

    fun wasPushed(messageId: String): Boolean = synchronized(pushed) { pushed.containsKey(messageId) }

    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** Verbindung neu aufbauen, ohne Wartezeit. */
    fun reconnect() {
        reconnectAttempt = 0
        wake.trySend(Unit)
        webSocket?.cancel()
    }

    @Volatile
    private var renewing = false

    /** Ersetzt eine Verbindung, die vielleicht schon tot ist. Anders als nach einem Abriss ist dabei nichts nachzuholen. */
    fun renew() {
        renewing = true
        reconnect()
    }

    private val client = OkHttpClient.Builder()
        .certificatePinner(Pins.pinner())
        .pingInterval(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .connectTimeout(10, TimeUnit.SECONDS)
        .addInterceptor(SigningInterceptor())
        .readTimeout(0, TimeUnit.MILLISECONDS) // Keep connection open
        .build()

    private val torClient: OkHttpClient by lazy {
        de.devteck.aeroxchat.tor.Receive.client(
            // Auf die Antwort beim Anmelden nicht ewig warten: Ein Weg kann hängen, der nächste klappt meist. Steht die Verbindung, prüft sie der Ping.
            OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).addInterceptor(SigningInterceptor()).readTimeout(20, TimeUnit.SECONDS)
        ).build()
    }

    private var webSocket: WebSocket? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isRunning = false
    @Volatile
    private var reconnectAttempt = 0

    fun start() {
        if (isRunning) return
        isRunning = true
        scope.launch {
            while (isActive && isRunning) {
                try {
                    connect()
                } catch (e: Exception) {
                    Log.e("TrivorWebSocket", "Connection error: ${e.localizedMessage}")
                }

                // Exponential Backoff Reconnect: 1s, 2s, 4s, 8s, up to max 30s
                val backoffDelay = min(1000L * (1 shl reconnectAttempt), 30000L)
                reconnectAttempt++
                Log.d("TrivorWebSocket", "Reconnecting in ${backoffDelay / 1000}s (Attempt $reconnectAttempt)...")
                withTimeoutOrNull(backoffDelay) { wake.receive() }
            }
        }
    }

    private suspend fun connect() = suspendCancellableCoroutine { continuation ->
        val tor = de.devteck.aeroxchat.tor.Receive.viaTor
        val opened = java.util.concurrent.atomic.AtomicBoolean(false)
        val wsUrl = (if (tor) de.devteck.aeroxchat.tor.Receive.WS else "wss://trivor.devteck.de/ws/") + WireId.own(trivorId) +
            listOf("passMin" to passMin(), "inviteMin" to inviteMin()).filter { it.second > 0L }.joinToString("&") { "${it.first}=${it.second}" }.let { if (it.isEmpty()) "" else "?$it" }
        val request = Request.Builder()
            .url(wsUrl)
            .header("User-Agent", "AeroxChat-Android/1.2")
            .build()

        val call = (if (tor) torClient else client).newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d("TrivorWebSocket", "WebSocket connected successfully for $trivorId")
                opened.set(true)
                // Während des Verbindens umgestellt: Diese Verbindung läuft auf dem falschen Weg.
                if (tor != de.devteck.aeroxchat.tor.Receive.viaTor) return webSocket.cancel()
                reconnectAttempt = 0 // Reset backoff on successful connection
                connectedAt = System.currentTimeMillis()
                isConnected = true
                de.devteck.aeroxchat.tor.Receive.connected = true
                onConnected(renewing.also { renewing = false })
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val obj = JSONObject(text)
                    val senderId = WireId.incoming(obj.optString("senderId", obj.optString("sender", "")))
                    val encryptedData = obj.optString("encryptedData", obj.optString("encryptedPayload", ""))
                    val msgType = obj.optString("msgType", "text")
                    val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                    val durationMs = obj.optLong("durationMs", 0L)

                    if (encryptedData.isNotBlank() && (senderId.isNotBlank() || de.devteck.aeroxchat.crypto.SealedEnvelope.isSealed(encryptedData))) {
                        val envelope = EncryptedMessageEnvelope(
                            messageId = obj.optString("messageId", ""),
                            senderId = senderId,
                            recipientId = trivorId,
                            encryptedPayloadBase64 = encryptedData,
                            ivBase64 = obj.optString("iv", "MOCK_IV"),
                            signatureBase64 = obj.optString("signature", "MOCK_SIGNATURE"),
                            timestamp = timestamp,
                            msgType = msgType,
                            durationMs = durationMs,
                            longId = WireId.fullOrBlank(obj.optString("senderId", "")),
                            ref = obj.optString("ref", "")
                        )
                        synchronized(pushed) { pushed[envelope.messageId] = Unit }
                        onMessageReceived(envelope)
                    }
                } catch (e: Exception) {
                    Log.e("TrivorWebSocket", "Failed to parse incoming WS message: ${e.localizedMessage}")
                } catch (_: OutOfMemoryError) {
                    Log.e("TrivorWebSocket", "Speicher zu knapp, die Nachricht wird abgeholt")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.d("TrivorWebSocket", "WebSocket closing: $reason (code: $code)")
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                lost()
                Log.d("TrivorWebSocket", "WebSocket closed: $reason (code: $code)")
                if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                lost()
                Log.e("TrivorWebSocket", "WebSocket failure: ${t.localizedMessage}")
                if (tor && !opened.get()) de.devteck.aeroxchat.tor.Tor.receiveFailed()
                if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
            }
        })
        webSocket = call
        // Ein Weg kann nach dem Aufbau hängen bleiben, bevor der Server antwortet.
        if (tor) scope.launch {
            delay(de.devteck.aeroxchat.tor.Receive.OPEN_MS)
            if (!opened.get()) call.cancel()
        }

        continuation.invokeOnCancellation {
            webSocket?.close(1000, "Cancelled")
            webSocket = null
        }
    }

    private fun lost() {
        val was = isConnected
        isConnected = false
        de.devteck.aeroxchat.tor.Receive.connected = false
        if (!was) renewing = false // Auch die neue Verbindung kommt nicht zustande: Es war doch ein Abriss.
        else if (!renewing) onLost()
    }

    fun sendText(jsonText: String): Boolean {
        return webSocket?.send(jsonText) ?: false
    }

    fun stop() {
        isRunning = false
        webSocket?.close(1000, "Stopped by user")
        webSocket = null
        scope.cancel()
    }
}
