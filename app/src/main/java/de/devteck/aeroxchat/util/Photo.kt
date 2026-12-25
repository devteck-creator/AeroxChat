package de.devteck.aeroxchat.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Kameras speichern Fotos oft liegend und vermerken die Drehung nur in den EXIF-Daten. */
object Photo {
    private fun rotation(bytes: ByteArray): Float = try {
        when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } catch (_: Exception) {
        0f
    }

    /** Dekodiert ein Bild und dreht es aufrecht. */
    fun decodeUpright(bytes: ByteArray): Bitmap? {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val degrees = rotation(bytes)
        if (degrees == 0f) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    }

    private const val MAX_SIDE = 1600
    private const val QUALITY = 80

    /**
     * Für frisch aufgenommene Fotos: aufrecht und verkleinert neu speichern, in voller Größe dauert der Weg durch Tor zu lange. Dabei fallen alle Metadaten weg
     * (auch ein Aufnahmeort, falls die Kamera-App einen eingetragen hat).
     */
    fun uprightWithoutMetadata(bytes: ByteArray): ByteArray {
        val full = decodeUpright(bytes) ?: throw IllegalStateException("Foto nicht lesbar")
        val scale = MAX_SIDE.toFloat() / maxOf(full.width, full.height)
        val bitmap = if (scale >= 1f) full else
            Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
        if (bitmap !== full) full.recycle()
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
