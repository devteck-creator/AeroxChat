@file:Suppress("UNUSED_IMPORT", "UsePropertyAccessSyntax", "ConstantConditionIf", "DEPRECATION", "OPT_IN_USAGE")

package de.devteck.aeroxchat.ui.chat

import android.widget.Toast
import org.json.JSONObject
import android.net.Uri
import android.graphics.Bitmap
import android.media.MediaRecorder
import android.media.MediaPlayer
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.LocalStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Größtes erlaubtes Medium (Video, Foto, Sprachnachricht) vor dem Base64-Versand. Der Server hält alles im RAM. */
const val MAX_MEDIA_BYTES = 40L * 1024 * 1024

/** Liest die Drehung aus den EXIF-Daten (0, 90, 180 oder 270 Grad); 0 bei Fehlern. */
fun getExifRotation(context: android.content.Context, uri: android.net.Uri): Float = try {
    context.contentResolver.openInputStream(uri)?.use { input ->
        when (android.media.ExifInterface(input).getAttributeInt(
            android.media.ExifInterface.TAG_ORIENTATION,
            android.media.ExifInterface.ORIENTATION_NORMAL
        )) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } ?: 0f
} catch (_: Exception) {
    0f
}

/** Videos bis zu dieser Größe werden unverändert (in Originalqualität, auch 4K) gesendet. */
private const val ORIGINAL_VIDEO_BYTES = 38L * 1024 * 1024

/**
 * Bereitet ein Video zum Senden vor: passt es in die Grenze, bleibt es unverändert.
 * Sonst wird es auf höchstens Full HD verkleinert, mit einer Bitrate passend zur Länge.
 * Gibt null zurück (mit Hinweis), wenn es nicht geht oder auch verkleinert noch zu groß ist.
 */
private suspend fun prepareVideoBytes(context: android.content.Context, uri: android.net.Uri): ByteArray? {
    val size = uriSizeBytes(context, uri)
    var compressed: File? = null
    try {
        val bytes = if (size in 1..ORIGINAL_VIDEO_BYTES) {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
        } else {
            var w = 0
            var h = 0
            var durationMs = 0L
            val retriever = android.media.MediaMetadataRetriever()
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { retriever.setDataSource(it.fileDescriptor) }
                fun meta(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
                w = meta(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                h = meta(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                val rot = meta(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt()
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
                durationMs = meta(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            } catch (_: Exception) {
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
            if (w <= 0 || h <= 0) {
                withContext(Dispatchers.Main) { Toast.makeText(context, "Video konnte nicht gelesen werden", Toast.LENGTH_LONG).show() }
                return null
            }
            withContext(Dispatchers.Main) { Toast.makeText(context, "Video wird verkleinert …", Toast.LENGTH_SHORT).show() }
            val out = File(context.cacheDir, "cmp_${System.currentTimeMillis()}.mp4")
            compressed = out
            val (tw, th) = de.devteck.aeroxchat.util.VideoCompressor.targetSize(w, h)
            val bitrate = de.devteck.aeroxchat.util.VideoCompressor.bitrateFor(ORIGINAL_VIDEO_BYTES, durationMs)
            val ok = de.devteck.aeroxchat.util.VideoCompressor.compress(context, uri, out, tw, th, bitrate)
            if (!ok || !out.exists() || out.length() == 0L) {
                withContext(Dispatchers.Main) { Toast.makeText(context, "Video konnte nicht verkleinert werden", Toast.LENGTH_LONG).show() }
                return null
            }
            out.readBytes()
        }
        if (bytes.size > MAX_MEDIA_BYTES) {
            withContext(Dispatchers.Main) { Toast.makeText(context, "Video zu lang (max. 40 MB)", Toast.LENGTH_LONG).show() }
            return null
        }
        return if (bytes.isEmpty()) null else bytes
    } finally {
        compressed?.let { LocalStorageManager.wipeFileSecurely(it) }
    }
}

private fun uriSizeBytes(context: android.content.Context, uri: android.net.Uri): Long = try {
    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
} catch (_: Exception) {
    -1L
}

/** System notices (chat started, chat cleared, contact removed ...) are shown as a centered banner, not as a bubble. */
fun isSystemNotice(msg: ChatMessage): Boolean =
    msg.msgType == "system" ||
        msg.msgType == "notice" ||
        msg.text == "Chat gestartet" ||
        msg.text.startsWith("[TRIVOR_") ||
        msg.text.startsWith("⚠️") ||
        msg.timestamp <= 1000L

fun getMessageReplyPreview(msg: ChatMessage): String {
    return when (msg.msgType) {
        "image" -> "Bild"
        "video" -> "Video"
        "audio" -> "Sprachnachricht"
        "file" -> {
            try {
                val obj = JSONObject(msg.text)
                val fn = obj.optString("filename", "Datei")
                "$fn"
            } catch (_: Exception) {
                "Datei"
            }
        }
        else -> {
            if (LocalStorageManager.looksLikeBase64Data(msg.text, 200)) {
                "Sprachnachricht"
            } else {
                msg.text.take(150)
            }
        }
    }
}

@Composable
fun ChatScreen(
    contact: Contact,
    viewModel: OnboardingViewModel,
    /** Aus der Suche über alle Chats: Suchbegriff, der in der Chat-Suche vorbelegt wird. */
    initialSearch: String = "",
    /** Nachricht, zu der der Chat springt. */
    jumpToMessageId: String? = null,
    onBack: () -> Unit
) {
    val handleBack = remember {
        {
            LocalStorageManager.activeChatId = null
            onBack()
        }
    }
    BackHandler(onBack = handleBack)

    // Suche im Chat
    var searchOpen by remember { mutableStateOf(initialSearch.isNotBlank()) }
    var searchQuery by remember { mutableStateOf(initialSearch) }
    var pendingJump by remember { mutableStateOf(jumpToMessageId) }
    var searchIndex by remember { mutableIntStateOf(0) }
    BackHandler(enabled = searchOpen) { searchOpen = false; searchQuery = "" }

    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val coroutineScope = rememberCoroutineScope()

    var messageInput by remember { mutableStateOf("") }
    var highlightedMessageId by remember { mutableStateOf<String?>(null) }
    val recorder = remember { VoiceRecorder(context, coroutineScope) }
    val voice = remember { VoicePlayer(context, coroutineScope) }
    val images = remember { ChatImages() }

    DisposableEffect(Unit) {
        onDispose {
            recorder.cancel()
            voice.dispose()
        }
    }
    // App verlassen: Aufnahme anhalten, sie wartet dann auf „Weiter“ oder „Senden“.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        if (recorder.isActive && !recorder.isPaused) recorder.togglePause()
    }
    // Während der Aufnahme bleibt der Bildschirm an, sonst sperrt sich die App und verwirft sie.
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(recorder.isActive) {
        view.keepScreenOn = recorder.isActive
        onDispose { view.keepScreenOn = false }
    }

    val startAudioRecording: () -> Boolean = {
        voice.pause()
        recorder.start().also { if (!it) Toast.makeText(context, "Fehler beim Starten der Aufnahme", Toast.LENGTH_SHORT).show() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startAudioRecording()
        } else {
            Toast.makeText(context, "Mikrofon-Berechtigung erforderlich", Toast.LENGTH_SHORT).show()
        }
    }

    val startCall: () -> Unit = {
        voice.pause()
        val problem = de.devteck.aeroxchat.call.Calls.start(context, contact.trivorId)
        if (problem == null) de.devteck.aeroxchat.call.CallActivity.open(context) else Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
    }
    val callPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCall() else Toast.makeText(context, "Mikrofon-Berechtigung erforderlich", Toast.LENGTH_SHORT).show()
    }

    val startRecording: () -> Boolean = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startAudioRecording()
        else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            false
        }
    }

    var replyingToMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var showContactProfileDialog by remember { mutableStateOf(false) }
    var messageToManage by remember { mutableStateOf<ChatMessage?>(null) }
    // Einmal ansehbare Medien: Schalter für das nächste Foto/Video und das gerade geöffnete Medium
    var viewOnceNext by remember { mutableStateOf(false) }
    var onceOpen by remember { mutableStateOf(false) }
    var onceIsVideo by remember { mutableStateOf(false) }
    var onceBytes by remember { mutableStateOf<ByteArray?>(null) }
    var messageToEdit by remember { mutableStateOf<ChatMessage?>(null) }
    var editInputText by remember { mutableStateOf("") }
    var viewerBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var viewerVideoFile by remember { mutableStateOf<File?>(null) }
    var showAttachSheet by remember { mutableStateOf(false) }

    // Schlüssel persönlich geprüft? Aktualisiert sich, sobald der Kontakt geprüft oder ein Schlüssel gespeichert wird.
    val contactChecked by produceState(false, uiState.trivorId, uiState.publicKeyBase64) {
        suspend fun load() = withContext(Dispatchers.IO) {
            LocalStorageManager.getContacts(context).firstOrNull { it.trivorId == contact.trivorId }
                ?.let { de.devteck.aeroxchat.crypto.SafetyNumber.isChecked(uiState.trivorId, uiState.publicKeyBase64, it) } ?: false
        }
        value = load()
        LocalStorageManager.changes.collect { value = load() }
    }
    val removedByPeer by produceState(contact.removedByPeer) {
        LocalStorageManager.changes.collect {
            value = withContext(Dispatchers.IO) {
                LocalStorageManager.getContacts(context).firstOrNull { it.trivorId == contact.trivorId }?.removedByPeer ?: false
            }
        }
    }
    val messages = remember { mutableStateListOf<ChatMessage>().also { it.addAll(LocalStorageManager.getChatMessages(context, contact.trivorId)) } }
    val listState = rememberLazyListState()
    val networkClient = remember { SecureNetworkClient("https://trivor.devteck.de/api/v1") }



    val sendMedia: (Uri, Boolean, Float, android.graphics.RectF?) -> Unit = { uri, isVideo, rotation, cropRect ->
        val msgType = if (isVideo) "video" else "image"
        val once = viewOnceNext
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val bytes = if (!isVideo) {
                    val inputStream = context.contentResolver.openInputStream(uri)
                    var bmp = android.graphics.BitmapFactory.decodeStream(inputStream)
                    inputStream?.close()

                    val autoExif = getExifRotation(context, uri)
                    val totalRotation = (rotation + autoExif) % 360f

                    if (totalRotation != 0f && bmp != null) {
                        val matrix = android.graphics.Matrix().apply { postRotate(totalRotation) }
                        val rotated = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                        if (rotated != bmp) bmp.recycle()
                        bmp = rotated
                    }

                    if (cropRect != null && bmp != null) {
                        val cropL = (cropRect.left * bmp.width).toInt().coerceIn(0, bmp.width - 1)
                        val cropT = (cropRect.top * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                        val cropW = ((cropRect.right - cropRect.left) * bmp.width).toInt().coerceIn(1, bmp.width - cropL)
                        val cropH = ((cropRect.bottom - cropRect.top) * bmp.height).toInt().coerceIn(1, bmp.height - cropT)
                        val cropped = android.graphics.Bitmap.createBitmap(bmp, cropL, cropT, cropW, cropH)
                        if (cropped != bmp) bmp.recycle()
                        bmp = cropped
                    }

                    val maxWidth = 1024
                    val maxHeight = 1024
                    var width = bmp.width
                    var height = bmp.height
                    if (width > maxWidth || height > maxHeight) {
                        val ratio = width.toFloat() / height.toFloat()
                        if (ratio > 1) {
                            width = maxWidth
                            height = (maxWidth / ratio).toInt()
                        } else {
                            height = maxHeight
                            width = (maxHeight * ratio).toInt()
                        }
                    }
                    val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, width, height, true)
                    if (bmp != scaled) bmp.recycle()
                    val out = java.io.ByteArrayOutputStream()
                    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, out)
                    scaled.recycle()
                    out.toByteArray()
                } else {
                    prepareVideoBytes(context, uri) ?: return@launch
                }

                if (bytes.isNotEmpty()) {
                    val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    val ext = if (isVideo) "mp4" else "jpg"
                    val mediaFile = File(context.filesDir, "media_${System.currentTimeMillis()}.$ext")
                    if (!once) de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(mediaFile, bytes)
                    CryptoManager.wipeMemory(bytes)

                    val newMsg = ChatMessage(
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        text = if (once) "" else mediaFile.absolutePath,
                        isFromMe = true,
                        msgType = msgType,
                        viewOnce = once
                    )
                    withContext(Dispatchers.Main) {
                        replyingToMessage = null
                        viewOnceNext = false
                        messages.add(newMsg)
                    }
                    LocalStorageManager.saveChatMessage(context, contact.trivorId, newMsg)

                    val contacts = LocalStorageManager.getContacts(context)
                    val timeFmt = LocalStorageManager.formatTimestamp(newMsg.timestamp)
                    val previewText = if (msgType == "video") "Video" else "Bild"
                    val updatedContacts = contacts.map { c ->
                        if (c.trivorId == contact.trivorId) {
                            c.copy(lastMessage = previewText, lastMessageTime = timeFmt)
                        } else {
                            c
                        }
                    }
                    LocalStorageManager.saveContacts(context, updatedContacts)

                    val envelope = EncryptedMessageEnvelope(
                        messageId = newMsg.id,
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        encryptedPayloadBase64 = base64Data,
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE",
                        msgType = de.devteck.aeroxchat.util.ViewOnce.wireType(msgType, once)
                    )
                    de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope, contact.trivorId, newMsg.id)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Fehler beim Senden der Mediendatei", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val videoCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                sendMedia(uri, true, 0f, null)
            }
        }
    }



    var cameraPhotoFile by remember { mutableStateOf<File?>(null) }
    val highResCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success && cameraPhotoFile != null && cameraPhotoFile!!.exists()) {
            val once = viewOnceNext
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    // Aufrecht drehen und Metadaten entfernen, sonst kommt das Foto quer an.
                    val bytes = de.devteck.aeroxchat.util.Photo.uprightWithoutMetadata(cameraPhotoFile!!.readBytes())
                    LocalStorageManager.wipeFileSecurely(cameraPhotoFile)
                    cameraPhotoFile = null

                    if (bytes.isNotEmpty()) {
                        val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        val mediaFile = File(context.filesDir, "media_${System.currentTimeMillis()}.jpg")
                        if (!once) de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(mediaFile, bytes)
                        CryptoManager.wipeMemory(bytes)

                        val newMsg = ChatMessage(
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            text = if (once) "" else mediaFile.absolutePath,
                            isFromMe = true,
                            msgType = "image",
                        viewOnce = once
                        )
                        withContext(Dispatchers.Main) {
                            replyingToMessage = null
                            viewOnceNext = false
                            messages.add(newMsg)
                        }
                        LocalStorageManager.saveChatMessage(context, contact.trivorId, newMsg)

                        val contacts = LocalStorageManager.getContacts(context)
                        val timeFmt = LocalStorageManager.formatTimestamp(newMsg.timestamp)
                        val updatedContacts = contacts.map { c ->
                            if (c.trivorId == contact.trivorId) {
                                c.copy(lastMessage = "Bild", lastMessageTime = timeFmt)
                            } else c
                        }
                        LocalStorageManager.saveContacts(context, updatedContacts)

                        val envelope = EncryptedMessageEnvelope(
                            messageId = newMsg.id,
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            encryptedPayloadBase64 = base64Data,
                            ivBase64 = "MOCK_IV",
                            signatureBase64 = "MOCK_SIGNATURE",
                            msgType = de.devteck.aeroxchat.util.ViewOnce.wireType("image", once)
                        )
                        de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope, contact.trivorId, newMsg.id)
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Fehler beim Senden des Fotos", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    var cameraVideoFile by remember { mutableStateOf<File?>(null) }
    val highResVideoLauncher = rememberLauncherForActivityResult(
        contract = LimitedCaptureVideo()
    ) { success ->
        if (success && cameraVideoFile != null && cameraVideoFile!!.exists()) {
            val once = viewOnceNext
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val camFile = cameraVideoFile!!
                    cameraVideoFile = null
                    val bytes = try {
                        prepareVideoBytes(context, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", camFile))
                    } finally {
                        LocalStorageManager.wipeFileSecurely(camFile)
                    } ?: return@launch

                    if (bytes.isNotEmpty()) {
                        val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        val mediaFile = File(context.filesDir, "media_${System.currentTimeMillis()}.mp4")
                        if (!once) de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(mediaFile, bytes)
                        CryptoManager.wipeMemory(bytes)

                        val newMsg = ChatMessage(
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            text = if (once) "" else mediaFile.absolutePath,
                            isFromMe = true,
                            msgType = "video",
                        viewOnce = once
                        )
                        withContext(Dispatchers.Main) {
                            replyingToMessage = null
                            viewOnceNext = false
                            messages.add(newMsg)
                        }
                        LocalStorageManager.saveChatMessage(context, contact.trivorId, newMsg)

                        val contacts = LocalStorageManager.getContacts(context)
                        val timeFmt = LocalStorageManager.formatTimestamp(newMsg.timestamp)
                        val updatedContacts = contacts.map { c ->
                            if (c.trivorId == contact.trivorId) {
                                c.copy(lastMessage = "Video", lastMessageTime = timeFmt)
                            } else c
                        }
                        LocalStorageManager.saveContacts(context, updatedContacts)

                        val envelope = EncryptedMessageEnvelope(
                            messageId = newMsg.id,
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            encryptedPayloadBase64 = base64Data,
                            ivBase64 = "MOCK_IV",
                            signatureBase64 = "MOCK_SIGNATURE",
                            msgType = de.devteck.aeroxchat.util.ViewOnce.wireType("video", once)
                        )
                        de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope, contact.trivorId, newMsg.id)
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Fehler beim Senden des Videos", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }



    val sendBitmapMedia: (Bitmap, android.graphics.RectF?) -> Unit = { initialBmp, cropRect ->
        coroutineScope.launch(Dispatchers.IO) {
            try {
                var bmp = initialBmp

                if (cropRect != null && bmp != null) {
                    val cropL = (cropRect.left * bmp.width).toInt().coerceIn(0, bmp.width - 1)
                    val cropT = (cropRect.top * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                    val cropW = ((cropRect.right - cropRect.left) * bmp.width).toInt().coerceIn(1, bmp.width - cropL)
                    val cropH = ((cropRect.bottom - cropRect.top) * bmp.height).toInt().coerceIn(1, bmp.height - cropT)
                    val cropped = android.graphics.Bitmap.createBitmap(bmp, cropL, cropT, cropW, cropH)
                    bmp = cropped
                }

                val maxWidth = 1024
                val maxHeight = 1024
                var width = bmp.width
                var height = bmp.height
                if (width > maxWidth || height > maxHeight) {
                    val ratio = width.toFloat() / height.toFloat()
                    if (ratio > 1) {
                        width = maxWidth
                        height = (maxWidth / ratio).toInt()
                    } else {
                        height = maxHeight
                        width = (maxHeight * ratio).toInt()
                    }
                }
                val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, width, height, true)
                val out = java.io.ByteArrayOutputStream()
                scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, out)
                val bytes = out.toByteArray()
                scaled.recycle()

                if (bytes.isNotEmpty()) {
                    val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    val mediaFile = File(context.filesDir, "media_${System.currentTimeMillis()}.jpg")
                    de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(mediaFile, bytes)
                    CryptoManager.wipeMemory(bytes)

                    val newMsg = ChatMessage(
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        text = mediaFile.absolutePath,
                        isFromMe = true,
                        msgType = "image"
                    )
                    withContext(Dispatchers.Main) {
                        replyingToMessage = null
                        messages.add(newMsg)
                    }
                    LocalStorageManager.saveChatMessage(context, contact.trivorId, newMsg)

                    val contacts = LocalStorageManager.getContacts(context)
                    val timeFmt = LocalStorageManager.formatTimestamp(newMsg.timestamp)
                    val updatedContacts = contacts.map { c ->
                        if (c.trivorId == contact.trivorId) {
                            c.copy(lastMessage = "Bild", lastMessageTime = timeFmt)
                        } else c
                    }
                    LocalStorageManager.saveContacts(context, updatedContacts)

                    val envelope = EncryptedMessageEnvelope(
                        messageId = newMsg.id,
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        encryptedPayloadBase64 = base64Data,
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE",
                        msgType = "image"
                    )
                    de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope, contact.trivorId, newMsg.id)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Fehler beim Senden des Fotos", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val mimeType = context.contentResolver.getType(uri) ?: ""
            val isVideo = mimeType.startsWith("video")
            sendMedia(uri, isVideo, 0f, null)
        }
    }



    // Trenner „Ungelesen“: Stand beim Öffnen. Die Nachrichten selbst gelten danach sofort als gelesen.
    val unreadAtOpen = remember { contact.unreadCount }
    val firstUnread = remember { ChatLayout.firstUnread(messages, unreadAtOpen) }

    // Reset unread count & initial message load in background
    LaunchedEffect(contact.trivorId) {
        withContext(Dispatchers.IO) {
            val contacts = LocalStorageManager.getContacts(context)
            val updated = contacts.map { c ->
                if (c.trivorId == contact.trivorId && c.unreadCount > 0) {
                    c.copy(unreadCount = 0)
                } else {
                    c
                }
            }
            LocalStorageManager.saveContacts(context, updated)

            val persisted = LocalStorageManager.getChatMessages(context, contact.trivorId)
            withContext(Dispatchers.Main) {
                messages.clear()
                messages.addAll(persisted)

                if (messages.none { it.text == "Chat gestartet" || it.text.contains("E2EE-Verbindung") }) {
                    val initial = ChatMessage(
                        id = "init_notice_" + contact.trivorId,
                        senderId = contact.trivorId,
                        recipientId = uiState.trivorId,
                        text = "Chat gestartet",
                        timestamp = 1L,
                        isFromMe = false
                    )
                    messages.add(initial)
                    LocalStorageManager.saveChatMessage(context, contact.trivorId, initial)
                }
            }
        }
    }

    // Sync messages from local storage periodically in real-time
    LaunchedEffect(contact.trivorId) {
        while (true) {
            withContext(Dispatchers.IO) {
                LocalStorageManager.purgeExpiredMessages(context)
                // Gelesen = Chat ist sichtbar und entsperrt. Erst dann startet der Timer und der Absender bekommt eine Bestätigung.
                val visible = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true &&
                    de.devteck.aeroxchat.security.AppLockState.unlocked
                if (visible) {
                    val readIds = LocalStorageManager.startExpiryTimers(context, contact.trivorId, null)
                    if (readIds.isNotEmpty()) {
                        val b64 = android.util.Base64.encodeToString(
                            de.devteck.aeroxchat.util.Disappearing.readReceiptText(readIds).toByteArray(Charsets.UTF_8),
                            android.util.Base64.NO_WRAP
                        )
                        de.devteck.aeroxchat.util.Outbox.send(
                            context, networkClient,
                            EncryptedMessageEnvelope(
                                messageId = java.util.UUID.randomUUID().toString(),
                                senderId = uiState.trivorId,
                                recipientId = contact.trivorId,
                                encryptedPayloadBase64 = b64,
                                ivBase64 = "MOCK_IV",
                                signatureBase64 = "MOCK_SIGNATURE"
                            )
                        )
                    }
                }
            }
            delay(2.seconds)
        }
    }

    LaunchedEffect(contact.trivorId) {
        LocalStorageManager.changes.collect {
            val persisted = withContext(Dispatchers.IO) {
                LocalStorageManager.getChatMessages(context, contact.trivorId)
            }
            if (persisted != messages.toList()) {
                messages.clear()
                messages.addAll(persisted)
            }
        }
    }

    val uiItems by remember { derivedStateOf { ChatLayout.build(messages, firstUnread, unreadAtOpen) } }

    fun launchCamera(video: Boolean) {
        try {
            val file = File(context.cacheDir, if (video) "cam_vid_${System.currentTimeMillis()}.mp4" else "cam_photo_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            if (video) { cameraVideoFile = file; highResVideoLauncher.launch(uri) } else { cameraPhotoFile = file; highResCameraLauncher.launch(uri) }
        } catch (e: Exception) {
            Toast.makeText(context, "Fehler: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }
    var cameraForVideo by remember { mutableStateOf(false) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera(cameraForVideo) else Toast.makeText(context, "Kamera-Berechtigung erforderlich", Toast.LENGTH_SHORT).show()
    }
    fun openCamera(video: Boolean) {
        cameraForVideo = video
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) launchCamera(video)
        else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // Neue Nachricht: Wer unten ist oder selbst schreibt, sieht sie sofort. Wer weiter oben liest, wird nicht weggerissen.
    var newBelow by remember { mutableIntStateOf(0) }
    val newest by remember { derivedStateOf { messages.maxByOrNull { it.timestamp } } }
    var seenUntil by remember { mutableLongStateOf(newest?.timestamp ?: 0L) }
    LaunchedEffect(newest?.id) {
        val n = newest ?: return@LaunchedEffect
        val before = seenUntil
        seenUntil = n.timestamp
        // Wurde nur die neueste gelöscht, ist nichts Neues gekommen.
        if (n.timestamp <= before || (before == 0L && jumpToMessageId != null)) return@LaunchedEffect
        if (n.isFromMe || before == 0L || listState.firstVisibleItemIndex <= 3) listState.animateScrollToItem(0)
        else newBelow += messages.count { it.timestamp > before && !it.isFromMe }
    }
    // Beim Öffnen steht der Trenner im Bild, auch wenn viel Ungelesenes darunter liegt.
    LaunchedEffect(Unit) {
        val at = uiItems.indexOfFirst { it is ChatUiItem.UnreadItem }
        if (at > 0 && jumpToMessageId == null) {
            val height = snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
            listState.scrollToItem(at, -height * 3 / 4)
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { listState.firstVisibleItemIndex == 0 }.collect { if (it) newBelow = 0 }
    }
    // Gelöschtes und Abgelaufenes darf weder weiterlaufen noch im Speicher bleiben.
    LaunchedEffect(Unit) {
        snapshotFlow { messages.filter { !it.isDeleted }.mapTo(HashSet()) { it.id } }.collect {
            images.keepOnly(it)
            voice.keepOnly(it)
        }
    }
    // Direkt folgende Sprachnachrichten derselben Person laufen von selbst weiter.
    voice.onFinished = { id ->
        val items = uiItems
        val i = items.indexOfFirst { it.key == id }
        val now = (items.getOrNull(i) as? ChatUiItem.MessageItem)?.message
        val next = (items.getOrNull(i - 1) as? ChatUiItem.MessageItem)?.message
        if (now != null && next != null && next.msgType == "audio" && !next.isDeleted && next.isFromMe == now.isFromMe) voice.toggle(next)
    }
    voice.onError = { Toast.makeText(context, "Sprachnachricht konnte nicht abgespielt werden", Toast.LENGTH_SHORT).show() }

    val searchMatches by remember {
        derivedStateOf { if (searchOpen) ChatSearch.findMatches(messages, searchQuery) else emptyList() }
    }
    val safeSearchIndex = searchIndex.coerceIn(0, (searchMatches.size - 1).coerceAtLeast(0))
    val currentMatchId = if (searchOpen) searchMatches.getOrNull(safeSearchIndex) else null
    // Neue Eingabe: zurück zum neuesten Treffer. Kommen später Treffer hinzu oder fallen weg, bleibt die Stelle.
    LaunchedEffect(searchQuery) {
        searchIndex = (ChatSearch.findMatches(messages, searchQuery).size - 1).coerceAtLeast(0)
    }
    // Sprung aus der globalen Suche: sobald die Nachrichten geladen sind, zum gewählten Treffer
    LaunchedEffect(searchMatches, pendingJump) {
        val target = pendingJump ?: return@LaunchedEffect
        val i = searchMatches.indexOf(target)
        if (i >= 0) { searchIndex = i; pendingJump = null }
    }
    LaunchedEffect(currentMatchId) {
        val id = currentMatchId ?: return@LaunchedEffect
        val idx = uiItems.indexOfFirst { it is ChatUiItem.MessageItem && it.message.id == id }
        if (idx >= 0) listState.animateScrollToItem(idx, -listState.layoutInfo.viewportSize.height / 3)
    }

    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenWidth = with(density) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() }
    val bubbleMax = (screenWidth * 0.82f).coerceAtMost(360.dp)

    fun jumpTo(id: String) {
        val idx = uiItems.indexOfFirst { it is ChatUiItem.MessageItem && it.message.id == id }
        if (idx < 0) return
        coroutineScope.launch {
            listState.animateScrollToItem(idx, -listState.layoutInfo.viewportSize.height / 3)
            highlightedMessageId = id
            delay(1400)
            if (highlightedMessageId == id) highlightedMessageId = null
        }
    }

    fun openViewOnce(msg: ChatMessage) {
        coroutineScope.launch(Dispatchers.IO) {
            val opened = LocalStorageManager.consumeViewOnce(context, contact.trivorId, msg.id)
            if (opened != null) {
                // Dem Absender melden, dass sein Einmal-Medium geöffnet wurde (er sieht dann "geöffnet").
                val receipt = android.util.Base64.encodeToString(
                    de.devteck.aeroxchat.util.ViewOnce.openedText(msg.id).toByteArray(Charsets.UTF_8),
                    android.util.Base64.NO_WRAP
                )
                de.devteck.aeroxchat.util.Outbox.send(
                    context, networkClient,
                    EncryptedMessageEnvelope(
                        messageId = java.util.UUID.randomUUID().toString(),
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        encryptedPayloadBase64 = receipt,
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE"
                    )
                )
            }
            withContext(Dispatchers.Main) {
                onceIsVideo = msg.msgType == "video"
                onceBytes = opened
                onceOpen = true
            }
        }
    }

    val sendText: () -> Unit = {
        val textToSend = messageInput.trim()
        if (textToSend.isNotBlank()) {
            messageInput = ""
            val activeReply = replyingToMessage
            replyingToMessage = null

            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val finalPayloadText = if (activeReply != null) {
                        de.devteck.aeroxchat.util.ReplyText.encode(textToSend, getMessageReplyPreview(activeReply))
                    } else {
                        textToSend
                    }

                    val bytes = finalPayloadText.toByteArray(Charsets.UTF_8)
                    val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    CryptoManager.wipeMemory(bytes)

                    val newMsg = ChatMessage(
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        text = textToSend,
                        isFromMe = true,
                        replyToText = activeReply?.let { getMessageReplyPreview(it) },
                        replyToMessageId = activeReply?.id
                    )
                    withContext(Dispatchers.Main) {
                        messages.add(newMsg)
                    }
                    LocalStorageManager.saveChatMessage(context, contact.trivorId, newMsg)

                    val contacts = LocalStorageManager.getContacts(context)
                    val timeFmt = LocalStorageManager.formatTimestamp(newMsg.timestamp)
                    val updatedContacts = contacts.map { c ->
                        if (c.trivorId == contact.trivorId) {
                            c.copy(lastMessage = textToSend, lastMessageTime = timeFmt)
                        } else {
                            c
                        }
                    }
                    LocalStorageManager.saveContacts(context, updatedContacts)

                    val envelope = EncryptedMessageEnvelope(
                        messageId = newMsg.id,
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        encryptedPayloadBase64 = base64Data,
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE"
                    )
                    de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope, contact.trivorId, newMsg.id)
                } catch (_: Exception) {}
            }
        }
    }

    val sendVoice: () -> Unit = {
        val recording = recorder.finish()
        if (recording == null) {
            Toast.makeText(context, "Die Aufnahme war zu kurz", Toast.LENGTH_SHORT).show()
        } else coroutineScope.launch(Dispatchers.IO) {
            try {
                val bytes = try { recording.file.readBytes() } finally { LocalStorageManager.wipeFileSecurely(recording.file) }
                if (bytes.isNotEmpty()) {
                    val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    CryptoManager.wipeMemory(bytes)

                    val newMsg = ChatMessage(
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        text = base64Data,
                        isFromMe = true,
                        msgType = "audio",
                        durationMs = recording.durationMs
                    )
                    withContext(Dispatchers.Main) {
                        replyingToMessage = null
                        messages.add(newMsg)
                    }
                    LocalStorageManager.saveChatMessage(context, contact.trivorId, newMsg)

                    val contacts = LocalStorageManager.getContacts(context)
                    val timeFmt = LocalStorageManager.formatTimestamp(newMsg.timestamp)
                    val updatedContacts = contacts.map { c ->
                        if (c.trivorId == contact.trivorId) {
                            c.copy(lastMessage = "Sprachnachricht", lastMessageTime = timeFmt)
                        } else c
                    }
                    LocalStorageManager.saveContacts(context, updatedContacts)

                    val envelope = EncryptedMessageEnvelope(
                        messageId = newMsg.id,
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        encryptedPayloadBase64 = base64Data,
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE",
                        msgType = "audio",
                        durationMs = recording.durationMs
                    )
                    de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope, contact.trivorId, newMsg.id)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Fehler beim Senden der Sprachnachricht", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            Surface(color = AppSurface, shadowElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .statusBarsPadding()
                        .fillMaxWidth()
                        .height(60.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = handleBack, modifier = Modifier.size(44.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Zurück",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(23.dp)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClickLabel = "Kontaktinfos öffnen") { showContactProfileDialog = true }
                            .padding(vertical = 5.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        de.devteck.aeroxchat.ui.components.AppAvatar(name = contact.name, avatarPath = contact.avatarPath, size = 42.dp, colorKey = contact.trivorId)
                        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                text = contact.name,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (contactChecked) Icons.Default.VerifiedUser else Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = if (contactChecked) AppSuccess else AppWarning,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = if (contactChecked) "Verschlüsselt und geprüft" else "Verschlüsselt, noch nicht geprüft",
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.sp,
                                    color = if (contactChecked) AppSuccess else AppWarning,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 4.dp)
                                )
                            }
                        }
                    }
                    if (!contact.isPending) IconButton(
                        onClick = {
                            when {
                                recorder.isActive -> Toast.makeText(context, "Erst die Aufnahme beenden", Toast.LENGTH_SHORT).show()
                                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> startCall()
                                else -> callPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Call,
                            contentDescription = "Anrufen",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(
                        onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" },
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Im Chat suchen",
                            tint = if (searchOpen) AppAccent else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(23.dp)
                        )
                    }
                }
            }
        },
        containerColor = AppChatBackground
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
                .imePadding()
        ) {
            if (searchOpen) {
                ChatSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    position = if (searchMatches.isEmpty()) 0 else safeSearchIndex + 1,
                    total = searchMatches.size,
                    onOlder = { searchIndex = ChatSearch.step(safeSearchIndex, searchMatches.size, older = true) },
                    onNewer = { searchIndex = ChatSearch.step(safeSearchIndex, searchMatches.size, older = false) },
                    onClose = { searchOpen = false; searchQuery = "" }
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val startOnTop by remember { derivedStateOf { (uiItems.lastOrNull() as? ChatUiItem.MessageItem)?.let { ChatLayout.isStart(it.message) } == true } }
                val arrangement = remember(startOnTop) {
                    object : Arrangement.Vertical {
                        override fun androidx.compose.ui.unit.Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) =
                            ChatLayout.arrange(totalSize, sizes, startOnTop, outPositions)
                    }
                }
                LazyColumn(
                    reverseLayout = true,
                    verticalArrangement = arrangement,
                    state = listState,
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(uiItems, key = { it.key }, contentType = { it::class }) { item ->
                        Box(Modifier.animateItem(fadeInSpec = tween(160), fadeOutSpec = tween(120)).fillMaxWidth()) {
                            when (item) {
                                is ChatUiItem.DateHeaderItem -> Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) { DateChip(item.dateStr) }
                                is ChatUiItem.UnreadItem -> UnreadDivider(item.count)
                                is ChatUiItem.MessageItem -> if (isSystemNotice(item.message)) {
                                    NoticeBanner(item.message, onRemove = {
                                        coroutineScope.launch(Dispatchers.IO) { LocalStorageManager.deleteSingleMessage(context, contact.trivorId, item.message.id) }
                                    })
                                } else {
                                    MessageRow(
                                        item = item,
                                        contactName = contact.name,
                                        highlighted = item.message.id == highlightedMessageId || item.message.id == currentMatchId,
                                        search = if (searchOpen) searchQuery else "",
                                        maxWidth = bubbleMax,
                                        canReply = !removedByPeer,
                                        quoted = { ChatLayout.quoted(messages, it) },
                                        images = images,
                                        voice = voice,
                                        onReply = { replyingToMessage = item.message },
                                        onMenu = { messageToManage = item.message },
                                        onJump = { jumpTo(it) },
                                        onOpenOnce = { openViewOnce(item.message) },
                                        onOpenImage = { viewerBitmap = it },
                                        onOpenVideo = { viewerVideoFile = it }
                                    )
                                }
                            }
                        }
                    }
                }

                // Beim Scrollen zeigt eine Marke oben, von welchem Tag die Nachrichten sind.
                val topDay by remember {
                    derivedStateOf {
                        val top = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf ""
                        (uiItems.getOrNull(top) as? ChatUiItem.MessageItem)?.day.orEmpty()
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = listState.isScrollInProgress && topDay.isNotEmpty(),
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(300, delayMillis = 700)),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                ) { DateChip(topDay) }

                val away by remember { derivedStateOf { listState.firstVisibleItemIndex > 3 } }
                androidx.compose.animation.AnimatedVisibility(
                    visible = away || newBelow > 0,
                    enter = androidx.compose.animation.scaleIn(tween(140)) + fadeIn(tween(140)),
                    exit = androidx.compose.animation.scaleOut(tween(120)) + fadeOut(tween(120)),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 8.dp)
                ) {
                    BadgedBox(badge = {
                        if (newBelow > 0) Badge(containerColor = AppAccentFill, contentColor = AppOnAccent, modifier = Modifier.offset(x = (-6).dp, y = 4.dp)) { Text(if (newBelow > 99) "99+" else "$newBelow") }
                    }) {
                        Surface(
                            onClick = { coroutineScope.launch { if (listState.firstVisibleItemIndex > 30) listState.scrollToItem(20); listState.animateScrollToItem(0) } },
                            shape = CircleShape,
                            color = if (ThemeState.dark) AppSurfaceHigh else AppSurface,
                            shadowElevation = 4.dp,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Zur neuesten Nachricht", tint = AppTextMuted, modifier = Modifier.padding(9.dp))
                        }
                    }
                }
            }

            if (messages.any { it.isFromMe && it.sendStatus == de.devteck.aeroxchat.model.SendStatus.PENDING_NO_TOR }) {
                TorDownBar(onSendDirect = {
                    de.devteck.aeroxchat.tor.Tor.allowDirect()
                    coroutineScope.launch(Dispatchers.IO) {
                        try { de.devteck.aeroxchat.util.Outbox.flush(context, networkClient, force = true) } catch (_: Exception) {}
                    }
                })
            }

            if (removedByPeer) {
                Surface(color = AppSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("Entfernt", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                        Text(
                            "Dieser Kontakt hat dich entfernt. Du kannst keine Nachrichten mehr senden und nur noch den Kontakt löschen.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppTextMuted
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch(Dispatchers.IO) {
                                    LocalStorageManager.deleteContact(context, contact.trivorId)
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, "Kontakt gelöscht.", Toast.LENGTH_SHORT).show()
                                        handleBack()
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text("Kontakt löschen", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            } else {
                ChatComposer(
                    text = messageInput,
                    onTextChange = { messageInput = it },
                    reply = replyingToMessage?.let { ReplyDraft(if (it.isFromMe) "Du" else contact.name, getMessageReplyPreview(it)) },
                    onCancelReply = { replyingToMessage = null },
                    viewOnce = viewOnceNext,
                    onViewOnceOff = { viewOnceNext = false },
                    recorder = recorder,
                    onAttach = { showAttachSheet = true },
                    onCamera = { openCamera(false) },
                    onSendText = sendText,
                    onRecord = startRecording,
                    onSendVoice = sendVoice
                )
            }
        }
    }

    if (showAttachSheet) {
        AttachSheet(
            viewOnce = viewOnceNext,
            onViewOnce = { viewOnceNext = it },
            onGallery = {
                showAttachSheet = false
                mediaPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            },
            onPhoto = { showAttachSheet = false; openCamera(false) },
            onVideo = { showAttachSheet = false; openCamera(true) },
            onDismiss = { showAttachSheet = false }
        )
    }

    // Full contact profile (opened by tapping the header)
    if (showContactProfileDialog) {
        de.devteck.aeroxchat.ui.contacts.ContactProfileScreen(
            contact = contact,
            onDismiss = { showContactProfileDialog = false },
            onWriteMessage = { showContactProfileDialog = false },
            onSetDisappear = { ms ->
                coroutineScope.launch(Dispatchers.IO) {
                    val label = de.devteck.aeroxchat.util.Disappearing.label(ms)
                    val b64 = android.util.Base64.encodeToString(
                        de.devteck.aeroxchat.util.Disappearing.controlText(ms).toByteArray(Charsets.UTF_8),
                        android.util.Base64.NO_WRAP
                    )
                    LocalStorageManager.saveChatMessage(
                        context, contact.trivorId,
                        ChatMessage(
                            id = "disappear_" + java.util.UUID.randomUUID(),
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            text = "Selbstlöschende Nachrichten: $label",
                            msgType = "notice",
                            isFromMe = true
                        )
                    )
                    de.devteck.aeroxchat.util.Outbox.send(
                        context, networkClient,
                        EncryptedMessageEnvelope(
                            messageId = java.util.UUID.randomUUID().toString(),
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            encryptedPayloadBase64 = b64,
                            ivBase64 = "MOCK_IV",
                            signatureBase64 = "MOCK_SIGNATURE"
                        )
                    )
                }
            },
            onClearChat = { forBoth ->
                showContactProfileDialog = false
                coroutineScope.launch(Dispatchers.IO) {
                    if (forBoth) {
                        val b64 = android.util.Base64.encodeToString("[TRIVOR_CHAT_CLEARED]".toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                        de.devteck.aeroxchat.util.Outbox.send(context, networkClient,
                            EncryptedMessageEnvelope(
                                messageId = java.util.UUID.randomUUID().toString(),
                                senderId = uiState.trivorId,
                                recipientId = contact.trivorId,
                                encryptedPayloadBase64 = b64,
                                ivBase64 = "MOCK_IV",
                                signatureBase64 = "MOCK_SIGNATURE"
                            )
                        )
                    }
                    LocalStorageManager.clearChatCompletely(context, contact.trivorId)
                    LocalStorageManager.saveChatMessage(
                        context,
                        contact.trivorId,
                        ChatMessage(
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            text = if (forBoth) "Du hast diesen Chat für beide gelöscht." else "Du hast diesen Chat geleert.",
                            isFromMe = false,
                            msgType = "system"
                        )
                    )
                    val persisted = LocalStorageManager.getChatMessages(context, contact.trivorId)
                    withContext(Dispatchers.Main) {
                        messages.clear()
                        messages.addAll(persisted)
                        Toast.makeText(context, "Chat geleert", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDeleteContact = {
                showContactProfileDialog = false
                coroutineScope.launch(Dispatchers.IO) {
                    val b64 = android.util.Base64.encodeToString("[TRIVOR_CONTACT_DELETED]".toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                    de.devteck.aeroxchat.util.Outbox.send(context, networkClient,
                        EncryptedMessageEnvelope(
                            messageId = java.util.UUID.randomUUID().toString(),
                            senderId = uiState.trivorId,
                            recipientId = contact.trivorId,
                            encryptedPayloadBase64 = b64,
                            ivBase64 = "MOCK_IV",
                            signatureBase64 = "MOCK_SIGNATURE"
                        )
                    )
                    // Delete + leave only after the notice was sent, otherwise leaving the screen cancels this coroutine.
                    LocalStorageManager.deleteContact(context, contact.trivorId)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Kontakt gelöscht.", Toast.LENGTH_SHORT).show()
                        handleBack()
                    }
                }
            }
        )
    }

    // Lange drücken: antworten, bearbeiten, löschen
    messageToManage?.let { msg ->
        val isText = LocalStorageManager.detectMessageType(msg.msgType, msg.text) == "text"
        MessageSheet(
            title = if (msg.isFromMe) "Du" else contact.name,
            preview = if (msg.isDeleted) "Diese Nachricht wurde gelöscht" else getMessageReplyPreview(msg),
            canReply = !msg.isDeleted && !removedByPeer,
            canEdit = isText && msg.isFromMe && (System.currentTimeMillis() - msg.timestamp < 15 * 60 * 1000L) && !msg.isDeleted && !msg.viewOnce,
            canDeleteForAll = msg.isFromMe && !msg.isDeleted,
            onReply = {
                replyingToMessage = msg
                messageToManage = null
            },
            onEdit = {
                messageToEdit = msg
                editInputText = msg.text
                messageToManage = null
            },
            onDeleteForAll = {
                val targetMsgId = msg.id
                val targetTimestamp = msg.timestamp
                messageToManage = null

                coroutineScope.launch(Dispatchers.IO) {
                    LocalStorageManager.markMessageAsDeleted(context, contact.trivorId, targetMsgId, targetTimestamp)
                    val deleteNotice = "[TRIVOR_MSG_DELETED:$targetMsgId:$targetTimestamp]"
                    val bytes = deleteNotice.toByteArray(Charsets.UTF_8)
                    val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    CryptoManager.wipeMemory(bytes)

                    val envelope = EncryptedMessageEnvelope(
                        messageId = System.currentTimeMillis().toString(),
                        senderId = uiState.trivorId,
                        recipientId = contact.trivorId,
                        encryptedPayloadBase64 = b64,
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE"
                    )
                    de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope)
                }
            },
            onDeleteForMe = {
                val targetMsgId = msg.id
                messageToManage = null
                LocalStorageManager.deleteSingleMessage(context, contact.trivorId, targetMsgId)
                Toast.makeText(context, "Nachricht gelöscht", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { messageToManage = null }
        )
    }

    // Edit message dialog
    messageToEdit?.let { msg ->
        AlertDialog(
            onDismissRequest = { messageToEdit = null },
            containerColor = AppSurface,
            title = { Text("Nachricht bearbeiten", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = editInputText,
                        onValueChange = { editInputText = it },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = AppSurfaceVariant,
                            unfocusedContainerColor = AppSurfaceVariant,
                            focusedBorderColor = AppAccent,
                            unfocusedBorderColor = AppBorder,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val newText = editInputText.trim()
                        val msgId = msg.id
                        val msgTimestamp = msg.timestamp
                        messageToEdit = null

                        if (newText.isNotBlank()) {
                            LocalStorageManager.updateChatMessageText(context, contact.trivorId, msgId, newText, msgTimestamp)
                            coroutineScope.launch(Dispatchers.IO) {
                                val editNotice = "[TRIVOR_MSG_EDITED:$msgId:$msgTimestamp:$newText]"
                                val bytes = editNotice.toByteArray(Charsets.UTF_8)
                                val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                CryptoManager.wipeMemory(bytes)

                                val envelope = EncryptedMessageEnvelope(
                                    messageId = System.currentTimeMillis().toString(),
                                    senderId = uiState.trivorId,
                                    recipientId = contact.trivorId,
                                    encryptedPayloadBase64 = b64,
                                    ivBase64 = "MOCK_IV",
                                    signatureBase64 = "MOCK_SIGNATURE"
                                )
                                de.devteck.aeroxchat.util.Outbox.send(context, networkClient, envelope)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) { Text("Speichern", color = AppOnAccent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { messageToEdit = null }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
        )
    }

    // Fullscreen Image Viewer Dialog
    viewerBitmap?.let { bmp ->
        Dialog(
            onDismissRequest = { viewerBitmap = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { viewerBitmap = null })
                    },
                contentAlignment = Alignment.Center
            ) {
                var zoomScale by remember { mutableFloatStateOf(1f) }
                var panOffset by remember { mutableStateOf(Offset.Zero) }

                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Fullscreen Image",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                zoomScale = (zoomScale * zoom).coerceIn(1f, 6f)
                                if (zoomScale > 1f) {
                                    panOffset += pan
                                } else {
                                    panOffset = Offset.Zero
                                }
                            }
                        }
                )

                IconButton(
                    onClick = { viewerBitmap = null },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(16.dp)
                        .size(42.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                ) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Schließen", tint = Color.White)
                }
            }
        }
    }

    if (onceOpen) {
        ViewOnceViewer(isVideo = onceIsVideo, bytes = onceBytes, onClose = { onceOpen = false; onceBytes = null })
    }

    // Video Player Dialog
    viewerVideoFile?.let { file ->
        VideoPlayerDialog(
            file = file,
            onDismiss = { viewerVideoFile = null }
        )
    }
}

/**
 * Videoaufnahme mit der Kamera-App, begrenzt auf die erlaubte Größe und Länge.
 * Viele Kamera-Apps halten die Grenze ein und beenden die Aufnahme selbst. Tun sie es nicht,
 * lehnt die App das fertige Video ab (Hinweis "Video zu groß").
 */
class LimitedCaptureVideo : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: android.content.Context, input: Uri): android.content.Intent =
        super.createIntent(context, input).apply {
            putExtra(android.provider.MediaStore.EXTRA_DURATION_LIMIT, 60)
        }
}

/** Tor kommt nicht durch: Die App fragt, statt still auf den direkten Weg auszuweichen. */
@Composable
private fun TorDownBar(onSendDirect: () -> Unit) {
    var ask by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppSurface)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Tor ist gerade nicht erreichbar. Deine Nachricht wartet.", fontSize = 13.sp, color = AppTextMuted, modifier = Modifier.weight(1f))
        TextButton(onClick = { ask = true }) { Text("Direkt senden", color = AppAccent) }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        containerColor = AppSurface,
        title = { Text("Ohne Tor senden?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "Der Server sieht dann deine IP-Adresse. Ein manipulierter Server könnte daran erraten, dass die Nachricht von dir kommt. Der Inhalt bleibt Ende-zu-Ende verschlüsselt.\n\nDas gilt 10 Minuten lang für alle Chats, danach sendet die App wieder nur über Tor.",
                color = AppTextMuted
            )
        },
        confirmButton = { TextButton(onClick = { ask = false; onSendDirect() }) { Text("Direkt senden", color = AppError) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("Weiter warten", color = AppAccent) } }
    )
}
