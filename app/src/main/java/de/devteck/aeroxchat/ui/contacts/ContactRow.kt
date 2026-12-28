package de.devteck.aeroxchat.ui.contacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.ui.chat.ChatDates
import de.devteck.aeroxchat.ui.chat.ChatPreview
import de.devteck.aeroxchat.ui.chat.SendMark
import de.devteck.aeroxchat.ui.chat.VoiceLogic
import de.devteck.aeroxchat.ui.components.AppAvatar
import de.devteck.aeroxchat.ui.theme.*

/** Eine Zeile der Chatliste: Bild, Name, letzte Nachricht, Zeit und Ungelesenes. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContactItem(
    contact: Contact,
    /** Letzte Nachricht. null bei Anfragen, dann steht dort [Contact.lastMessage]. */
    preview: ChatPreview? = null,
    /** Schlüssel persönlich geprüft (QR-Code gescannt oder Sicherheitsnummer verglichen). */
    checked: Boolean = false,
    divider: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onConfirm: () -> Unit = {},
    onReject: () -> Unit = {},
    onCancel: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val unread = contact.unreadCount > 0
    val waiting = contact.isPending && contact.lastMessage.startsWith("Warte")
    Column(modifier = modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Row(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 9.dp), verticalAlignment = Alignment.Top) {
            AppAvatar(name = contact.name, avatarPath = contact.avatarPath, size = 54.dp, colorKey = contact.trivorId, modifier = Modifier.padding(bottom = 9.dp))
            Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
                Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = contact.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (contact.isVerified && !contact.isPending) Icon(
                            imageVector = if (checked) Icons.Default.VerifiedUser else Icons.Default.Lock,
                            contentDescription = if (checked) "Geprüft" else "Noch nicht geprüft",
                            tint = if (checked) AppSuccess else AppTextMuted,
                            modifier = Modifier.padding(start = 6.dp).size(14.dp)
                        )
                    }
                    Text(
                        text = if (contact.isPending || preview == null) contact.lastMessageTime else ChatDates.inList(preview.timestamp, System.currentTimeMillis()),
                        fontSize = 12.5.sp,
                        color = if (unread) AppAccent else AppTextMuted,
                        fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 10.dp)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    PreviewLine(contact, preview, unread, Modifier.weight(1f))
                    if (contact.isPinned) Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = "Angepinnt",
                        tint = AppTextMuted,
                        modifier = Modifier.padding(start = 8.dp).size(16.dp).rotate(40f)
                    )
                    if (unread) Box(
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                            .clip(CircleShape)
                            .background(AppAccentFill)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (contact.unreadCount > 99) "99+" else "${contact.unreadCount}", color = AppOnAccent, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (contact.isPending || contact.restartAsked) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    if (waiting) RequestButton("Anfrage abbrechen", onCancel, main = false)
                    else {
                        RequestButton("Annehmen", onConfirm, main = true)
                        RequestButton("Ablehnen", onReject, main = false)
                    }
                }
                Box(Modifier.heightIn(min = 10.dp))
                if (divider) HorizontalDivider(color = AppDivider, thickness = 0.7.dp)
            }
        }
    }
}

@Composable
private fun PreviewLine(contact: Contact, preview: ChatPreview?, unread: Boolean, modifier: Modifier) {
    val color = if (unread) MaterialTheme.colorScheme.onSurface else AppTextMuted
    val plain = contact.isPending || contact.restartAsked || preview == null
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!plain && preview != null) {
            if (preview.fromMe && preview.kind != ChatPreview.Kind.DELETED) Box(Modifier.padding(end = 4.dp)) { SendMark(preview.sendStatus, preview.timestamp, AppTextMuted, 17.dp) }
            val icon = when (preview.kind) {
                ChatPreview.Kind.IMAGE -> Icons.Default.PhotoCamera
                ChatPreview.Kind.VIDEO -> Icons.Default.Videocam
                ChatPreview.Kind.AUDIO -> Icons.Default.Mic
                ChatPreview.Kind.FILE -> Icons.Default.InsertDriveFile
                ChatPreview.Kind.DELETED -> Icons.Default.Block
                else -> null
            }
            if (icon != null) Icon(icon, contentDescription = null, tint = if (preview.kind == ChatPreview.Kind.AUDIO && unread) AppAccent else AppTextMuted, modifier = Modifier.padding(end = 4.dp).size(16.dp))
        }
        Text(
            text = when {
                contact.restartAsked -> "Möchte den Chat neu beginnen"
                plain || preview == null -> contact.lastMessage
                preview.durationMs >= 1000L -> "${preview.text} (${VoiceLogic.time(preview.durationMs)})"
                else -> preview.text
            },
            fontSize = 15.sp,
            lineHeight = 20.sp,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RequestButton(text: String, onClick: () -> Unit, main: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    val padding = PaddingValues(horizontal = 18.dp, vertical = 0.dp)
    if (main) Button(
        onClick = onClick, shape = shape, contentPadding = padding, modifier = Modifier.heightIn(min = 38.dp),
        colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill, contentColor = AppOnAccent)
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
    else OutlinedButton(
        onClick = onClick, shape = shape, contentPadding = padding, modifier = Modifier.heightIn(min = 38.dp),
        border = BorderStroke(1.dp, AppBorder), colors = ButtonDefaults.outlinedButtonColors(contentColor = AppTextMuted)
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun ListHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = AppAccent,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)
    )
}

/** Suchfeld über der Chatliste. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(AppAccent),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { field ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(23.dp)).background(AppSurfaceVariant).padding(start = 14.dp, end = 4.dp)
            ) {
                Icon(Icons.Default.Search, contentDescription = null, tint = AppTextMuted, modifier = Modifier.size(21.dp))
                Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text("Suchen", fontSize = 16.sp, color = AppTextMuted)
                    field()
                }
                if (value.isNotEmpty()) IconButton(onClick = { onChange("") }, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Suche löschen", tint = AppTextMuted, modifier = Modifier.size(20.dp))
                }
            }
        }
    )
}
