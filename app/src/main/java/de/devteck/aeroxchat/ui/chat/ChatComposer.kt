package de.devteck.aeroxchat.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.ui.theme.*

/** Zitat, auf das gerade geantwortet wird. */
data class ReplyDraft(val name: String, val text: String)

/** Eingabeleiste: Textfeld mit Anhängen, rechts ein Knopf, der je nach Lage aufnimmt oder sendet. */
@Composable
fun ChatComposer(
    text: String,
    onTextChange: (String) -> Unit,
    reply: ReplyDraft?,
    onCancelReply: () -> Unit,
    viewOnce: Boolean,
    onViewOnceOff: () -> Unit,
    recorder: VoiceRecorder,
    onAttach: () -> Unit,
    onCamera: () -> Unit,
    onSendText: () -> Unit,
    /** Startet die Aufnahme. false: Es fehlt noch die Erlaubnis für das Mikrofon oder es ging nicht. */
    onRecord: () -> Boolean,
    onSendVoice: () -> Unit
) {
    // Finger liegt noch auf dem Mikrofon: Loslassen sendet, nach links wischen verwirft.
    var holding by remember { mutableStateOf(false) }
    var dragLeft by remember { mutableFloatStateOf(0f) }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Surface(color = AppSurface, shape = RoundedCornerShape(24.dp), shadowElevation = 1.dp, modifier = Modifier.weight(1f)) {
            if (recorder.isActive) RecordingBar(recorder, holding, dragLeft)
            else Column(modifier = Modifier.animateContentSize(tween(150))) {
                if (reply != null) ReplyBar(reply, onCancelReply)
                if (viewOnce) ViewOnceBar(onViewOnceOff)
                Row(verticalAlignment = Alignment.Bottom) {
                    BasicTextField(
                        value = text,
                        onValueChange = onTextChange,
                        maxLines = 6,
                        textStyle = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(AppAccent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        decorationBox = { field ->
                            Box(Modifier.heightIn(min = 48.dp).padding(start = 18.dp, top = 12.dp, bottom = 12.dp), contentAlignment = Alignment.CenterStart) {
                                if (text.isEmpty()) Text("Nachricht", fontSize = 16.sp, lineHeight = 22.sp, color = AppTextMuted)
                                field()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    BarButton(Icons.Default.AttachFile, "Foto, Video oder Kamera", onAttach)
                    AnimatedVisibility(visible = text.isBlank()) { BarButton(Icons.Default.PhotoCamera, "Foto aufnehmen", onCamera) }
                    Spacer(Modifier.width(4.dp))
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        ActionButton(
            sends = text.isNotBlank() || (recorder.isActive && !holding),
            isRecording = recorder.isActive,
            holding = holding,
            level = if (recorder.isActive) recorder.levels.lastOrNull() ?: 0f else 0f,
            onSend = { if (recorder.isActive) onSendVoice() else onSendText() },
            onRecord = onRecord,
            onHold = { on, left -> holding = on; dragLeft = left },
            onRelease = {
                when (it) {
                    VoiceLogic.Release.HANDS_FREE -> {}
                    VoiceLogic.Release.SEND -> onSendVoice()
                    VoiceLogic.Release.CANCEL -> recorder.cancel()
                }
            }
        )
    }
}

@Composable
private fun BarButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(width = 42.dp, height = 48.dp)) {
        Icon(icon, contentDescription = label, tint = AppTextMuted, modifier = Modifier.size(23.dp))
    }
}

@Composable
private fun ActionButton(
    sends: Boolean,
    isRecording: Boolean,
    holding: Boolean,
    level: Float,
    onSend: () -> Unit,
    onRecord: () -> Boolean,
    onHold: (Boolean, Float) -> Unit,
    onRelease: (VoiceLogic.Release) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    // Die Geste läuft über mehrere Neuzeichnungen, deshalb immer den aktuellen Stand lesen.
    val isSending by rememberUpdatedState(sends)
    val recording by rememberUpdatedState(isRecording)
    val send by rememberUpdatedState(onSend)
    val record by rememberUpdatedState(onRecord)
    val hold by rememberUpdatedState(onHold)
    val release by rememberUpdatedState(onRelease)
    val size by animateFloatAsState(if (holding) 1.25f + 0.25f * level else 1f, tween(110), label = "micScale")

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
        Box(Modifier.size(48.dp).scale(size).clip(CircleShape).background(AppAccentFill))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = if (sends) "Senden" else "Sprachnachricht aufnehmen"
                    onClick { if (isSending) send() else record(); true }
                }
                .pointerInput(Unit) {
                    val cancelAt = 110.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val holds = !isSending && !recording
                        if (holds && !record()) return@awaitEachGesture
                        if (holds) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            hold(true, 0f)
                        }
                        var left = 0f
                        var inside = true
                        var ended = false
                        var at = down.uptimeMillis
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                at = change.uptimeMillis
                                left = (down.position.x - change.position.x).coerceAtLeast(0f)
                                inside = change.position.x in -20f..this.size.width + 20f && change.position.y in -20f..this.size.height + 20f
                                change.consume()
                                if (holds) hold(true, left / cancelAt)
                                if (holds && left >= cancelAt) break
                                if (!change.pressed) break
                            }
                            ended = true
                        } finally {
                            if (holds) {
                                hold(false, 0f)
                                // Geste vom System abgebrochen: weiter aufnehmen, damit nichts ungewollt hinausgeht oder verloren ist.
                                if (ended) {
                                    val result = VoiceLogic.release(at - down.uptimeMillis, left, cancelAt)
                                    if (result == VoiceLogic.Release.CANCEL) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    release(result)
                                }
                            } else if (ended && inside) send()
                        }
                    }
                }
        ) {
            AnimatedContent(
                targetState = sends,
                transitionSpec = { (scaleIn(tween(140), 0.5f) + fadeIn(tween(140))) togetherWith (scaleOut(tween(100), 0.5f) + fadeOut(tween(100))) },
                label = "micOrSend"
            ) { send ->
                Icon(
                    imageVector = if (send) Icons.AutoMirrored.Filled.Send else Icons.Default.Mic,
                    contentDescription = null,
                    tint = AppOnAccent,
                    modifier = Modifier.padding(start = if (send) 3.dp else 0.dp).size(if (send) 22.dp else 25.dp)
                )
            }
        }
    }
}

@Composable
private fun RecordingBar(recorder: VoiceRecorder, holding: Boolean, dragLeft: Float) {
    val blink by rememberInfiniteTransition(label = "rec").animateFloat(1f, 0.25f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "recAlpha")
    Row(modifier = Modifier.fillMaxWidth().height(48.dp).padding(start = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!holding) IconButton(onClick = { recorder.cancel() }, modifier = Modifier.size(42.dp)) {
            Icon(Icons.Default.DeleteOutline, contentDescription = "Aufnahme verwerfen", tint = AppError, modifier = Modifier.size(23.dp))
        }
        Box(
            Modifier.padding(start = if (holding) 12.dp else 4.dp, end = 8.dp).size(9.dp)
                .alpha(if (recorder.isPaused) 0.35f else blink).clip(CircleShape).background(AppError)
        )
        Text(
            text = VoiceLogic.time(recorder.elapsedMs),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(44.dp)
        )
        if (holding) {
            Row(
                modifier = Modifier.weight(1f).alpha((1f - dragLeft * 0.8f).coerceIn(0.2f, 1f)).padding(end = (dragLeft.coerceIn(0f, 1f) * 60).dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = AppTextMuted, modifier = Modifier.size(18.dp))
                Text("Zum Verwerfen wischen", fontSize = 14.sp, color = AppTextMuted, maxLines = 1)
            }
        } else {
            LiveWave(recorder.levels, Modifier.weight(1f).height(28.dp).padding(horizontal = 6.dp))
            IconButton(onClick = { recorder.togglePause() }, modifier = Modifier.size(42.dp)) {
                Icon(
                    imageVector = if (recorder.isPaused) Icons.Default.Mic else Icons.Default.Pause,
                    contentDescription = if (recorder.isPaused) "Weiter aufnehmen" else "Aufnahme anhalten",
                    tint = AppAccent,
                    modifier = Modifier.size(23.dp)
                )
            }
        }
    }
}

/** Lautstärke beim Aufnehmen, die neueste steht rechts. */
@Composable
private fun LiveWave(levels: List<Float>, modifier: Modifier) {
    val color = AppAccent
    Canvas(modifier) {
        val bar = 2.5.dp.toPx()
        val step = 4.5.dp.toPx()
        val count = (size.width / step).toInt()
        for (i in 0 until count) {
            val level = levels.getOrNull(levels.size - 1 - i) ?: break
            val h = (size.height * level).coerceAtLeast(bar)
            drawRoundRect(color, Offset(size.width - bar - i * step, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
        }
    }
}

@Composable
private fun ReplyBar(reply: ReplyDraft, onCancel: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        QuoteBlock(reply.name, reply.text, AppAccent, AppTextMuted, onClick = null, modifier = Modifier.weight(1f))
        IconButton(onClick = onCancel, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Default.Close, contentDescription = "Antwort verwerfen", tint = AppTextMuted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun ViewOnceBar(onOff: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(AppAccent.copy(alpha = 0.14f))
            .clickable(onClickLabel = "Ausschalten", onClick = onOff)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Visibility, contentDescription = null, tint = AppAccent, modifier = Modifier.size(18.dp))
        Text("Nächstes Foto/Video: einmal ansehbar", fontSize = 13.sp, lineHeight = 18.sp, color = AppAccent, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Icon(Icons.Default.Close, contentDescription = "Ausschalten", tint = AppAccent, modifier = Modifier.size(16.dp))
    }
}
