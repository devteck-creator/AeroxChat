package de.devteck.aeroxchat.ui.chat

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.LocalStorageManager
import java.io.File

/** Eine Nachricht im Chat: Sprechblase mit Zitat, Inhalt, Uhrzeit und Häkchen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageRow(
    item: ChatUiItem.MessageItem,
    contactName: String,
    highlighted: Boolean,
    search: String,
    maxWidth: Dp,
    canReply: Boolean,
    quoted: (ChatMessage) -> ChatMessage?,
    images: ChatImages,
    voice: VoicePlayer,
    onReply: () -> Unit,
    onMenu: () -> Unit,
    onJump: (String) -> Unit,
    onOpenOnce: () -> Unit,
    onOpenImage: (Bitmap) -> Unit,
    onOpenVideo: (File) -> Unit
) {
    val msg = item.message
    val mine = msg.isFromMe
    val type = remember(msg.msgType, msg.text) { LocalStorageManager.detectMessageType(msg.msgType, msg.text) }
    val metaColor = if (mine) AppMetaMine else AppMetaOther
    val meta: @Composable () -> Unit = { MessageMeta(msg, metaColor) }
    val media = !msg.isDeleted && !msg.viewOnce && (type == "image" || type == "video")
    val flash by animateColorAsState(if (highlighted) AppAccent.copy(alpha = 0.22f) else Color.Transparent, tween(250), label = "highlight")

    SwipeToReply(
        enabled = canReply && !msg.isDeleted,
        onReply = onReply,
        modifier = Modifier.background(flash).padding(top = if (item.first) 6.dp else 2.dp)
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
            val shape = remember(mine, item.first, item.last) { BubbleShape(mine, item.first, item.last) }
            Column(
                modifier = Modifier
                    .shadow(if (ThemeState.dark) 0.dp else 0.8.dp, shape)
                    .clip(shape)
                    .background(if (mine) AppBubbleMine else AppBubbleOther)
                    .combinedClickable(onClick = {}, onLongClick = onMenu)
                    .padding(start = if (mine) 0.dp else BubbleTail, end = if (mine) BubbleTail else 0.dp)
                    .then(if (media) Modifier.padding(3.dp) else Modifier.padding(start = 11.dp, end = 10.dp, top = 6.dp, bottom = 6.dp))
                    .widthIn(max = maxWidth - 28.dp)
            ) {
                val quote: (@Composable () -> Unit)? = if (msg.replyToText.isNullOrBlank() || msg.isDeleted) null else ({
                    val source = remember(msg.id) { quoted(msg) }
                    QuoteBlock(
                        name = source?.let { if (it.isFromMe) "Du" else contactName },
                        text = msg.replyToText,
                        accent = AppAccent,
                        textColor = metaColor,
                        onClick = source?.let { { onJump(it.id) } }
                    )
                })
                WithQuote(quote) {
                    when {
                        msg.isDeleted -> DeletedText(metaColor, meta)
                        msg.viewOnce -> Column(horizontalAlignment = Alignment.End) {
                            ViewOnceBubble(message = msg, onOpen = onOpenOnce)
                            Box(Modifier.padding(top = 4.dp)) { meta() }
                        }
                        type == "image" -> ImageBubble(msg, images, maxWidth - 28.dp, onOpenImage, onMenu)
                        type == "video" -> VideoMessageBubble(msg, maxWidth - 28.dp, onOpenVideo, onMenu)
                        type == "audio" -> VoiceBubble(msg, voice, metaColor, (maxWidth - 28.dp).coerceAtMost(286.dp), onMenu)
                        else -> {
                            val text = if (type == "file") getMessageReplyPreview(msg) else msg.text
                            val big = remember(text) { ChatLayout.isBigEmoji(text) }
                            TextWithMeta(
                                text = remember(text, search, AppAccent) { marked(text, search, AppAccent) },
                                style = TextStyle(
                                    fontSize = if (big) 38.sp else 16.sp,
                                    lineHeight = if (big) 46.sp else 21.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                meta = meta
                            )
                        }
                    }
                }
                // Bei Problemen reicht das Symbol nicht: sagen, woran es liegt.
                if (mine && !msg.isDeleted && SendStatus.needsText(msg.sendStatus)) Text(
                    text = SendStatus.label(msg.sendStatus),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = if (SendStatus.isFailed(msg.sendStatus)) AppErrorOnMine else AppMetaMine,
                    modifier = Modifier.align(Alignment.End).padding(top = 3.dp, start = 4.dp, end = 4.dp, bottom = if (media) 4.dp else 0.dp)
                )
            }
        }
    }
}

private fun marked(text: String, search: String, accent: Color): AnnotatedString =
    if (search.isBlank()) AnnotatedString(text) else buildAnnotatedString {
        append(text)
        ChatSearch.highlightRanges(text, search).forEach { addStyle(SpanStyle(background = accent.copy(alpha = 0.35f)), it.first, it.last + 1) }
    }
