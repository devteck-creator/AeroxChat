package de.devteck.aeroxchat

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import de.devteck.aeroxchat.util.QrFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrFrameTest {
    // So lang wie ein echter Kontakt-Code mit Schlüssel und Einladung.
    private val text = "{\"id\":\"AER-0123-4567-89AB\",\"key\":\"" + "aB3/x+".repeat(48).take(290) + "\"}"

    private fun read(inverted: Boolean, frame: Int, stride: Int = 1984, w: Int = 1920, h: Int = 1080, scale: Int = 10): List<String?> {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 4))
        assertTrue("Kästchen: ${m.width}", m.width <= 65 + 8)
        val x0 = (w - m.width * scale) / 2; val y0 = (h - m.height * scale) / 2
        val data = ByteArray(stride * h) { 90 }
        for (y in 0 until m.height * scale) for (x in 0 until m.width * scale)
            data[(y0 + y) * stride + x0 + x] = (if (m.get(x / scale, y / scale) != inverted) 20 else 230).toByte()
        return QrFrame.sources(data, stride, w, h, frame).map { s ->
            try { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(s)), mapOf(DecodeHintType.TRY_HARDER to true)).text } catch (_: Exception) { null }
        }.toList()
    }

    @Test
    fun readsDarkOnLightWithinOneFrame() {
        // Vom kleinen bis zum bildfüllenden Code: Eine der beiden Größen reicht.
        for (scale in 3..14) read(inverted = false, frame = 0, scale = scale).let { r ->
            assertEquals(2, r.size)
            assertTrue("Kästchen mit $scale Pixeln", r.any { it == text })
        }
    }

    @Test
    fun readsCodesOfOlderVersions() {
        assertTrue(read(inverted = true, frame = 0).all { it == null })
        assertEquals(listOf(null, null, text, text), read(inverted = true, frame = 1))
    }

    @Test
    fun handlesPortraitAndOddSizes() = assertTrue(read(inverted = false, frame = 0, stride = 1081, w = 1081, h = 1921).any { it == text })
}
