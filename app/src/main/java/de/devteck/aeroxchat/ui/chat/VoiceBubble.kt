package de.devteck.aeroxchat.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppOnAccent
import de.devteck.aeroxchat.util.VoiceMemory

/** Sprachnachricht: Wiedergabe-Knopf, Wellenform zum Tippen und Ziehen, Zeit und Tempo. */
@Composable
fun VoiceBubble(message: ChatMessage, player: VoicePlayer, metaColor: Color, width: Dp, onLongPress: () -> Unit) {
    val wave by produceState(VoiceMemory.get(message.id), message.id) { value = VoiceWaveReader.load(message) }
    val active = player.activeId == message.id
    val playing = active && player.isPlaying
    val duration = player.duration(message.id).takeIf { it > 0L } ?: wave?.durationMs ?: message.durationMs.coerceIn(0L, 24 * 3_600_000L)
    val position = player.position(message.id)
    // Während des Ziehens zeigt die Wellenform den Finger, nicht die Wiedergabe.
    var drag by remember(message.id) { mutableFloatStateOf(-1f) }
    val shown = if (drag >= 0f) drag else VoiceLogic.fraction(position, duration)
    val seekTo = { f: Float -> player.seek(message.id, VoiceLogic.positionAt(f, duration)) }

    Row(modifier = Modifier.width(width).padding(top = 3.dp), verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 1.dp)
                .size(44.dp)
                .clip(CircleShape)
                .background(AppAccentFill)
                .clickable { player.toggle(message) },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (playing) "Anhalten" else "Sprachnachricht abspielen",
                tint = AppOnAccent,
                modifier = Modifier.size(28.dp)
            )
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
            Waveform(
                peaks = wave?.peaks,
                fraction = shown,
                played = AppAccent,
                rest = metaColor.copy(alpha = 0.5f),
                onDrag = { drag = it },
                onDragEnd = { if (drag >= 0f) seekTo(drag); drag = -1f },
                onTap = seekTo,
                onLongPress = onLongPress,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .semantics {
                        contentDescription = "Sprachnachricht, ${VoiceLogic.time(duration)}"
                        progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                        setProgress { seekTo(it); true }
                    }
            )
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                val at = if (drag >= 0f) VoiceLogic.positionAt(drag, duration) else position
                Text(
                    text = if (active || at > 0L) "${VoiceLogic.time(at)} / ${VoiceLogic.time(duration)}" else VoiceLogic.time(duration),
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    color = metaColor,
                    maxLines = 1
                )
                if (active) {
                    Text(
                        text = VoiceLogic.speedLabel(player.speed),
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = AppAccent,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(AppAccent.copy(alpha = 0.16f))
                            .clickable(onClickLabel = "Tempo ändern") { player.nextSpeed() }
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                MessageMeta(message, metaColor)
            }
        }
    }
}

/** Balken mit rundem Anfasser. [peaks] null: wird noch berechnet oder ist nicht lesbar, dann bleiben die Balken flach. */
@Composable
fun Waveform(
    peaks: FloatArray?,
    fraction: Float,
    played: Color,
    rest: Color,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onTap: (Float) -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val drag by rememberUpdatedState(onDrag)
    val dragEnd by rememberUpdatedState(onDragEnd)
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(onLongPress = { longPress() }) { tap((it.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { drag((it.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = { dragEnd() },
                    onDragCancel = { dragEnd() }
                ) { change, _ ->
                    change.consume()
                    drag((change.position.x / size.width).coerceIn(0f, 1f))
                }
            }
    ) {
        val bar = 2.5.dp.toPx()
        val step = 4.5.dp.toPx()
        val count = ((size.width + step - bar) / step).toInt().coerceAtLeast(1)
        val bars = VoiceLogic.resample(peaks ?: FloatArray(0), count)
        val at = size.width * fraction
        for (i in 0 until count) {
            val x = i * step
            val h = (size.height * 0.86f * bars[i]).coerceAtLeast(bar)
            drawRoundRect(
                color = if (fraction > 0f && x + bar / 2 <= at) played else rest,
                topLeft = Offset(x, (size.height - h) / 2),
                size = Size(bar, h),
                cornerRadius = CornerRadius(bar / 2)
            )
        }
        val knob = 5.5.dp.toPx()
        drawCircle(played, knob, Offset(at.coerceIn(knob, size.width - knob), size.height / 2))
    }
}
