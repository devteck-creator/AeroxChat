package de.devteck.aeroxchat.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.math.abs

/** Mikrofon und Lautsprecher. Für Tests austauschbar. */
internal interface CallDevices {
    interface Mic { /** Wartet auf genau so viele Werte. false: geht nicht mehr. */ fun read(into: ShortArray): Boolean; fun close() }
    interface Speaker { fun write(pcm: ShortArray); fun close() }

    fun mic(): Mic
    fun speaker(rate: Int): Speaker
}

internal class RealDevices(context: Context) : CallDevices {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Die Berechtigung ist erteilt, bevor ein Anruf beginnt. */
    @SuppressLint("MissingPermission")
    override fun mic(): CallDevices.Mic {
        val min = AudioRecord.getMinBufferSize(VoiceCodec.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, VoiceCodec.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, VoiceCodec.SAMPLES * 2 * 4))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException("Mikrofon belegt") }
        val effects = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId) else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId) else null
        ).onEach { try { it.enabled = true } catch (_: Exception) {} }
        r.startRecording()
        return object : CallDevices.Mic {
            override fun read(into: ShortArray): Boolean {
                var n = 0
                while (n < into.size) {
                    val k = r.read(into, n, into.size - n)
                    if (k <= 0) return false
                    n += k
                }
                return true
            }

            override fun close() {
                effects.forEach { it.release() }
                try { r.stop() } catch (_: Exception) {}
                r.release()
            }
        }
    }

    override fun speaker(rate: Int): CallDevices.Speaker {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            maxOf(min, rate / 1000 * 40 * 2), AudioTrack.MODE_STREAM, audio.generateAudioSessionId()
        )
        t.play()
        return object : CallDevices.Speaker {
            override fun write(pcm: ShortArray) { if (t.write(pcm, 0, pcm.size) < 0) Thread.sleep(CallPacket.PART_MS.toLong()) }
            override fun close() {
                try { t.pause(); t.flush() } catch (_: Exception) {}
                t.release()
            }
        }
    }
}

/** Nimmt auf und spielt ab. Es wird nichts gespeichert: Ton liegt nur kurz im Arbeitsspeicher. */
internal class CallAudio(private val devices: CallDevices, private val passed: () -> Int, private val onBroken: () -> Unit) {
    private val buffer = PlayBuffer()
    private val ready = ConcurrentLinkedQueue<ByteArray>()

    @Volatile
    private var running = false

    /** Aufnahme stumm oder vom Telefon unterbrochen: Es geht Stille hinaus, in gleich vielen Paketen. */
    @Volatile
    var silent = false

    /** Vom Telefon unterbrochen: auch nichts abspielen. */
    @Volatile
    var held = false

    @Volatile
    var opus = true
        private set

    fun start() {
        if (running) return
        running = true
        thread(name = "anruf-mikrofon") { record() }
        thread(name = "anruf-ton") { play() }
    }

    fun stop() {
        running = false
    }

    /** Bis zu drei Stücke für das nächste Paket. */
    fun next(): List<ByteArray> {
        // Läuft die Uhr des Mikrofons etwas schneller, sammelt sich etwas an. Das Älteste fällt weg.
        while (ready.size > 2 * CallPacket.PARTS + 1) ready.poll()
        return ArrayList<ByteArray>(CallPacket.PARTS).apply { while (size < CallPacket.PARTS) add(ready.poll() ?: break) }
    }

    fun put(seq: Int, packet: CallPacket) {
        if (running) buffer.put(seq, packet, SystemClock.elapsedRealtime())
    }

    private fun record() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var mic: CallDevices.Mic? = null
        var encoder: VoiceCodec.Encoder? = null
        try {
            encoder = VoiceCodec.Encoder()
            opus = encoder.opus
            mic = devices.mic()
            val pcm = ShortArray(VoiceCodec.SAMPLES)
            while (running) {
                if (!mic.read(pcm)) break
                if (silent || held) pcm.fill(0)
                encoder.encode(pcm) { if (it.size <= CallPacket.MAX_AUDIO) ready.add(it) }
            }
            pcm.fill(0)
        } catch (e: Exception) {
            android.util.Log.e("CallAudio", "Aufnahme: $e")
        } finally {
            mic?.close()
            encoder?.close()
        }
        if (running) onBroken()
    }

    private fun play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var decoder: VoiceCodec.Decoder? = null
        var speaker: CallDevices.Speaker? = null
        var rate = 0
        val pcm = Pcm()
        var turn = 0
        try {
            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (pcm.size < pcm.chunk(rate)) buffer.take(now, passed())?.let { p ->
                    if (p.audio.isEmpty()) pcm.silence(CallPacket.STEP_MS, rate)
                    else {
                        val d = decoder?.takeIf { it.opus == p.opus } ?: VoiceCodec.Decoder(p.opus).also { decoder?.close(); decoder = it }
                        p.audio.forEach { a -> d.decode(a) { pcm.add(it) } }
                        if (d.rate != rate) {
                            speaker?.close()
                            speaker = null
                            rate = d.rate
                        }
                    }
                }
                if (rate == 0) rate = VoiceCodec.RATE
                val out = pcm.next(rate)
                // In leisen Momenten den Vorlauf anpassen, dort hört es niemand.
                val surplus = buffer.surplusMs(now)
                turn++
                if (surplus > 40 && out.full && (out.quiet || (surplus > 400 && turn % 5 == 0))) continue
                if (surplus < -60 && out.quiet) (speaker ?: devices.speaker(rate).also { speaker = it }).write(ShortArray(out.data.size))
                if (held) out.data.fill(0)
                (speaker ?: devices.speaker(rate).also { speaker = it }).write(out.data)
            }
        } catch (e: Exception) {
            android.util.Log.e("CallAudio", "Wiedergabe: $e")
            if (running) onBroken()
        } finally {
            decoder?.close()
            speaker?.close()
            pcm.clear()
        }
    }

    /** Fertiger Ton bis zum Abspielen. Fehlt etwas, blendet er weich in Stille und zurück, statt zu knacken. */
    internal class Pcm {
        /** [quiet]: echter Ton, aber leise. Eine Pause, weil etwas fehlt, zählt nicht dazu. */
        class Out(val data: ShortArray, val quiet: Boolean, val full: Boolean)

        private var data = ShortArray(0)
        private var last: Short = 0
        private var gap = true
        val size: Int get() = data.size

        fun chunk(rate: Int) = maxOf(1, rate / 1000 * CallPacket.PART_MS)
        fun add(more: ShortArray) { data += more }
        fun silence(ms: Int, rate: Int) { data += ShortArray(maxOf(rate, VoiceCodec.RATE) / 1000 * ms) }
        fun clear() { data.fill(0); data = ShortArray(0) }

        fun next(rate: Int): Out {
            val n = chunk(rate)
            val out = ShortArray(n)
            val have = minOf(n, data.size)
            data.copyInto(out, 0, 0, have)
            data = data.copyOfRange(have, data.size)
            val fade = minOf(n, rate / 200) // 5 ms
            if (gap) for (i in 0 until minOf(fade, have)) out[i] = (out[i] * i / fade).toShort()
            gap = have < n
            if (gap) {
                val from = if (have > 0) out[have - 1] else last
                for (i in 0 until minOf(fade, n - have)) out[have + i] = (from * (fade - i) / fade).toShort()
            }
            last = out[n - 1]
            return Out(out, !gap && out.sumOf { abs(it.toInt()) } / n < 200, !gap)
        }
    }
}
