package de.devteck.aeroxchat

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Zeigt, warum der Scanner auch invertierte (helle auf dunkle) QR-Codes lesen muss. */
class QrInvertedTest {
    private fun luma(content: String, lightOnDark: Boolean): Triple<ByteArray, Int, Int> {
        val size = 400
        val m = QRCodeWriter().encode(
            content, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H, EncodeHintType.MARGIN to 4)
        )
        val data = ByteArray(size * size) { i ->
            val dark = m.get(i % size, i / size)
            val v = if (dark != lightOnDark) 0 else 255
            v.toByte()
        }
        return Triple(data, size, size)
    }

    private fun source(t: Triple<ByteArray, Int, Int>) = PlanarYUVLuminanceSource(t.first, t.second, t.third, 0, 0, t.second, t.third, false)

    @Test
    fun darkOnLightReadsNormally() {
        val src = source(luma("AER-ABCD", false))
        assertEquals("AER-ABCD", QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src))).text)
    }

    @Test
    fun lightOnDarkNeedsInversion() {
        val t = luma("AER-ABCD", true)
        assertThrows(Exception::class.java) { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source(t)))) }
        assertEquals("AER-ABCD", QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source(t).invert()))).text)
    }
}
