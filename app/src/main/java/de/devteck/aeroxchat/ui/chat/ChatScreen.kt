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

sealed class ChatUiItem {
    data class MessageItem(val message: ChatMessage) : ChatUiItem()
    data class DateHeaderItem(val dateStr: String, val id: String) : ChatUiItem()
}

/** System notices (chat started, chat cleared, contact removed ...) are shown as a centered banner, not as a bubble. */
fun isSystemNotice(msg: ChatMessage): Boolean =
    msg.msgType == "system" ||
        msg.msgType == "notice" ||
        msg.text == "Chat gestartet" ||
        msg.text.startsWith("[TRIVOR_") ||
        msg.text.startsWith("⚠️") ||
        msg.timestamp <= 1000L

fun getChatDateString(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val msgDate = Date(timestamp)
    val fmtDate = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
    val now = Date()

    val msgCal = java.util.Calendar.getInstance().apply { time = msgDate }
    val nowCal = java.util.Calendar.getInstance().apply { time = now }

    return if (msgCal.get(java.util.Calendar.YEAR) == nowCal.get(java.util.Calendar.YEAR) &&
        msgCal.get(java.util.Calendar.DAY_OF_YEAR) == nowCal.get(java.util.Calendar.DAY_OF_YEAR)) {
        "Heute"
    } else if (msgCal.get(java.util.Calendar.YEAR) == nowCal.get(java.util.Calendar.YEAR) &&
        msgCal.get(java.util.Calendar.DAY_OF_YEAR) == nowCal.get(java.util.Calendar.DAY_OF_YEAR) - 1) {
        "Gestern"
    } else {
        fmtDate.format(msgDate)
    }
}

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
            if (msg.text.length > 200 && !msg.text.contains(" ") && !msg.text.startsWith("{")) {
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
    var isRecording by remember { mutableStateOf(false) }
    var mediaRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var tempAudioFile by remember { mutableStateOf<File?>(null) }
    var recordingSeconds by remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        onDispose {
            try {
                mediaRecorder?.stop()
                mediaRecorder?.release()
            } catch (_: Exception) {}
            LocalStorageManager.wipeFileSecurely(tempAudioFile)
        }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordingSeconds = 0L
            while (true) {
                delay(1.seconds)
                recordingSeconds++
            }
        }
    }

    val startAudioRecording: () -> Unit = {
        try {
            val file = File(context.cacheDir, "rec_${System.currentTimeMillis()}.m4a")
            tempAudioFile = file
            val recorder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(48000)
                setAudioEncodingBitRate(256000)
                setAudioChannels(1)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = recorder
            isRecording = true
        } catch (_: Exception) {
            isRecording = false
            Toast.makeText(context, "Fehler beim Starten der Aufnahme", Toast.LENGTH_SHORT).show()
        }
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

    val infiniteTransition = rememberInfiniteTransition(label = "Pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "Scale"
    )
    var replyingToMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var showContactProfileDialog by remember { mutableStateOf(false) }
    var bannerToRemove by remember { mutableStateOf<ChatMessage?>(null) }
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
    var showCameraChoiceDialog by remember { mutableStateOf(false) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showCameraChoiceDialog = true
        } else {
            Toast.makeText(context, "Kamera-Berechtigung erforderlich", Toast.LENGTH_SHORT).show()
        }
    }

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



    var pendingCropUri by remember { mutableStateOf<Uri?>(null) }
    var pendingIsVideo by remember { mutableStateOf(false) }
    var imageRotationAngle by remember { mutableFloatStateOf(0f) }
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



    // Auto scroll to bottom on new messages
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(0)
        }
    }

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

    val uiItems by remember {
        derivedStateOf {
            val sorted = messages.sortedBy { it.timestamp }
            var lastDateStr: String? = null
            val chronological = mutableListOf<ChatUiItem>()
            val seenKeys = mutableSetOf<String>()
            for (msg in sorted) {
                val isSystemMsg = isSystemNotice(msg)
                if (!isSystemMsg) {
                    val dateStr = getChatDateString(msg.timestamp)
                    if (dateStr.isNotBlank() && dateStr != lastDateStr) {
                        val headerKey = "date_${dateStr}_${msg.timestamp}"
                        if (seenKeys.add(headerKey)) {
                            chronological.add(ChatUiItem.DateHeaderItem(dateStr, headerKey))
                            lastDateStr = dateStr
                        }
                    }
                }
                val safeMsg = if (seenKeys.add(msg.id)) {
                    msg
                } else {
                    val uniqueId = "${msg.id}_${java.util.UUID.randomUUID()}"
                    seenKeys.add(uniqueId)
                    msg.copy(id = uniqueId)
                }
                chronological.add(ChatUiItem.MessageItem(safeMsg))
            }
            chronological.reversed()
        }
    }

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
        if (idx >= 0) listState.animateScrollToItem(idx)
    }

    Scaffold(
        topBar = {
            Surface(
                color = AppSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(64.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { showContactProfileDialog = true }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = handleBack,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Zurück",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    val avatarBitmap = remember(contact.avatarPath, contact.avatarPath?.let { File(it).lastModified() }, contact.name) {
                        contact.avatarPath?.let { path ->
                            try {
                                de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(path)
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppSurfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatarBitmap != null) {
                            Image(
                                bitmap = avatarBitmap.asImageBitmap(),
                                contentDescription = "Kontakt Avatar",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                text = contact.name.take(1).uppercase(),
                                color = AppAccent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = contact.name,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (contactChecked) AppSuccess else AppWarning,
                                modifier = Modifier.size(11.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (contactChecked) "Verschlüsselt und geprüft" else "Verschlüsselt, noch nicht geprüft",
                                fontSize = 11.sp,
                                color = if (contactChecked) AppSuccess else AppWarning,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    IconButton(
                        onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Im Chat suchen",
                            tint = if (searchOpen) AppAccent else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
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
                // Messages List
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (uiItems.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Unterhaltung gestartet.\nNachrichten werden über eine verschlüsselte Verbindung übertragen.",
                                color = AppTextMuted,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyColumn(
                            reverseLayout = true,
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(uiItems, key = { item ->
                                when (item) {
                                    is ChatUiItem.DateHeaderItem -> item.id
                                    is ChatUiItem.MessageItem -> item.message.id
                                }
                            }) { item ->
                                when (item) {
                                    is ChatUiItem.DateHeaderItem -> {
                                        Box(
                                            modifier = Modifier
                                                .animateItem(fadeInSpec = null, fadeOutSpec = null)
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Surface(
                                                color = AppSurface,
                                                shape = RoundedCornerShape(12.dp),
                                                border = BorderStroke(1.dp, AppBorder)
                                            ) {
                                                Text(
                                                    text = item.dateStr,
                                                    fontSize = 11.5.sp,
                                                    color = AppTextMuted,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                    is ChatUiItem.MessageItem -> {
                                        val msg = item.message
                                        val isHighlighted = msg.id == highlightedMessageId || msg.id == currentMatchId
                                        val isSystem = isSystemNotice(msg)

                                        if (isSystem) {
                                            val isWarning = msg.msgType == "system" || msg.text.startsWith("⚠️")
                                            val bannerText = when {
                                                msg.text == "Chat gestartet" -> "Unterhaltung gestartet • Verschlüsselte Verbindung"
                                                else -> msg.text.removePrefix("⚠️").trim()
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .animateItem(fadeInSpec = null, fadeOutSpec = null)
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 28.dp, vertical = 10.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Surface(
                                                    color = if (isWarning) AppErrorContainer else AppSuccessContainer,
                                                    shape = RoundedCornerShape(12.dp),
                                                    border = BorderStroke(1.dp, if (isWarning) AppError.copy(alpha = 0.55f) else AppSuccess.copy(alpha = 0.35f))
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Icon(
                                                            imageVector = if (isWarning) Icons.Default.Warning else Icons.Default.Lock,
                                                            contentDescription = null,
                                                            tint = if (isWarning) AppError else AppSuccess,
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(8.dp))
                                                        Text(
                                                            text = bannerText,
                                                            fontSize = 12.sp,
                                                            color = if (isWarning) AppOnErrorContainer else AppOnSurface,
                                                            fontWeight = FontWeight.Medium,
                                                            textAlign = TextAlign.Center,
                                                            modifier = Modifier.weight(1f, fill = false)
                                                        )
                                                        if (isWarning) {
                                                            Spacer(modifier = Modifier.width(4.dp))
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(48.dp)
                                                                    .clickable {
                                                                        coroutineScope.launch(Dispatchers.IO) {
                                                                            LocalStorageManager.deleteSingleMessage(context, contact.trivorId, msg.id)
                                                                        }
                                                                    },
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Default.Close,
                                                                    contentDescription = "Hinweis entfernen",
                                                                    tint = AppOnErrorContainer,
                                                                    modifier = Modifier.size(16.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            val isFromMe = msg.isFromMe
                                            var offsetX by remember(msg.id) { mutableFloatStateOf(0f) }

                                            Box(
                                                modifier = Modifier
                                                    .animateItem(fadeInSpec = null, fadeOutSpec = null)
                                                    .fillMaxWidth()
                                                    .padding(vertical = 2.dp)
                                                    .pointerInput(Unit) {
                                                        detectHorizontalDragGestures(
                                                            onDragEnd = {
                                                                if (offsetX > 60f) {
                                                                    replyingToMessage = msg
                                                                }
                                                                offsetX = 0f
                                                            },
                                                            onHorizontalDrag = { _, dragAmount ->
                                                                offsetX = (offsetX + dragAmount).coerceIn(0f, 120f)
                                                            }
                                                        )
                                                    },
                                                contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart
                                            ) {
                                                val bubbleShape = RoundedCornerShape(12.dp)
                                                Surface(
                                                    color = when {
                                                        isHighlighted -> AppAccent.copy(alpha = 0.35f)
                                                        isFromMe -> AppAccentContainer
                                                        else -> AppSurfaceVariant
                                                    },
                                                    shape = bubbleShape,
                                                    border = if (isHighlighted) BorderStroke(1.dp, AppAccent) else if (isFromMe) BorderStroke(1.dp, AppAccentBorder) else BorderStroke(1.dp, AppBorder),
                                                    modifier = Modifier
                                                        .widthIn(max = 300.dp)
                                                        .combinedClickable(
                                                            onClick = {},
                                                            onLongClick = { messageToManage = msg }
                                                        )
                                                ) {
                                                    Column(
                                                        modifier = Modifier.padding(8.dp)
                                                    ) {
                                                        // Reply quote preview banner inside bubble if replied
                                                        if (!msg.replyToText.isNullOrBlank()) {
                                                            Surface(
                                                                color = Color.Black.copy(alpha = 0.3f),
                                                                shape = RoundedCornerShape(18.dp),
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .padding(bottom = 8.dp)
                                                            ) {
                                                                Row(
                                                                    modifier = Modifier.padding(8.dp),
                                                                    verticalAlignment = Alignment.CenterVertically
                                                                ) {
                                                                    Box(
                                                                        modifier = Modifier
                                                                            .width(3.dp)
                                                                            .height(28.dp)
                                                                            .background(AppAccent)
                                                                    )
                                                                    Spacer(modifier = Modifier.width(8.dp))
                                                                    Text(
                                                                        text = msg.replyToText ?: "",
                                                                        fontSize = 11.5.sp,
                                                                        color = AppTextMuted,
                                                                        maxLines = 2,
                                                                        overflow = TextOverflow.Ellipsis
                                                                    )
                                                                }
                                                            }
                                                        }

                                                        val detectedType = LocalStorageManager.detectMessageType(msg.msgType, msg.text)

                                                        if (msg.viewOnce && !msg.isDeleted) {
                                                            ViewOnceBubble(message = msg, onOpen = {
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
                                                            })
                                                        } else if (detectedType == "image" && !msg.isDeleted) {
                                                            var imgBitmap by remember(msg.id) { mutableStateOf<Bitmap?>(null) }
                                                            LaunchedEffect(msg.id, msg.text) {
                                                                withContext(Dispatchers.IO) {
                                                                    try {
                                                                        val file = File(msg.text)
                                                                        if (file.exists()) {
                                                                            imgBitmap = de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(file.absolutePath)
                                                                        } else {
                                                                            val bytes = android.util.Base64.decode(msg.text, android.util.Base64.NO_WRAP)
                                                                            imgBitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                                                            CryptoManager.wipeMemory(bytes)
                                                                        }
                                                                    } catch (_: Exception) {}
                                                                }
                                                            }

                                                            Box(
                                                                modifier = Modifier
                                                                    .size(220.dp, 220.dp)
                                                                    .clip(RoundedCornerShape(12.dp))
                                                                    .background(Color.Black)
                                                                    .clickable {
                                                                        imgBitmap?.let { viewerBitmap = it }
                                                                    },
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                if (imgBitmap != null) {
                                                                    Image(
                                                                        bitmap = imgBitmap!!.asImageBitmap(),
                                                                        contentDescription = "Bild",
                                                                        contentScale = ContentScale.Crop,
                                                                        modifier = Modifier.fillMaxSize()
                                                                    )
                                                                } else {
                                                                    CircularProgressIndicator(color = AppAccent, modifier = Modifier.size(24.dp))
                                                                }
                                                            }
                                                        } else if (detectedType == "video" && !msg.isDeleted) {
                                                            VideoMessageBubble(
                                                                message = msg,
                                                                onPlayVideo = { file -> viewerVideoFile = file }
                                                            )
                                                        } else if (detectedType == "audio" && !msg.isDeleted) {
                                                            var isPlayingAudio by remember(msg.id) { mutableStateOf(false) }
                                                            var audioPlayer by remember(msg.id) { mutableStateOf<MediaPlayer?>(null) }
                                                            var audioProgress by remember(msg.id) { mutableFloatStateOf(0f) }

                                                            DisposableEffect(msg.id) {
                                                                onDispose {
                                                                    try {
                                                                        audioPlayer?.stop()
                                                                        audioPlayer?.release()
                                                                    } catch (_: Exception) {}
                                                                }
                                                            }

                                                            Row(
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                modifier = Modifier.width(210.dp).padding(vertical = 4.dp)
                                                            ) {
                                                                IconButton(
                                                                    onClick = {
                                                                        if (isPlayingAudio) {
                                                                            audioPlayer?.pause()
                                                                            isPlayingAudio = false
                                                                        } else {
                                                                            try {
                                                                                if (audioPlayer == null) {
                                                                                    val player = MediaPlayer()
                                                                                    val cacheFile = File(context.cacheDir, "aud_${msg.id}.m4a")
                                                                                    if (!cacheFile.exists() || cacheFile.length() == 0L) {
                                                                                        val decodedBytes = android.util.Base64.decode(msg.text, android.util.Base64.NO_WRAP)
                                                                                        cacheFile.writeBytes(decodedBytes)
                                                                                        CryptoManager.wipeMemory(decodedBytes)
                                                                                    }
                                                                                    player.setDataSource(cacheFile.absolutePath)
                                                                                    player.prepare()
                                                                                    player.setOnCompletionListener {
                                                                                        isPlayingAudio = false
                                                                                        audioProgress = 0f
                                                                                    }
                                                                                    audioPlayer = player
                                                                                }
                                                                                audioPlayer?.start()
                                                                                isPlayingAudio = true
                                                                            } catch (_: Exception) {
                                                                                Toast.makeText(context, "Sprachnachricht konnte nicht abgespielt werden", Toast.LENGTH_SHORT).show()
                                                                            }
                                                                        }
                                                                    },
                                                                    modifier = Modifier.size(40.dp)
                                                                ) {
                                                                    Icon(
                                                                        imageVector = if (isPlayingAudio) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                                        contentDescription = "Audio Play/Pause",
                                                                        tint = AppAccent,
                                                                        modifier = Modifier.size(26.dp)
                                                                    )
                                                                }
                                                                Spacer(modifier = Modifier.width(8.dp))
                                                                Column(modifier = Modifier.weight(1f)) {
                                                                    LinearProgressIndicator(
                                                                        progress = { audioProgress },
                                                                        color = AppAccent,
                                                                        trackColor = AppSurfaceVariant,
                                                                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(12.dp))
                                                                    )
                                                                    Spacer(modifier = Modifier.height(4.dp))
                                                                    Text(
                                                                        text = if (isPlayingAudio) "Wiedergabe..." else "Sprachnachricht",
                                                                        fontSize = 11.5.sp,
                                                                        color = AppTextMuted
                                                                    )
                                                                }
                                                            }
                                                        } else {
                                                            Text(
                                                                text = if (searchOpen && searchQuery.isNotBlank() && !msg.isDeleted) {
                                                                    androidx.compose.ui.text.buildAnnotatedString {
                                                                        append(msg.text)
                                                                        ChatSearch.highlightRanges(msg.text, searchQuery).forEach { r ->
                                                                            addStyle(
                                                                                androidx.compose.ui.text.SpanStyle(background = AppAccent.copy(alpha = 0.35f)),
                                                                                r.first, r.last + 1
                                                                            )
                                                                        }
                                                                    }
                                                                } else androidx.compose.ui.text.AnnotatedString(msg.text),
                                                                fontSize = 15.sp,
                                                                color = MaterialTheme.colorScheme.onSurface,
                                                                fontStyle = if (msg.isDeleted) FontStyle.Italic else FontStyle.Normal
                                                            )
                                                        }

                                                        Spacer(modifier = Modifier.height(4.dp))

                                                        Row(
                                                            modifier = Modifier.align(Alignment.End),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            if (msg.isEdited) {
                                                                Text(
                                                                    text = "bearbeitet",
                                                                    fontSize = 10.sp,
                                                                    color = AppTextMuted
                                                                )
                                                                Spacer(modifier = Modifier.width(4.dp))
                                                            }
                                                            Text(
                                                                text = LocalStorageManager.formatTimestamp(msg.timestamp),
                                                                fontSize = 10.5.sp,
                                                                fontFamily = de.devteck.aeroxchat.ui.theme.Mono,
                                                                color = AppTextMuted
                                                            )
                                                            if (msg.disappearMs > 0L) {
                                                                Spacer(modifier = Modifier.width(8.dp))
                                                                DisappearCountdown(msg.expiresAt)
                                                            }
                                                            if (msg.isFromMe && msg.sendStatus != "sent") {
                                                                Spacer(modifier = Modifier.width(8.dp))
                                                                Text(
                                                                    text = de.devteck.aeroxchat.model.SendStatus.label(msg.sendStatus),
                                                                    fontSize = 10.5.sp,
                                                                    fontFamily = de.devteck.aeroxchat.ui.theme.Mono,
                                                                    color = if (de.devteck.aeroxchat.model.SendStatus.isFailed(msg.sendStatus)) MaterialTheme.colorScheme.error else AppTextMuted
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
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

                // Audio recording active HUD overlay
                if (isRecording) {
                    Surface(
                        color = AppSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, AppBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .scale(scale)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppError)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                val mins = recordingSeconds / 60
                                val secs = recordingSeconds % 60
                                Text(
                                    text = String.format(Locale.getDefault(), "Aufnahme... %d:%02d", mins, secs),
                                    color = AppError,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                IconButton(
                                    onClick = {
                                        try {
                                            mediaRecorder?.stop()
                                            mediaRecorder?.release()
                                        } catch (_: Exception) {}
                                        mediaRecorder = null
                                        isRecording = false
                                        LocalStorageManager.wipeFileSecurely(tempAudioFile)
                                        tempAudioFile = null
                                    }
                                ) {
                                    Icon(imageVector = Icons.Default.Close, contentDescription = "Abbrechen", tint = AppTextMuted)
                                }

                                Button(
                                    onClick = {
                                        try {
                                            mediaRecorder?.stop()
                                            mediaRecorder?.release()
                                        } catch (_: Exception) {}
                                        mediaRecorder = null
                                        isRecording = false

                                        tempAudioFile?.let { file ->
                                            if (file.exists() && file.length() > 0L) {
                                                coroutineScope.launch(Dispatchers.IO) {
                                                    try {
                                                        val bytes = file.readBytes()
                                                        LocalStorageManager.wipeFileSecurely(file)
                                                        tempAudioFile = null

                                                        if (bytes.isNotEmpty()) {
                                                            val base64Data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                                            CryptoManager.wipeMemory(bytes)

                                                            val newMsg = ChatMessage(
                                                                senderId = uiState.trivorId,
                                                                recipientId = contact.trivorId,
                                                                text = base64Data,
                                                                isFromMe = true,
                                                                msgType = "audio",
                                                                durationMs = recordingSeconds * 1000L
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
                                                                durationMs = recordingSeconds * 1000L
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
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                                ) {
                                    Icon(imageVector = Icons.AutoMirrored.Filled.Send, contentDescription = "Senden", tint = AppOnAccent)
                                }
                            }
                        }
                    }
                } else if (removedByPeer) {
                    Surface(
                        color = AppSurface,
                        modifier = Modifier.fillMaxWidth().border(width = (0.5).dp, color = AppBorder)
                    ) {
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
                    // Chat Input Bar
                    Surface(
                        color = AppSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(width = (0.5).dp, color = AppBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            // Reply Preview Banner
                            if (replyingToMessage != null) {
                                Surface(
                                    color = AppSurfaceVariant,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, AppBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .height(32.dp)
                                                .background(AppAccent)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Antwort an Nachricht",
                                                fontSize = 11.sp,
                                                color = AppAccent,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = getMessageReplyPreview(replyingToMessage!!),
                                                fontSize = 12.sp,
                                                color = AppTextMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = { replyingToMessage = null },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Schließen",
                                                tint = AppTextMuted,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Attachment (+) button for media & files
                                IconButton(
                                    onClick = {
                                        mediaPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AttachFile,
                                        contentDescription = "Medien & Datei anhängen",
                                        tint = AppAccent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                        if (hasCam) {
                                            showCameraChoiceDialog = true
                                        } else {
                                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                        }
                                    },
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CameraAlt,
                                        contentDescription = "Kamera Foto/Video",
                                        tint = AppAccent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        viewOnceNext = !viewOnceNext
                                        if (viewOnceNext) Toast.makeText(context, "Das nächste Foto oder Video ist nur einmal ansehbar", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier
                                        .size(40.dp)
                                        .background(if (viewOnceNext) AppAccent.copy(alpha = 0.18f) else Color.Transparent, CircleShape)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Visibility,
                                        contentDescription = if (viewOnceNext) "Einmal ansehbar: an" else "Einmal ansehbar: aus",
                                        tint = if (viewOnceNext) AppAccent else AppTextMuted,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(4.dp))

                                TextField(
                                    value = messageInput,
                                    onValueChange = { messageInput = it },
                                    placeholder = { Text("Nachricht", color = AppTextMuted) },
                                    maxLines = 5,
                                    shape = RoundedCornerShape(18.dp),
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = AppSurfaceVariant,
                                        unfocusedContainerColor = AppSurfaceVariant,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        cursorColor = AppAccent,
                                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp, max = 120.dp)
                                )

                                Spacer(modifier = Modifier.width(8.dp))

                                if (messageInput.isBlank()) {
                                    // Voice Recording Mic Button
                                    IconButton(
                                        onClick = {
                                            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                            if (hasMic) {
                                                startAudioRecording()
                                            } else {
                                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            }
                                        },
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Mic,
                                            contentDescription = "Sprachnachricht aufnehmen",
                                            tint = AppAccent,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                } else {
                                    // Send Button
                                    Button(
                                        onClick = {
                                            val textToSend = messageInput.trim()
                                            if (textToSend.isNotBlank()) {
                                                messageInput = ""
                                                val activeReply = replyingToMessage
                                                replyingToMessage = null

                                                coroutineScope.launch(Dispatchers.IO) {
                                                    try {
                                                        val finalPayloadText = if (activeReply != null) {
                                                            val quotedSnippet = getMessageReplyPreview(activeReply)
                                                            "[TRIVOR_REPLY:$quotedSnippet]$textToSend"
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
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "Senden",
                                            tint = AppOnAccent,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Camera Choice Dialog (Photo vs Video)
    if (showCameraChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showCameraChoiceDialog = false },
            containerColor = AppSurface,
            title = { Text("Kamera", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = { Text("Möchtest du ein Foto oder ein Video aufnehmen und sicher senden?", color = AppTextMuted) },
            confirmButton = {
                Button(
                    onClick = {
                        showCameraChoiceDialog = false
                        try {
                            cameraPhotoFile = File(context.cacheDir, "cam_photo_${System.currentTimeMillis()}.jpg")
                            val photoUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cameraPhotoFile!!)
                            highResCameraLauncher.launch(photoUri)
                        } catch (e: Exception) {
                            Toast.makeText(context, "Fehler: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) { Text("Foto aufnehmen", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showCameraChoiceDialog = false
                        try {
                            cameraVideoFile = File(context.cacheDir, "cam_vid_${System.currentTimeMillis()}.mp4")
                            val videoUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cameraVideoFile!!)
                            highResVideoLauncher.launch(videoUri)
                        } catch (e: Exception) {
                            Toast.makeText(context, "Fehler: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppAccent)
                ) { Text("Video aufnehmen", fontWeight = FontWeight.Bold) }
            }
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

    // Message Management Dialog (Long-press: Reply, Edit, Delete, Copy)
    messageToManage?.let { msg ->
        val canEdit = msg.isFromMe && (System.currentTimeMillis() - msg.timestamp < 15 * 60 * 1000L) && !msg.isDeleted && !msg.viewOnce
        val canDelete = msg.isFromMe && !msg.isDeleted

        AlertDialog(
            onDismissRequest = { messageToManage = null },
            containerColor = AppSurface,
            title = { Text("Nachricht", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            replyingToMessage = msg
                            messageToManage = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AppAccent)
                    ) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.Reply, contentDescription = "Antworten", modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Antworten", fontWeight = FontWeight.Bold)
                    }

                    if (canEdit) {
                        OutlinedButton(
                            onClick = {
                                messageToEdit = msg
                                editInputText = msg.text
                                messageToManage = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AppAccent)
                        ) {
                            Text("Nachricht bearbeiten", fontWeight = FontWeight.Bold)
                        }
                    }

                    if (canDelete) {
                        OutlinedButton(
                            onClick = {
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
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Für alle löschen", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            val targetMsgId = msg.id
                            messageToManage = null
                            LocalStorageManager.deleteSingleMessage(context, contact.trivorId, targetMsgId)
                            Toast.makeText(context, "Nachricht gelöscht", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AppTextMuted)
                    ) {
                        Text("Nur für mich löschen", color = AppTextMuted, fontWeight = FontWeight.Bold)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { messageToManage = null }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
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

/** Zeigt bei selbstlöschenden Nachrichten die Restzeit. Vor dem Lesen steht dort "nach Lesen". */
@Composable
private fun DisappearCountdown(expiresAt: Long) {
    val now by produceState(System.currentTimeMillis(), expiresAt) {
        while (expiresAt > 0L) {
            value = System.currentTimeMillis()
            val left = expiresAt - value
            delay(if (left in 1..60_000L) 1000L else 15_000L)
        }
    }
    Text(
        text = if (expiresAt > 0L) "löscht in " + de.devteck.aeroxchat.util.Disappearing.remainingLabel(expiresAt, now) else "löscht nach Lesen",
        fontSize = 10.5.sp,
        fontFamily = de.devteck.aeroxchat.ui.theme.Mono,
        color = AppAccent
    )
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
