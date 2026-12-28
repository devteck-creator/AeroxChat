package de.devteck.aeroxchat.ui.chat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.util.VoiceMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/** Ton aus dem Arbeitsspeicher. So entsteht beim Abspielen keine entschlüsselte Datei. Beim Schließen wird er überschrieben. */
private class MemorySource(private val bytes: ByteArray) : MediaDataSource() {
    private var closed = false

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || position < 0L || position >= bytes.size) return -1
        val n = minOf(size, bytes.size - position.toInt(), buffer.size - offset)
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)
        return n
    }

    @Synchronized
    override fun getSize(): Long = bytes.size.toLong()

    @Synchronized
    override fun close() {
        if (!closed) CryptoManager.wipeMemory(bytes)
        closed = true
    }
}

/** Spielt Sprachnachrichten eines Chats ab, immer nur eine zugleich. Nur auf dem Hauptthread benutzen. */
class VoicePlayer(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var loader: Job? = null
    private var ticker: Job? = null
    private var seeking = false
    private var listening = false
    private val positions = mutableStateMapOf<String, Long>()
    private val durations = mutableStateMapOf<String, Long>()

    var activeId by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set

    var onFinished: (String) -> Unit = {}
    var onError: () -> Unit = {}

    private val clearHook: () -> Unit = { main.post { close() } }

    init {
        VoiceMemory.onClear = clearHook
    }

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener({ if (it < 0) pause() }, main)
        .build()

    /** Kopfhörer abgezogen: Sonst liefe die Nachricht laut über den Lautsprecher weiter. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = pause()
    }

    fun position(id: String): Long = positions[id] ?: 0L

    /** Länge laut Abspieler, 0 solange unbekannt. */
    fun duration(id: String): Long = durations[id] ?: 0L

    fun toggle(message: ChatMessage) {
        if (activeId != message.id) return load(message)
        if (player == null) return // lädt noch
        if (isPlaying) pause() else resume()
    }

    private fun load(message: ChatMessage) {
        close()
        activeId = message.id
        loader = scope.launch {
            // Bis zur Übergabe hier gemerkt, damit ein fertiger Abspieler auch bei Abbruch freigegeben wird.
            val made = AtomicReference<MediaPlayer?>()
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    val source = MemorySource(android.util.Base64.decode(message.text, android.util.Base64.NO_WRAP))
                    val p = MediaPlayer()
                    try {
                        p.setAudioAttributes(ATTRIBUTES)
                        p.setDataSource(source)
                        p.prepare()
                        made.set(p)
                    } catch (e: Exception) {
                        p.release()
                        source.close()
                        throw e
                    }
                }
                if (isActive && activeId == message.id) made.getAndSet(null)?.let { start(it, message.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                close()
                onError()
            } finally {
                made.getAndSet(null)?.release()
            }
        }
    }

    private fun start(p: MediaPlayer, id: String) {
        player = p
        if (p.duration > 0) durations[id] = p.duration.toLong()
        p.setOnSeekCompleteListener { seeking = false }
        p.setOnErrorListener { _, _, _ -> close(); onError(); true }
        p.setOnCompletionListener {
            pause()
            positions.remove(id)
            try { p.seekTo(0) } catch (_: Exception) {}
            onFinished(id)
        }
        val from = position(id)
        if (from > 0L) moveTo(p, from)
        resume()
    }

    private fun resume() {
        val p = player ?: return
        val id = activeId ?: return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        try {
            p.start()
        } catch (_: Exception) {
            close()
            return onError()
        }
        isPlaying = true
        applySpeed()
        if (!listening) {
            ContextCompat.registerReceiver(app, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            listening = true
        }
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                if (!seeking) try { positions[id] = p.currentPosition.toLong() } catch (_: Exception) {}
                delay(40)
            }
        }
    }

    fun pause() {
        ticker?.cancel()
        ticker = null
        if (isPlaying) try { player?.pause() } catch (_: Exception) {}
        isPlaying = false
        audio.abandonAudioFocusRequest(focus)
        if (listening) {
            listening = false
            try { app.unregisterReceiver(unplugged) } catch (_: Exception) {}
        }
    }

    fun seek(id: String, ms: Long) {
        positions[id] = ms
        if (id == activeId) player?.let { moveTo(it, ms) }
    }

    private fun moveTo(p: MediaPlayer, ms: Long) {
        seeking = true
        try { p.seekTo(ms, MediaPlayer.SEEK_CLOSEST) } catch (_: Exception) { seeking = false }
    }

    fun nextSpeed() {
        speed = VoiceLogic.nextSpeed(speed)
        applySpeed()
    }

    /** Nur während der Wiedergabe: Bei angehaltenem Ton würde Android dadurch loslegen. */
    private fun applySpeed() {
        if (isPlaying) try { player?.let { it.playbackParams = it.playbackParams.setSpeed(speed) } } catch (_: Exception) {}
    }

    /** Die gerade geladene Nachricht wurde gelöscht oder ist abgelaufen. */
    fun keepOnly(ids: Set<String>) {
        if (activeId != null && activeId !in ids) close()
    }

    fun close() {
        loader?.cancel()
        loader = null
        pause()
        try { player?.release() } catch (_: Exception) {}
        player = null
        seeking = false
        activeId = null
    }

    fun dispose() {
        close()
        if (VoiceMemory.onClear === clearHook) VoiceMemory.onClear = null
    }

    private companion object {
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}

/** Berechnet die Wellenform auf dem Handy aus dem Ton selbst. Über das Netz geht dafür nichts. */
object VoiceWaveReader {
    /** So viele Tonstücke (je rund 20 ms) werden höchstens gemessen. Lange Nachrichten dauern dadurch nicht länger. */
    private const val MAX_FRAMES = 700
    private const val MAX_MS = 6_000L

    // Nur eine zugleich: Handys haben wenige Decoder.
    private val mutex = Mutex()

    suspend fun load(message: ChatMessage): VoiceMemory.Wave? {
        VoiceMemory.get(message.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                VoiceMemory.get(message.id) ?: try {
                    read(android.util.Base64.decode(message.text, android.util.Base64.NO_WRAP))?.also { VoiceMemory.put(message.id, it) }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    private fun read(bytes: ByteArray): VoiceMemory.Wave? {
        val source = MemorySource(bytes)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durationUs <= 0L) return null
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
            val step = ((durationUs / 1_000_000.0 * rate / 1024) / MAX_FRAMES).toInt().coerceAtLeast(1)

            val raw = FloatArray(VoiceLogic.BUCKETS) { -1f }
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            val until = SystemClock.elapsedRealtime() + MAX_MS
            var fed = false
            var float = false
            while (SystemClock.elapsedRealtime() < until) {
                if (!fed) {
                    val i = decoder.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            for (s in 0 until step) if (!extractor.advance()) break
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    if (info.size > 0) {
                        val pcm = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                        pcm.position(info.offset).limit(info.offset + info.size)
                        val level = loudness(pcm, float)
                        val at = (info.presentationTimeUs * VoiceLogic.BUCKETS / durationUs).toInt().coerceIn(0, VoiceLogic.BUCKETS - 1)
                        raw[at] = maxOf(raw[at], level)
                    }
                    decoder.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            if (raw.all { it < 0f }) return null
            return VoiceMemory.Wave(VoiceLogic.normalize(raw), durationUs / 1000)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
            source.close()
        }
    }

    private fun loudness(pcm: java.nio.ByteBuffer, float: Boolean): Float {
        var sum = 0.0
        var n = 0
        if (float) {
            val f = pcm.asFloatBuffer()
            while (f.hasRemaining()) { val v = f.get(); sum += v * v; n++ }
        } else {
            val s = pcm.asShortBuffer()
            while (s.hasRemaining()) { val v = s.get() / 32768.0; sum += v * v; n++ }
        }
        return if (n == 0) 0f else sqrt(sum / n).toFloat()
    }
}
