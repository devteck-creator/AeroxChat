package de.devteck.aeroxchat.util

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Welche Ausschnitte eines Kamerabilds nacheinander gelesen werden. Reine Funktion, per Unit-Test geprüft. */
internal object QrFrame {
    /**
     * Immer nur die quadratische Mitte. Scharf und in halber Größe: Das zweite hilft, wenn das Bild unscharf ist.
     * Hell auf dunkel gezeichnete Codes (App bis 2.1.0) kommen bei jedem zweiten Bild dazu.
     */
    fun sources(data: ByteArray, rowStride: Int, width: Int, height: Int, frame: Int): Sequence<LuminanceSource> = sequence {
        val side = minOf(width, height)
        val left = (width - side) / 2
        val top = (height - side) / 2
        val full = PlanarYUVLuminanceSource(data, rowStride, height, left, top, side, side, false)
        yield(full)
        val half = half(data, rowStride, left, top, side)
        yield(half)
        if (frame % 2 == 1) {
            yield(full.invert())
            yield(half.invert())
        }
    }

    private fun half(data: ByteArray, rowStride: Int, left: Int, top: Int, side: Int): LuminanceSource {
        val n = side / 2
        val out = ByteArray(n * n)
        for (y in 0 until n) {
            var i = (top + 2 * y) * rowStride + left
            val o = y * n
            for (x in 0 until n) {
                val sum = (data[i].toInt() and 0xFF) + (data[i + 1].toInt() and 0xFF) +
                    (data[i + rowStride].toInt() and 0xFF) + (data[i + rowStride + 1].toInt() and 0xFF)
                out[o + x] = (sum / 4).toByte()
                i += 2
            }
        }
        return PlanarYUVLuminanceSource(out, n, n, 0, 0, n, n, false)
    }
}

/** Liest QR-Codes aus dem Helligkeitsbild (Y-Ebene) einer Kameraaufnahme. */
private class QrAnalyzer(private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
    )
    private val done = AtomicBoolean(false)
    private var frame = 0

    private fun read(source: LuminanceSource): String? = try {
        reader.reset()
        reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
    } catch (_: Exception) {
        null
    }

    override fun analyze(image: ImageProxy) {
        try {
            if (done.get()) return
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val data = ByteArray(buffer.remaining())
            buffer.get(data)
            val text = QrFrame.sources(data, rowStride, image.width, image.height, frame++).firstNotNullOfOrNull { read(it) }
            if (!text.isNullOrBlank() && done.compareAndSet(false, true)) onText(text)
        } catch (_: Exception) {
            // Kein Code im Bild: weiter mit dem nächsten Bild.
        } finally {
            reader.reset()
            image.close()
        }
    }
}

/** Vollbild-Kamera, die QR-Codes direkt im Livebild erkennt. Die Kameraberechtigung muss schon erteilt sein. */
@Composable
fun LiveQrScanner(hint: String, onText: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val currentOnText by rememberUpdatedState(onText)
    val executor = androidx.compose.runtime.remember { Executors.newSingleThreadExecutor() }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                    val owner = ctx.findLifecycleOwner()
                    val providerFuture = ProcessCameraProvider.getInstance(ctx)
                    providerFuture.addListener({
                        try {
                            val provider = providerFuture.get()
                            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                            val analysis = ImageAnalysis.Builder()
                                .setResolutionSelector(
                                    androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                                        .setResolutionStrategy(
                                            androidx.camera.core.resolutionselector.ResolutionStrategy(
                                                android.util.Size(1920, 1080),
                                                androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                            )
                                        ).build()
                                )
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { it.setAnalyzer(executor, QrAnalyzer { text -> previewView.post { currentOnText(text) } }) }
                            provider.unbindAll()
                            if (owner != null) {
                                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                            }
                        } catch (_: Exception) {
                            previewView.post { onClose() }
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Schließen", tint = Color.White)
            }
            Text(
                hint,
                color = Color.White,
                fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try { ProcessCameraProvider.getInstance(context).get().unbindAll() } catch (_: Exception) {}
            executor.shutdown()
        }
    }
}

private fun Context.findLifecycleOwner(): LifecycleOwner? {
    var c: Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is LifecycleOwner) return c
        c = c.baseContext
    }
    return null
}
