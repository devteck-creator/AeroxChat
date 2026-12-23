package de.devteck.aeroxchat.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.util.LocalStorageManager
import de.devteck.aeroxchat.util.ViewOnce
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Platzhalter für ein Einmal-Medium: Das Medium selbst liegt nie als Vorschau im Chat. */
@Composable
fun ViewOnceBubble(message: ChatMessage, onOpen: () -> Unit) {
    val openable = ViewOnce.canOpen(message.isFromMe, message.viewOnce, message.viewed, message.isDeleted)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .width(220.dp)
            .clip12()
            .background(AppSurfaceVariant)
            .border(1.dp, if (openable) AppAccent else AppTextMuted.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .then(if (openable) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(horizontal = 14.dp, vertical = 14.dp)
    ) {
        Icon(
            imageVector = if (message.viewed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            contentDescription = null,
            tint = if (openable) AppAccent else AppTextMuted,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = ViewOnce.label(message.msgType, message.isFromMe, message.viewed),
            fontSize = 14.sp,
            color = if (openable) AppAccent else AppTextMuted,
            modifier = Modifier.padding(start = 10.dp)
        )
    }
}

private fun Modifier.clip12(): Modifier = this.then(Modifier.clip(RoundedCornerShape(12.dp)))

/**
 * Zeigt ein Einmal-Medium aus dem Arbeitsspeicher. Die Datei auf dem Gerät ist beim Öffnen schon gelöscht.
 * Das Fenster sperrt Screenshots, auch wenn der Schutz in den Einstellungen aus ist.
 */
@Composable
fun ViewOnceViewer(isVideo: Boolean, bytes: ByteArray?, onClose: () -> Unit) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var videoFile by remember { mutableStateOf<File?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(bytes) {
        withContext(Dispatchers.IO) {
            try {
                if (bytes == null || bytes.isEmpty()) {
                    failed = true
                } else if (isVideo) {
                    val f = File(context.cacheDir, "vid_once_${System.nanoTime()}.mp4")
                    f.writeBytes(bytes)
                    videoFile = f
                } else {
                    val bmp = de.devteck.aeroxchat.util.Photo.decodeUpright(bytes)
                    if (bmp == null) failed = true else bitmap = bmp
                }
            } catch (_: Exception) {
                failed = true
            } finally {
                if (bytes != null) CryptoManager.wipeMemory(bytes)
            }
        }
    }
    LaunchedEffect(failed) {
        if (failed) {
            Toast.makeText(context, "Das Medium ist nicht mehr verfügbar", Toast.LENGTH_SHORT).show()
            onClose()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            videoFile?.let { LocalStorageManager.wipeFileSecurely(it) }
        }
    }

    bitmap?.let { bmp ->
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Einmal-Foto",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                Text(
                    text = "Einmal ansehbar · wird beim Schließen gelöscht",
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 32.dp)
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .size(42.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                ) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Schließen", tint = Color.White)
                }
            }
        }
    }
    videoFile?.let { file ->
        VideoPlayerDialog(file = file, onDismiss = onClose, secure = true)
    }
}
