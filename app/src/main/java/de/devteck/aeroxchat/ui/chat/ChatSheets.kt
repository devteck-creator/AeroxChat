package de.devteck.aeroxchat.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.devteck.aeroxchat.ui.components.SheetAction
import de.devteck.aeroxchat.ui.theme.*

/** Menü von unten, für Nachrichten, Anhänge und Kontakte. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = AppSurface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) { content() }
    }
}

@Composable
fun SheetTitle(title: String, text: String? = null) {
    Column(modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = AppTextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    HorizontalDivider(color = AppDivider)
}

@Composable
fun MessageSheet(
    title: String,
    preview: String,
    canReply: Boolean,
    canEdit: Boolean,
    canDeleteForAll: Boolean,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onDeleteForAll: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDismiss: () -> Unit
) = ActionSheet(onDismiss) {
    SheetTitle(title, preview)
    if (canReply) SheetAction(Icons.AutoMirrored.Filled.Reply, "Antworten", onClick = onReply)
    if (canEdit) SheetAction(Icons.Default.Edit, "Bearbeiten", onClick = onEdit)
    SheetAction(Icons.Default.DeleteOutline, "Nur für mich löschen", onClick = onDeleteForMe)
    if (canDeleteForAll) SheetAction(Icons.Default.Delete, "Für alle löschen", tint = AppError, onClick = onDeleteForAll)
}

@Composable
fun AttachSheet(
    viewOnce: Boolean,
    onViewOnce: (Boolean) -> Unit,
    onGallery: () -> Unit,
    onPhoto: () -> Unit,
    onVideo: () -> Unit,
    onDismiss: () -> Unit
) = ActionSheet(onDismiss) {
    SheetAction(Icons.Default.PhotoLibrary, "Foto oder Video auswählen", onClick = onGallery)
    SheetAction(Icons.Default.PhotoCamera, "Foto aufnehmen", onClick = onPhoto)
    SheetAction(Icons.Default.Videocam, "Video aufnehmen", onClick = onVideo)
    HorizontalDivider(color = AppDivider, modifier = Modifier.padding(vertical = 4.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onViewOnce(!viewOnce) }.padding(horizontal = 24.dp, vertical = 10.dp)
    ) {
        Icon(Icons.Default.Visibility, contentDescription = null, tint = if (viewOnce) AppAccent else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        Column(modifier = Modifier.weight(1f).padding(horizontal = 20.dp)) {
            Text("Nur einmal ansehbar", style = MaterialTheme.typography.bodyLarge)
            Text("Gilt für das nächste Foto oder Video", style = MaterialTheme.typography.bodyMedium, color = AppTextMuted)
        }
        Switch(
            checked = viewOnce,
            onCheckedChange = onViewOnce,
            colors = SwitchDefaults.colors(checkedTrackColor = AppAccentFill, checkedThumbColor = AppOnAccent)
        )
    }
}
