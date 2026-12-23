package de.devteck.aeroxchat.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppTextMuted

/** Suchleiste unter der Kopfzeile des Chats: Eingabe, Trefferzähler, Pfeile zum Springen, Schließen. */
@Composable
fun ChatSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    /** 1-basierte Nummer des aktuellen Treffers, 0 wenn es keinen gibt. */
    position: Int,
    total: Int,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    onClose: () -> Unit
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(color = AppSurface, border = androidx.compose.foundation.BorderStroke(1.dp, AppBorder), modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Im Chat suchen", color = AppTextMuted) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onOlder() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = AppSurface,
                    unfocusedContainerColor = AppSurface,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent
                ),
                modifier = Modifier.weight(1f).focusRequester(focus)
            )
            Text(
                text = when {
                    query.isBlank() -> ""
                    total == 0 -> "Keine Treffer"
                    else -> "$position von $total"
                },
                fontSize = 12.sp,
                color = if (total == 0 && query.isNotBlank()) AppTextMuted else AppAccent,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            IconButton(onClick = onOlder, enabled = total > 1, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Älterer Treffer", tint = AppTextMuted)
            }
            IconButton(onClick = onNewer, enabled = total > 1, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Neuerer Treffer", tint = AppTextMuted)
            }
            IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Suche schließen", tint = AppTextMuted)
            }
        }
    }
}
