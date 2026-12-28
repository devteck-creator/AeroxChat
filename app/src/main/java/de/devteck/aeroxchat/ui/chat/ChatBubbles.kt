package de.devteck.aeroxchat.ui.chat

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.Disappearing
import de.devteck.aeroxchat.util.Outbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Platz für die Spitze der Sprechblase. Alle Blasen lassen ihn frei, damit sie bündig untereinanderstehen. */
val BubbleTail = 7.dp

/** Sprechblase: Innerhalb einer Gruppe sind die Ecken auf der eigenen Seite eng, die letzte bekommt eine Spitze. */
class BubbleShape(private val mine: Boolean, private val first: Boolean, private val last: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val tail = with(density) { BubbleTail.toPx() }
        val r = with(density) { 18.dp.toPx() }.coerceAtMost(size.height / 2)
        val tight = with(density) { 6.dp.toPx() }.coerceAtMost(r)
        val w = size.width
        val h = size.height
        val right = w - tail
        val top = if (first) r else tight
        // Für die eigene Seite (rechts) gezeichnet und für den Kontakt gespiegelt.
        fun x(v: Float) = if (mine) v else w - v
        val p = Path().apply {
            moveTo(x(r), 0f)
            lineTo(x(right - top), 0f)
            quadraticTo(x(right), 0f, x(right), top)
            if (last) {
                val t = tail * 1.7f
                lineTo(x(right), h - t)
                cubicTo(x(right), h - t * 0.45f, x(right + tail * 0.35f), h - tail * 0.25f, x(w), h)
                cubicTo(x(right + tail * 0.1f), h, x(right - tail * 0.5f), h - tail * 0.1f, x(right - tail * 0.9f), h - tail * 0.45f)
                quadraticTo(x(right - tail * 1.5f), h, x(right - r), h)
            } else {
                lineTo(x(right), h - tight)
                quadraticTo(x(right), h, x(right - tight), h)
            }
            lineTo(x(r), h)
            quadraticTo(x(0f), h, x(0f), h - r)
            lineTo(x(0f), r)
            quadraticTo(x(0f), 0f, x(r), 0f)
            close()
        }
        return Outline.Generic(p)
    }

    override fun equals(other: Any?) = other is BubbleShape && other.mine == mine && other.first == first && other.last == last
    override fun hashCode() = (if (mine) 4 else 0) + (if (first) 2 else 0) + (if (last) 1 else 0)
}

/** Nach rechts wischen heißt antworten. Die Blase folgt dem Finger, ein Symbol zeigt, ab wann es zählt. */
@Composable
fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val offset = remember { Animatable(0f) }
    val density = LocalDensity.current
    val trigger = with(density) { 56.dp.toPx() }
    val reply by rememberUpdatedState(onReply)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (!enabled) Modifier else Modifier.pointerInput(Unit) {
                var pull = 0f
                fun settle() { scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 500f)) } }
                detectHorizontalDragGestures(
                    onDragStart = { pull = 0f },
                    onDragEnd = { if (pull >= trigger) reply(); settle() },
                    onDragCancel = { settle() },
                    onHorizontalDrag = { change, amount ->
                        val was = pull
                        pull = (pull + amount).coerceIn(0f, trigger * 1.25f)
                        if (pull > 0f) change.consume()
                        if (was < trigger && pull >= trigger) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        scope.launch { offset.snapTo(pull) }
                    }
                )
            })
    ) {
        if (offset.value > 1f) {
            val part = (offset.value / trigger).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .size(32.dp)
                    .alpha(part)
                    .clip(CircleShape)
                    .background(if (part >= 1f) AppAccentFill else AppSurfaceHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, tint = if (part >= 1f) AppOnAccent else AppTextMuted, modifier = Modifier.size(18.dp))
            }
        }
        Box(Modifier.fillMaxWidth().offset { IntOffset(offset.value.roundToInt(), 0) }) { content() }
    }
}

/** Uhrzeit, Häkchen und Hinweise unten rechts in der Blase. */
@Composable
fun MessageMeta(message: ChatMessage, color: Color, modifier: Modifier = Modifier) {
    val style = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, color = color)
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (message.disappearMs > 0L) DisappearMark(message.expiresAt, color, style)
        if (message.isEdited && !message.isDeleted) Text("bearbeitet", style = style, maxLines = 1)
        Text(ChatDates.time(message.timestamp), style = style, maxLines = 1)
        if (message.isFromMe && !message.isDeleted) SendMark(message, color)
    }
}

/** Uhr = unterwegs, ein Häkchen = beim Server, zwei Häkchen = auf dem Handy des Kontakts. */
@Composable
fun SendMark(message: ChatMessage, color: Color, size: Dp = 15.dp) = SendMark(message.sendStatus, message.timestamp, color, size)

@Composable
fun SendMark(status: String, timestamp: Long, color: Color, size: Dp = 15.dp) {
    // Neue Nachrichten gelten im Speicher sofort als gesendet. Bis feststeht, ob sie wirklich hinaus sind, zeigt die App die Uhr.
    val settled by produceState(System.currentTimeMillis() - timestamp >= SETTLE_MS, timestamp) {
        val left = timestamp + SETTLE_MS - System.currentTimeMillis()
        if (left in 1..SETTLE_MS) delay(left)
        value = true
    }
    var mark = SendStatus.mark(status)
    if (mark == SendStatus.Mark.SENT && !settled) mark = SendStatus.Mark.CLOCK
    Icon(
        imageVector = when (mark) {
            SendStatus.Mark.CLOCK -> Icons.Default.Schedule
            SendStatus.Mark.SENT -> Icons.Default.Done
            SendStatus.Mark.DELIVERED -> Icons.Default.DoneAll
            SendStatus.Mark.FAILED -> Icons.Default.ErrorOutline
        },
        contentDescription = if (mark == SendStatus.Mark.CLOCK && status == SendStatus.SENT) "wird gesendet" else SendStatus.label(status),
        tint = if (mark == SendStatus.Mark.FAILED) AppErrorOnMine else color,
        modifier = Modifier.size(if (mark == SendStatus.Mark.CLOCK) size - 3.dp else size)
    )
}

private const val SETTLE_MS = Outbox.SLOW_MS + 300L

/** Selbstlöschende Nachricht: Uhr, und sobald sie gelesen ist, die Restzeit. */
@Composable
private fun DisappearMark(expiresAt: Long, color: Color, style: TextStyle) {
    val now by produceState(System.currentTimeMillis(), expiresAt) {
        while (expiresAt > 0L) {
            value = System.currentTimeMillis()
            delay(if (expiresAt - value in 1..60_000L) 1000L else 15_000L)
        }
    }
    Icon(Icons.Default.Timer, contentDescription = if (expiresAt > 0L) "löscht sich in" else "löscht sich nach dem Lesen", tint = color, modifier = Modifier.size(12.dp))
    if (expiresAt > 0L) Text(Disappearing.remainingLabel(expiresAt, now), style = style, maxLines = 1)
}

/** Text mit Uhrzeit: Passt sie noch in die letzte Zeile, steht sie dort, sonst darunter. */
@Composable
fun TextWithMeta(text: AnnotatedString, style: TextStyle, meta: @Composable () -> Unit) {
    val lines = remember { arrayOfNulls<TextLayoutResult>(1) }
    Layout(content = {
        Text(text = text, style = style, onTextLayout = { lines[0] = it })
        Box { meta() }
    }) { (textPart, metaPart), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val t = textPart.measure(loose)
        val m = metaPart.measure(loose)
        val lastLine = lines[0]?.let { ceil(it.getLineRight(it.lineCount - 1)).toInt() } ?: t.width
        val beside = lastLine + 10.dp.roundToPx() + m.width
        val fits = beside <= constraints.maxWidth
        val w = maxOf(t.width, if (fits) beside else m.width, constraints.minWidth)
        val h = if (fits) maxOf(t.height + 1.dp.roundToPx(), m.height) else t.height + m.height
        layout(w, h) {
            t.place(0, 0)
            m.place(w - m.width, h - m.height)
        }
    }
}

/** Zitat über dem Inhalt. Das Zitat wird so breit wie die Blase, macht sie aber nicht unnötig breit. */
@Composable
fun WithQuote(quote: (@Composable () -> Unit)?, content: @Composable () -> Unit) {
    if (quote == null) return content()
    Layout(content = {
        Box { quote() }
        Box(propagateMinConstraints = true) { content() }
    }) { (q, c), constraints ->
        val wish = q.maxIntrinsicWidth(constraints.maxHeight).coerceAtMost(constraints.maxWidth)
        val body = c.measure(constraints.copy(minWidth = wish, minHeight = 0))
        val top = q.measure(constraints.copy(minWidth = body.width, maxWidth = body.width, minHeight = 0))
        val gap = 6.dp.roundToPx()
        layout(body.width, top.height + gap + body.height) {
            top.place(0, 0)
            body.place(0, top.height + gap)
        }
    }
}

@Composable
fun QuoteBlock(name: String?, text: String, accent: Color, textColor: Color, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.13f))
            .drawBehind { drawRect(accent, size = Size(3.dp.toPx(), size.height)) }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 11.dp, end = 10.dp, top = 5.dp, bottom = 6.dp)
    ) {
        if (name != null) Text(name, color = accent, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text, color = textColor, fontSize = 13.5.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun DateChip(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        color = AppTextMuted,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(AppSurface)
            .padding(horizontal = 12.dp, vertical = 5.dp)
    )
}

@Composable
fun UnreadDivider(count: Int) {
    Text(
        text = if (count == 1) "1 ungelesene Nachricht" else "$count ungelesene Nachrichten",
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = AppAccent,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).background(AppSurface).padding(vertical = 5.dp)
    )
}

/** Hinweise der App: „Chat gestartet“, Warnungen und Änderungen an den Einstellungen. */
@Composable
fun NoticeBanner(message: ChatMessage, onRemove: () -> Unit) {
    val warning = message.msgType == "system" || message.text.startsWith("⚠️")
    val start = ChatLayout.isStart(message)
    val text = if (start) "Nachrichten und Medien sind Ende-zu-Ende-verschlüsselt. Nur du und dein Kontakt könnt sie lesen."
    else message.text.removePrefix("⚠️").trim()
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(if (warning) AppErrorContainer else if (start) AppSuccessContainer else AppSurface)
                .padding(start = 14.dp, end = if (warning) 2.dp else 14.dp, top = if (warning) 2.dp else 8.dp, bottom = if (warning) 2.dp else 8.dp)
        ) {
            if (warning || start) Icon(
                imageVector = if (warning) Icons.Default.Warning else Icons.Default.Lock,
                contentDescription = null,
                tint = if (warning) AppError else AppSuccess,
                modifier = Modifier.padding(end = 10.dp).size(15.dp)
            )
            Text(
                text = text,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = if (warning) AppOnErrorContainer else if (start) AppOnSurface else AppTextMuted,
                textAlign = if (warning || start) TextAlign.Start else TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (warning) IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Hinweis entfernen", tint = AppOnErrorContainer, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
fun DeletedText(color: Color, meta: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Block, contentDescription = null, tint = color, modifier = Modifier.padding(end = 6.dp).size(16.dp))
        TextWithMeta(AnnotatedString("Diese Nachricht wurde gelöscht"), TextStyle(fontSize = 15.sp, lineHeight = 20.sp, color = color, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic), meta)
    }
}

/**
 * Entschlüsselte Fotos, solange der Chat offen ist: Beim Scrollen erscheinen sie sofort wieder.
 * Der Speicher gehört zum Bildschirm und ist weg, sobald der Chat verlassen oder die App gesperrt wird.
 */
class ChatImages(maxBytes: Int = 48 * 1024 * 1024) {
    private val bitmaps = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val ratios = HashMap<String, Float>()

    fun get(id: String): Bitmap? = bitmaps.get(id)
    fun ratio(id: String): Float? = ratios[id]
    fun put(id: String, bitmap: Bitmap) {
        bitmaps.put(id, bitmap)
        ratios[id] = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
    }

    /** Gelöschte und abgelaufene Fotos sofort vergessen. */
    fun keepOnly(ids: Set<String>) {
        bitmaps.snapshot().keys.filter { it !in ids }.forEach { bitmaps.remove(it) }
        ratios.keys.retainAll(ids)
    }
}

/** Foto im richtigen Seitenverhältnis, die Uhrzeit liegt auf dem Bild. */
@Composable
fun ImageBubble(message: ChatMessage, images: ChatImages, maxWidth: Dp, onOpen: (Bitmap) -> Unit, onLongPress: () -> Unit) {
    var bitmap by remember(message.id) { mutableStateOf(images.get(message.id)) }
    var failed by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(message.id, message.text) {
        if (bitmap != null) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) {
            try {
                val file = File(message.text)
                if (file.exists()) de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(file.absolutePath)
                else {
                    val bytes = android.util.Base64.decode(message.text, android.util.Base64.NO_WRAP)
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size).also { de.devteck.aeroxchat.crypto.CryptoManager.wipeMemory(bytes) }
                }
            } catch (_: Exception) {
                null
            }
        }?.also { images.put(message.id, it) }
        failed = bitmap == null
    }
    val shown = bitmap
    val ratio = (shown?.let { it.width.toFloat() / it.height.coerceAtLeast(1) } ?: images.ratio(message.id) ?: 1f).coerceIn(0.62f, 1.9f)
    MediaFrame(message, maxWidth, ratio, onLongPress, { shown?.let(onOpen) }) {
        if (shown != null) Image(bitmap = shown.asImageBitmap(), contentDescription = "Foto", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else if (failed) Text("Foto nicht lesbar", color = Color.White, fontSize = 13.sp)
        else CircularProgressIndicator(color = AppAccentFill, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
    }
}

/** Rahmen für Fotos und Videos: Größe, runde Ecken und die Uhrzeit auf dunklem Verlauf. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaFrame(message: ChatMessage, maxWidth: Dp, ratio: Float, onLongPress: () -> Unit, onClick: () -> Unit, content: @Composable () -> Unit) {
    // Hochformat wird schmaler, damit ein Foto nie höher als gut die Hälfte des Bildschirms ist.
    val width = if (ratio < 1f) maxWidth * (0.62f + 0.3f * ratio) else maxWidth
    Box(
        modifier = Modifier
            .width(width)
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(15.dp))
            .background(Color(0xFF15181D))
            .combinedClickable(onClick = onClick, onLongClick = onLongPress),
        contentAlignment = Alignment.Center
    ) {
        content()
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))))
                .padding(start = 10.dp, end = 9.dp, top = 18.dp, bottom = 5.dp),
            contentAlignment = Alignment.CenterEnd
        ) { MessageMeta(message, Color.White) }
    }
}
