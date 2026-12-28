package de.devteck.aeroxchat.ui.contacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.ui.chat.ChatDates
import de.devteck.aeroxchat.ui.chat.ChatSearch
import de.devteck.aeroxchat.ui.components.AppAvatar
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppTextMuted

/** Überschrift über den Nachrichten-Treffern in der Chatliste. */
@Composable
fun MessageSearchHeader(count: Int) {
    ListHeader(if (count == 1) "1 Nachricht" else "$count Nachrichten")
}

/** Ein Nachrichten-Treffer: Kontaktname, Zeit und Ausschnitt mit markiertem Suchbegriff. */
@Composable
fun MessageSearchRow(hit: ChatSearch.GlobalHit, contactName: String, avatarPath: String?, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        AppAvatar(name = contactName, avatarPath = avatarPath, size = 44.dp, colorKey = hit.contactId)
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f).padding(start = 14.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = contactName,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = ChatDates.inList(hit.timestamp, System.currentTimeMillis()),
                    fontSize = 12.sp,
                    color = AppTextMuted,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            val shown = (if (hit.isFromMe) "Du: " else "") + hit.snippet
            val shift = if (hit.isFromMe) 4 else 0
            Text(
                text = buildAnnotatedString {
                    append(shown)
                    val s = (hit.highlight.first + shift).coerceIn(0, shown.length)
                    val e = (hit.highlight.last + 1 + shift).coerceIn(s, shown.length)
                    addStyle(SpanStyle(color = AppAccent, fontWeight = FontWeight.Bold), s, e)
                },
                fontSize = 14.sp,
                lineHeight = 19.sp,
                color = AppTextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
