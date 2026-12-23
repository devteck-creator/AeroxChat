package de.devteck.aeroxchat.ui.chat

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds


@Composable
fun VideoMessageBubble(
    message: ChatMessage,
    onPlayVideo: (File) -> Unit
) {
    val context = LocalContext.current
    var videoFile by remember(message.id) { mutableStateOf<File?>(null) }
    var thumbnail by remember(message.id) { mutableStateOf<Bitmap?>(null) }
    var durationText by remember(message.id) { mutableStateOf<String?>(null) }
    var isDecoding by remember(message.id) { mutableStateOf(true) }

    LaunchedEffect(message.id, message.text) {
        withContext(Dispatchers.IO) {
            try {
                // Gesendete und empfangene Videos liegen als (verschlüsselte) Datei; ältere als Base64-Text.
                val source = File(message.text)
                val bytes = if (source.isFile) {
                    de.devteck.aeroxchat.crypto.SecureFileStore.readBytes(source)
                } else {
                    android.util.Base64.decode(message.text, android.util.Base64.NO_WRAP)
                }
                val file = File(context.cacheDir, "vid_${message.id}.mp4")
                if (!file.exists() || file.length() != bytes.size.toLong()) {
                    file.writeBytes(bytes)
                }
                CryptoManager.wipeMemory(bytes)
                videoFile = file

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    thumbnail = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (durMs > 0L) {
                        val totalSecs = durMs / 1000
                        val mins = totalSecs / 60
                        val secs = totalSecs % 60
                        durationText = String.format(Locale.getDefault(), "%d:%02d", mins, secs)
                    }
                } catch (_: Exception) {
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            } finally {
                isDecoding = false
            }
        }
    }

    Box(
        modifier = Modifier
            .size(240.dp, 160.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppBackground)
            .clickable {
                videoFile?.let { file ->
                    onPlayVideo(file)
                } ?: run {
                    if (!isDecoding) {
                        Toast.makeText(context, "Fehler beim Laden des Videos", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail!!.asImageBitmap(),
                contentDescription = "Video-Vorschau",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
            )
        }

        if (isDecoding) {
            CircularProgressIndicator(color = AppAccent, modifier = Modifier.size(28.dp))
        } else {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier.size(54.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Video abspielen",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
        }

        durationText?.let { dur ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
            ) {
                Text(
                    text = dur,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
fun VideoPlayerDialog(
    file: File,
    onDismiss: () -> Unit,
    /** Sperrt Screenshots und Bildschirmaufnahmen im Player-Fenster, auch wenn der Schutz in den Einstellungen aus ist. */
    secure: Boolean = false
) {
    val context = LocalContext.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            securePolicy = if (secure) androidx.compose.ui.window.SecureFlagPolicy.SecureOn else androidx.compose.ui.window.SecureFlagPolicy.Inherit
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            var videoViewRef by remember { mutableStateOf<VideoView?>(null) }
            var isPlaying by remember { mutableStateOf(true) }
            var isCompleted by remember { mutableStateOf(false) }
            var currentPositionMs by remember { mutableLongStateOf(0L) }
            var durationMs by remember { mutableLongStateOf(0L) }
            var areControlsVisible by remember { mutableStateOf(true) }

            DisposableEffect(Unit) {
                onDispose {
                    try {
                        videoViewRef?.stopPlayback()
                    } catch (_: Exception) {}
                }
            }

            LaunchedEffect(isPlaying) {
                while (isPlaying) {
                    videoViewRef?.let { vv ->
                        if (vv.isPlaying) {
                            currentPositionMs = vv.currentPosition.toLong()
                        }
                    }
                    delay(200.milliseconds)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        areControlsVisible = !areControlsVisible
                    },
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoPath(file.absolutePath)
                            setOnPreparedListener { mp ->
                                mp.isLooping = false
                                durationMs = duration.toLong().coerceAtLeast(0L)
                                start()
                                isPlaying = true
                            }
                            setOnCompletionListener {
                                isPlaying = false
                                isCompleted = true
                                currentPositionMs = durationMs
                            }
                            setOnErrorListener { _, _, _ ->
                                Toast.makeText(ctx, "Video konnte nicht abgespielt werden", Toast.LENGTH_SHORT).show()
                                true
                            }
                            videoViewRef = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                )

                AnimatedVisibility(
                    visible = areControlsVisible || !isPlaying,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier.size(64.dp)
                    ) {
                        IconButton(
                            onClick = {
                                videoViewRef?.let { vv ->
                                    if (isCompleted) {
                                        vv.seekTo(0)
                                        vv.start()
                                        isCompleted = false
                                        isPlaying = true
                                    } else if (vv.isPlaying) {
                                        vv.pause()
                                        isPlaying = false
                                    } else {
                                        vv.start()
                                        isPlaying = true
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Icon(
                                imageVector = when {
                                    isCompleted -> Icons.Default.PlayArrow
                                    isPlaying -> Icons.Default.Pause
                                    else -> Icons.Default.PlayArrow
                                },
                                contentDescription = if (isPlaying) "Pause" else "Abspielen",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = areControlsVisible,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Schließen",
                                tint = Color.White
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Video",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                }
            }

            AnimatedVisibility(
                visible = areControlsVisible,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    val progressFraction = if (durationMs > 0) (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                    Slider(
                        value = progressFraction,
                        onValueChange = { frac ->
                            val target = (frac * durationMs).toInt()
                            videoViewRef?.seekTo(target)
                            currentPositionMs = target.toLong()
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = AppAccent,
                            activeTrackColor = AppAccent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val curSecs = currentPositionMs / 1000
                        val totSecs = durationMs / 1000
                        val curTime = String.format(Locale.getDefault(), "%d:%02d", curSecs / 60, curSecs % 60)
                        val totTime = String.format(Locale.getDefault(), "%d:%02d", totSecs / 60, totSecs % 60)
                        Text(text = curTime, color = Color.White, fontSize = 12.sp)
                        Text(text = totTime, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
