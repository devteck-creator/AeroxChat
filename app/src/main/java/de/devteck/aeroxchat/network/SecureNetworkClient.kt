@file:Suppress("DEPRECATION")

package de.devteck.aeroxchat.network

import android.util.Log
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import de.devteck.aeroxchat.tor.Onion
import de.devteck.aeroxchat.tor.Tor
import de.devteck.aeroxchat.tor.TorUnavailableException
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class EncryptedMessageEnvelope(
    val messageId: String,
    val senderId: String,
    val recipientId: String,
    val encryptedPayloadBase64: String,
    val ivBase64: String,
    val signatureBase64: String,
    val timestamp: Long = System.currentTimeMillis(),
    val msgType: String = "text",
    val durationMs: Long = 0L,
    /** Ausgehend: Zustellausweis des Empfängers (AX6) oder eine Markierung, siehe Passes. */
    val pass: String = "",
    /** Ausgehend bei einer fertigen Hülle (AX6): die Nachricht davor, falls der Server den Ausweis nicht mehr annimmt. */
    val unwrapped: EncryptedMessageEnvelope? = null,
    /** Eingehend: kam ohne Absenderangabe an. [senderId] stammt dann aus der Hülle und ist noch nicht bewiesen. */
    val anonymous: Boolean = false,
    /** Eingehend bei AX6 mit Inhalt: Kopf der inneren Nachricht. Der Inhalt steht in [encryptedPayloadBase64] ab [bodyAt]. */
    val sealedHead: String = "",
    val bodyAt: Int = 0,
    /** Eingehend: kam über die eigene Einladung (QR-Code) und enthält eine ContactNote. */
    val viaInvite: Boolean = false,
    /** Wann der Absender geschrieben hat. Reist nur im verschlüsselten Inhalt mit, siehe MessageOrder. 0 = unbekannt. */
    val sentAt: Long = 0L,
    /**
     * Lange Aerox-ID der Gegenseite, leer wenn unbekannt. Eingehend: der Absender, wie ihn der Server geprüft hat.
     * Ausgehend: die Adresse, denn bis zum Senden kann der Kontakt schon gelöscht sein.
     */
    val longId: String = "",
    /** Eingehend: Nummer dieses Exemplars beim Server. Er löscht es erst nach der Bestätigung, siehe Fetched. */
    val ref: String = "",
    /** Sofortige Empfangsbestätigung, siehe ArrivalProof. Ausgehend: der erwartete Nachweis. Eingehend: die Frage danach. */
    val arrival: String = ""
)

/** Die Übertragung wartender Nachrichten ist abgerissen oder passte nicht in den Speicher. Sie liegen noch beim Server. */
class PollBrokenException(val refs: List<String>, val large: Boolean, val outOfMemory: Boolean, cause: Throwable) : Exception(cause.toString())

class SecureNetworkClient(
    private val baseUrl: String = "https://trivor.devteck.de/api/v1"
) {

    companion object {
        private const val SMALL = 128 * 1024

        /** Größere Nachrichten gibt der Server beim Abholen einzeln heraus. */
        const val LARGE_POLL = 1024L * 1024
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder().apply {
        connectTimeout(15, TimeUnit.SECONDS)
        readTimeout(30, TimeUnit.SECONDS)
        writeTimeout(15, TimeUnit.SECONDS)
        addInterceptor(SigningInterceptor())
        certificatePinner(Pins.pinner())

        // Zero-log: never log request/response bodies (they contain the message payloads).
        // Only debug builds log method, URL and status code.
        if (de.devteck.aeroxchat.BuildConfig.DEBUG) {
            val loggingInterceptor = HttpLoggingInterceptor { message ->
                Log.d("OkHttpNetwork", message)
            }.apply {
                level = HttpLoggingInterceptor.Level.BASIC
            }
            addInterceptor(loggingInterceptor)
        }
    }.build()

    /** Dieselben Anfragen über Tor. Nie beides für dieselbe Anfrage, und kein Ausweichen auf den direkten Weg. */
    private val torClient: OkHttpClient by lazy {
        de.devteck.aeroxchat.tor.Receive.client(
            OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).addInterceptor(SigningInterceptor())
        ).build()
    }

    private val receiveViaTor get() = de.devteck.aeroxchat.tor.Receive.viaTor
    private fun client(tor: Boolean) = if (tor) torClient else okHttpClient
    private fun base(tor: Boolean) = if (tor) Onion.API else baseUrl

    /** Ungenutzte Verbindungen aus dem alten Netz wegwerfen: Die nächste Anfrage hinge sonst bis zum Zeitablauf daran. */
    fun networkBack() {
        okHttpClient.connectionPool.evictAll()
        if (receiveViaTor) torClient.connectionPool.evictAll()
    }

    /**
     * Relays an E2E encrypted message envelope to the vServer with automatic 3-attempt retry.
     * [address]: Adresse des Empfängers beim Server, siehe [WireId]. Mit Ausweis ergibt sie sich aus diesem.
     */
    /**
     * [arrived]: Der Empfänger hat sie inzwischen bestätigt, dann ist kein weiterer Versuch nötig.
     * [onArrived]: läuft kurz danach, sobald sein Handy sie gespeichert hat, falls es das sofort meldet.
     */
    suspend fun sendMessage(
        envelope: EncryptedMessageEnvelope, address: String = envelope.recipientId, onArrived: (() -> Unit)? = null, arrived: () -> Boolean = { false }
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val sealed = de.devteck.aeroxchat.crypto.SealedEnvelope.isSealed(envelope.encryptedPayloadBase64)
        // An eine kurze ID stellt der Server nicht zu. Die Nachricht wartet, bis die lange oder der Schlüssel da ist.
        if (!sealed && !de.devteck.aeroxchat.crypto.AeroxId.isFull(address))
            return@withContext Result.failure(SendFailedException(SendError.OTHER, "lange Aerox-ID fehlt"))
        val waits = sealed && onArrived != null && envelope.arrival.isNotEmpty()
        var lastException: Exception? = null
        for (attempt in 1..3) {
            if (attempt > 1 && arrived()) return@withContext Result.success(true)
            val viaTor = sealed && Tor.inUse()
            val signedViaTor = !sealed && receiveViaTor
            // Ohne Netz hinge der Versuch bis zu einer Minute in Tor und hielte danach alles andere auf.
            if (viaTor && !Tor.hasNetwork()) return@withContext Result.failure(SendFailedException(SendError.OTHER, "kein Netz"))
            try {
                if (viaTor && Tor.justFailed()) throw TorUnavailableException("eben nicht erreichbar")
                val fields = if (sealed) JSONObject().apply {
                    put("recipientId", WireId.fromPass(envelope.pass, address))
                    put("messageId", envelope.messageId)
                }.toString() else JSONObject().apply {
                    put("recipientId", address)
                    put("senderId", WireId.own(envelope.senderId))
                    put("msgType", envelope.msgType)
                    put("messageId", envelope.messageId)
                    put("durationMs", envelope.durationMs)
                }.toString()

                val request = Request.Builder()
                    .url(if (viaTor) "${Onion.API}/deliver" else if (sealed) "$baseUrl/deliver" else "${base(signedViaTor)}/messages")
                    .post(MessageBody(fields, envelope.encryptedPayloadBase64))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "AeroxChat-Android/1.2")
                    .apply { if (sealed) header("X-Aerox-Pass", envelope.pass) }
                    .build()

                // Ohne Absenderangabe nie über die angemeldete Verbindung: Daran wäre der Absender zu erkennen.
                val small = envelope.encryptedPayloadBase64.length <= SMALL
                val http = if (viaTor) AnonymousClient.viaTor(second = attempt > 1, small = small, keep = waits) else if (sealed) AnonymousClient.fresh(keep = waits) else client(signedViaTor)
                http.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        if (waits) {
                            try { response.body.string() } catch (_: Exception) {} // Erst danach ist die Verbindung wieder frei.
                            ArrivalWait.start(http, if (viaTor) Onion.API else baseUrl, envelope.messageId, envelope.arrival, !small, onArrived!!)
                        }
                        return@withContext Result.success(true)
                    } else {
                        val errorBody = response.body.string()
                        Log.e("SecureNetworkClient", "SendMessage failed HTTP ${response.code}: $errorBody")
                        val reason = SendError.fromHttp(response.code, errorBody)
                        val failure = SendFailedException(reason, "HTTP ${response.code}: $errorBody")
                        // Zu groß oder voll: sofort zurück. Ein direktes Wiederholen (bei 413 mit dem ganzen Anhang) bringt nichts.
                        if (reason != SendError.OTHER) return@withContext Result.failure(failure)
                        lastException = failure
                    }
                }
            } catch (e: TorUnavailableException) {
                // Nie von selbst auf den direkten Weg ausweichen: Dort sieht der Server die IP-Adresse.
                Log.e("SecureNetworkClient", "Tor: ${e.message}")
                if (e.retry && attempt == 1) continue
                if (!Tor.justFailed()) Tor.failed()
                return@withContext Result.failure(SendFailedException(if (Tor.hasNetwork()) SendError.NO_TOR else SendError.OTHER, "Tor: ${e.message}"))
            } catch (e: Exception) {
                Log.e("SecureNetworkClient", "SendMessage attempt $attempt exception: ${e.localizedMessage}", e)
                lastException = e
            }
            try {
                kotlinx.coroutines.delay(500.milliseconds * attempt)
            } catch (_: Exception) {}
        }
        Result.failure(lastException ?: Exception("Unknown send failure"))
    }

    /**
     * Polls pending encrypted messages from the vServer for a specific recipient ID.
     * Der Server gibt sie in Portionen heraus und löscht nur, was [stored] nennt. [smallOnly]: gerade keine großen.
     */
    suspend fun pollMessages(
        recipientId: String, passMin: Long = 0L, inviteMin: Long = 0L, stored: List<String> = emptyList(), smallOnly: Boolean = false
    ): Result<List<EncryptedMessageEnvelope>> = withContext(Dispatchers.IO) {
        var refs = emptyList<String>()
        var large = false
        val tor = receiveViaTor
        try {
            val request = Request.Builder()
                .url("${base(tor)}/messages/poll?recipientId=${WireId.own(recipientId)}" + (if (passMin > 0L) "&passMin=$passMin" else "") + (if (inviteMin > 0L) "&inviteMin=$inviteMin" else "") +
                    "&keep=1" + (if (stored.isEmpty()) "" else "&ack=" + stored.joinToString(".")) + (if (smallOnly) "&small=1" else ""))
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", "AeroxChat-Android/1.2")
                .build()

            client(tor).newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body.string()
                    Log.e("SecureNetworkClient", "PollMessages failed HTTP ${response.code}: $errorBody")
                    return@withContext Result.failure(Exception("HTTP ${response.code}: $errorBody"))
                }

                refs = response.header("X-Aerox-Refs").orEmpty().split(".").filter { it.isNotBlank() }
                large = response.body.contentLength() > LARGE_POLL
                val responseBody = response.body.string()
                val messages = mutableListOf<EncryptedMessageEnvelope>()

                try {
                    val jsonObject = JSONObject(responseBody)
                    val messagesArray = jsonObject.optJSONArray("messages") ?: JSONArray()
                    for (i in 0 until messagesArray.length()) {
                        val msgObj = messagesArray.getJSONObject(i)
                        messages.add(
                            EncryptedMessageEnvelope(
                                messageId = msgObj.optString("messageId", ""),
                                senderId = WireId.incoming(msgObj.optString("senderId", msgObj.optString("sender", ""))),
                                recipientId = msgObj.optString("recipientId", msgObj.optString("recipient", recipientId)),
                                encryptedPayloadBase64 = msgObj.optString("encryptedData", msgObj.optString("encryptedPayload", "")),
                                ivBase64 = msgObj.optString("iv", "MOCK_IV"),
                                signatureBase64 = msgObj.optString("signature", "MOCK_SIGNATURE"),
                                timestamp = msgObj.optLong("timestamp", System.currentTimeMillis()),
                                msgType = msgObj.optString("msgType", "text"),
                                durationMs = msgObj.optLong("durationMs", 0L),
                                longId = WireId.fullOrBlank(msgObj.optString("senderId", "")),
                                ref = msgObj.optString("ref", "")
                            )
                        )
                    }
                } catch (_: Exception) {
                    val jsonArray = JSONArray(responseBody)
                    for (i in 0 until jsonArray.length()) {
                        val item = jsonArray.getJSONObject(i)
                        messages.add(
                            EncryptedMessageEnvelope(
                                messageId = item.optString("messageId", ""),
                                senderId = WireId.incoming(item.optString("senderId", "")),
                                recipientId = item.optString("recipientId", ""),
                                encryptedPayloadBase64 = item.optString("encryptedData", item.optString("encryptedPayload", "")),
                                ivBase64 = item.optString("iv", "MOCK_IV"),
                                signatureBase64 = item.optString("signature", "MOCK_SIGNATURE"),
                                timestamp = item.optLong("timestamp", System.currentTimeMillis()),
                                msgType = item.optString("msgType", "text"),
                                durationMs = item.optLong("durationMs", 0L),
                                longId = WireId.fullOrBlank(item.optString("senderId", ""))
                            )
                        )
                    }
                }

                Result.success(messages)
            }
        } catch (e: Exception) {
            Log.e("SecureNetworkClient", "PollMessages exception: ${e.localizedMessage}", e)
            Result.failure(if (refs.isEmpty()) e else PollBrokenException(refs, large, outOfMemory = false, e))
        } catch (e: OutOfMemoryError) {
            // Nicht abstürzen: Der Server hebt sie noch auf.
            Log.e("SecureNetworkClient", "PollMessages: Speicher zu knapp")
            Result.failure(PollBrokenException(refs, large, outOfMemory = true, e))
        }
    }

    data class UpdateInfo(
        val latestVersionCode: Int,
        val latestVersionName: String,
        val updateUrl: String,
        val forceUpdate: Boolean
    )

    suspend fun checkForUpdate(): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("${base(receiveViaTor)}/version")
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", "AeroxChat-Android/1.2")
                .build()

            client(receiveViaTor).newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.success(null)
                }
                val body = response.body.string()
                val json = JSONObject(body)
                val info = UpdateInfo(
                    latestVersionCode = json.optInt("latestVersionCode", 3),
                    latestVersionName = json.optString("latestVersionName", "1.1.3"),
                    updateUrl = json.optString("updateUrl", "https://trivor.devteck.de/download"),
                    forceUpdate = json.optBoolean("forceUpdate", false)
                )
                Result.success(info)
            }
        } catch (_: Exception) {
            Result.success(null)
        }
    }
}
