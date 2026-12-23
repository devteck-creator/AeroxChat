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

    /**
     * Für frisch aufgenommene Fotos: aufrecht neu speichern. Dabei fallen alle Metadaten weg
     * (auch ein Aufnahmeort, falls die Kamera-App einen eingetragen hat).
     */
    fun uprightWithoutMetadata(bytes: ByteArray): ByteArray {
        val bitmap = decodeUpright(bytes) ?: throw IllegalStateException("Foto nicht lesbar")
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
