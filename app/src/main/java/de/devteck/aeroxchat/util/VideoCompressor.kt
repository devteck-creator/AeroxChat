package de.devteck.aeroxchat.util

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * Verkleinert zu große Videos, damit sie in die Größenbegrenzung passen.
 * Die kürzere Bildseite wird auf höchstens 1080 Pixel (Full HD) begrenzt, die Bitrate richtet sich nach der Länge.
 */
@OptIn(UnstableApi::class)
object VideoCompressor {
    const val MAX_SHORT_SIDE = 1080
    private const val AUDIO_BITRATE = 128_000L
    private const val MIN_VIDEO_BITRATE = 600_000L
    private const val MAX_VIDEO_BITRATE = 10_000_000L

    /** Passende Videobitrate, damit [targetBytes] bei [durationMs] eingehalten werden (mit 10 % Reserve). */
    fun bitrateFor(targetBytes: Long, durationMs: Long): Int {
        val seconds = durationMs.coerceAtLeast(1_000L) / 1000.0
        val total = (targetBytes * 8 * 0.9 / seconds).toLong()
        return (total - AUDIO_BITRATE).coerceIn(MIN_VIDEO_BITRATE, MAX_VIDEO_BITRATE).toInt()
    }

    /** Zielgröße (gerade Zahlen), die kürzere Seite höchstens [MAX_SHORT_SIDE]. */
    fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        val shortSide = minOf(width, height)
        val scale = if (shortSide > MAX_SHORT_SIDE) MAX_SHORT_SIDE.toFloat() / shortSide else 1f
        val w = ((width * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val h = ((height * scale).toInt() / 2 * 2).coerceAtLeast(2)
        return w to h
    }

    /** Gibt true zurück, wenn [output] fertig geschrieben wurde. */
    suspend fun compress(
        context: Context,
        input: Uri,
        output: File,
        width: Int,
        height: Int,
        videoBitrate: Int
    ): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder().setBitrate(videoBitrate).build()
                )
                .build()
            val transformer = Transformer.Builder(context.applicationContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (cont.isActive) cont.resume(false)
                    }
                })
                .build()
            val item = EditedMediaItem.Builder(MediaItem.fromUri(input))
                .setEffects(
                    Effects(
                        emptyList(),
                        listOf(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
                    )
                )
                .build()
            cont.invokeOnCancellation { transformer.cancel() }
            try {
                transformer.start(item, output.absolutePath)
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(false)
            }
        }
    }
}
