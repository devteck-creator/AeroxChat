package de.devteck.aeroxchat.call

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wandelt Sprache mit den Bordmitteln von Android um: Opus, wo das Handy es aufnehmen kann (ab Android 10), sonst AMR-WB.
 * Beide mit gleichbleibender Datenrate in Stücken von 20 ms.
 */
internal object VoiceCodec {
    const val RATE = 16_000
    const val SAMPLES = RATE / 1000 * CallPacket.PART_MS
    const val OPUS = MediaFormat.MIMETYPE_AUDIO_OPUS
    const val AMR = MediaFormat.MIMETYPE_AUDIO_AMR_WB
    private const val OPUS_BITS = 30_000 // 75 Byte je Stück
    private const val AMR_BITS = 23_850

    class Encoder(preferOpus: Boolean = true) {
        var opus = false
            private set
        private val codec: MediaCodec = (if (preferOpus) open(OPUS) else null)?.also { opus = true } ?: open(AMR) ?: throw IllegalStateException("kein Codec")
        private val info = MediaCodec.BufferInfo()
        private var at = 0L

        private fun open(mime: String): MediaCodec? {
            var c: MediaCodec? = null
            return try {
                c = MediaCodec.createEncoderByType(mime)
                c.configure(MediaFormat.createAudioFormat(mime, RATE, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, if (mime == OPUS) OPUS_BITS else AMR_BITS)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SAMPLES * 2)
                    if (mime == OPUS) setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
                c
            } catch (_: Exception) {
                c?.release()
                null
            }
        }

        fun encode(pcm: ShortArray, out: (ByteArray) -> Unit) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val b = codec.getInputBuffer(i)!!
                b.clear()
                b.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm)
                codec.queueInputBuffer(i, 0, pcm.size * 2, at, 0)
                at += CallPacket.PART_MS * 1000L
            }
            while (true) {
                val o = codec.dequeueOutputBuffer(info, 0)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return
                if (o < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    out(ByteArray(info.size).also { codec.getOutputBuffer(o)!!.apply { position(info.offset) }.get(it) })
                }
                codec.releaseOutputBuffer(o, false)
            }
        }

        fun close() = release(codec)
    }

    class Decoder(val opus: Boolean) {
        private val codec = MediaCodec.createDecoderByType(if (opus) OPUS else AMR)
        private val info = MediaCodec.BufferInfo()
        private var at = 0L

        /** Steht erst fest, wenn der erste Ton da ist. Opus kommt meist mit 48 kHz heraus. */
        var rate = if (opus) 48_000 else RATE
            private set

        init {
            try {
                codec.configure(MediaFormat.createAudioFormat(if (opus) OPUS else AMR, RATE, 1).apply { if (opus) describe(this) }, null, null, 0)
                codec.start()
            } catch (e: Exception) {
                codec.release()
                throw e
            }
        }

        /** Kopf, den Android vor dem ersten Stück verlangt. Der Anrufer schickt ihn nicht mit, er ist immer gleich. */
        private fun describe(f: MediaFormat) {
            val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".toByteArray()).put(1).put(1).putShort(PRE_SKIP.toShort()).putInt(RATE).putShort(0).put(0)
            head.flip()
            fun ns(v: Long) = (ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(v).flip() as ByteBuffer)
            f.setByteBuffer("csd-0", head)
            f.setByteBuffer("csd-1", ns(PRE_SKIP * 1_000_000_000L / 48_000))
            f.setByteBuffer("csd-2", ns(80_000_000L))
        }

        fun decode(frame: ByteArray, out: (ShortArray) -> Unit) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                codec.getInputBuffer(i)!!.apply { clear() }.put(frame)
                codec.queueInputBuffer(i, 0, frame.size, at, 0)
                at += CallPacket.PART_MS * 1000L
            }
            var wait = 5_000L
            while (true) {
                val o = codec.dequeueOutputBuffer(info, wait)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return
                if (o < 0) continue
                if (info.size > 0) {
                    val b = codec.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }.order(ByteOrder.nativeOrder()).asShortBuffer()
                    out(ShortArray(b.remaining()).also { b.get(it) })
                }
                codec.releaseOutputBuffer(o, false)
                wait = 0
            }
        }

        fun close() = release(codec)
    }

    private const val PRE_SKIP = 312

    private fun release(c: MediaCodec) {
        try { c.stop() } catch (_: Exception) {}
        c.release()
    }
}
