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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.ui.chat.ChatSearch
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.util.LocalStorageManager

/** Überschrift über den Nachrichten-Treffern in der Chatliste. */
@Composable
fun MessageSearchHeader(count: Int) {
    Text(
        text = "NACHRICHTEN · $count",
        fontSize = 11.sp,
        color = AppTextMuted,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp)
    )
}

/** Ein Nachrichten-Treffer: Kontaktname, Zeit und Ausschnitt mit markiertem Suchbegriff. */
@Composable
fun MessageSearchRow(hit: ChatSearch.GlobalHit, contactName: String, onClick: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = contactName,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = LocalStorageManager.formatTimestamp(hit.timestamp),
                fontSize = 11.sp,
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
            fontSize = 13.sp,
            color = AppTextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
