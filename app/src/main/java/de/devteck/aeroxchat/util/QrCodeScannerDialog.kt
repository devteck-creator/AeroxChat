package de.devteck.aeroxchat.util

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

@Composable
fun QrCodeScannerDialog(
    onDismiss: () -> Unit,
    /** Gelesener Kontakt-Code. fromCamera: direkt mit der Kamera gescannt, nicht aus einem Foto. */
    onQrScanned: (result: de.devteck.aeroxchat.crypto.ContactQr.Result, fromCamera: Boolean) -> Unit = { _, _ -> },
    /** Wenn gesetzt, wird der gescannte Text unverändert hierhin gegeben (statt als Kontakt gelesen). */
    onRawText: ((String) -> Unit)? = null,
    title: String = "QR-Code scannen",
    hint: String = "Scanne den QR-Code am besten direkt vom Handy deines Kontakts. Nur dann gilt der Kontakt als geprüft."
) {
    val context = LocalContext.current

    var showLive by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    fun handleText(rawText: String, fromCamera: Boolean) {
        if (rawText.isNotBlank() && onRawText != null) {
            onRawText(rawText)
        } else if (rawText.isNotBlank()) {
            onQrScanned(de.devteck.aeroxchat.crypto.ContactQr.parse(rawText), fromCamera)
        } else {
            Toast.makeText(context, "Kein QR-Code erkannt", Toast.LENGTH_SHORT).show()
        }
    }

    // Decode QR bitmap helper (Foto aus der Galerie)
    fun decodeQrFromBitmap(bitmap: Bitmap) {
        try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

            val source = RGBLuminanceSource(width, height, pixels)
            val binarizer = HybridBinarizer(source)
            val binaryBitmap = BinaryBitmap(binarizer)

            val reader = MultiFormatReader()
            val result = try {
                reader.decode(binaryBitmap)
            } catch (_: Exception) {
                // Hell auf dunkel gezeichnete Codes (wie der eigene) brauchen die Umkehrung.
                reader.reset()
                reader.decode(BinaryBitmap(HybridBinarizer(source.invert())))
            }

            handleText(result.text, fromCamera = false)
        } catch (_: Exception) {
            Toast.makeText(context, "QR-Code konnte nicht gelesen werden", Toast.LENGTH_SHORT).show()
        }
    }

    // Permission launcher for Camera
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showLive = true
        } else {
            Toast.makeText(context, "Kamera-Berechtigung wurde verweigert", Toast.LENGTH_SHORT).show()
        }
    }

    // Gallery image picker launcher
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.openInputStream(uri)?.use { inputStream ->
                    val bitmap = BitmapFactory.decodeStream(inputStream)
                    if (bitmap != null) {
                        decodeQrFromBitmap(bitmap)
                    } else {
                        Toast.makeText(context, "Foto konnte nicht geladen werden", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                Toast.makeText(context, "Fehler beim Laden des Fotos", Toast.LENGTH_SHORT).show()
            }
        }
    }

    if (showLive) {
        LiveQrScanner(
            hint = hint,
            onText = { text -> showLive = false; handleText(text, fromCamera = true) },
            onClose = { showLive = false }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppSurface,
        title = {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = hint,
                    fontSize = 13.sp,
                    color = AppTextMuted
                )

                Button(
                    onClick = {
                        val hasPermission = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED

                        if (hasPermission) {
                            showLive = true
                        } else {
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = "Kamera",
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Kamera öffnen", fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = { galleryLauncher.launch("image/*") },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppAccent),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = "Galerie",
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Foto aus Galerie wählen", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen", color = AppTextMuted)
            }
        }
    )
}
