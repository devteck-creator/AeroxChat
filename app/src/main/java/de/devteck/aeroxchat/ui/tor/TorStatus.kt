package de.devteck.aeroxchat.ui.tor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.devteck.aeroxchat.tor.Tor
import de.devteck.aeroxchat.tor.TorProgress
import de.devteck.aeroxchat.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Liest den Stand nur, solange der Bildschirm sichtbar ist. */
@Composable
private fun rememberTorProgress(): TorProgress? {
    var progress by remember { mutableStateOf<TorProgress?>(null) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                progress = withContext(Dispatchers.IO) { Tor.progress() }
                delay(500)
            }
        }
    }
    return progress
}

@Composable
private fun Bar(p: TorProgress, modifier: Modifier = Modifier) {
    if (p.phase == TorProgress.Phase.STARTING) LinearProgressIndicator(progress = { p.percent / 100f }, modifier = modifier.fillMaxWidth(), color = AppAccent, trackColor = AppSurfaceVariant)
    else LinearProgressIndicator(modifier = modifier.fillMaxWidth(), color = AppAccent, trackColor = AppSurfaceVariant)
}

/** Unter den Tor-Schaltern: was Tor gerade tut und seit wann. */
@Composable
fun TorStatusRow() {
    val p = rememberTorProgress() ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(p.title(), style = MaterialTheme.typography.titleSmall, color = if (p.phase == TorProgress.Phase.READY) AppAccent else MaterialTheme.colorScheme.onSurface)
        Text(p.detail(), style = MaterialTheme.typography.bodyMedium, color = AppTextMuted)
        if (p.waiting) Bar(p, Modifier.padding(top = 8.dp))
    }
}

/** Über den Chats, solange der Empfang über Tor noch nicht steht. Kurze Unterbrechungen bleiben unerwähnt. */
@Composable
fun TorStrip() {
    val p = rememberTorProgress() ?: return
    AnimatedVisibility(visible = p.receiving && p.phase != TorProgress.Phase.READY && (!p.waiting || p.seconds >= 2)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.title(), style = MaterialTheme.typography.bodyMedium, color = AppTextMuted, modifier = Modifier.weight(1f))
                if (p.waiting) Text(TorProgress.time(p.seconds), style = MaterialTheme.typography.labelMedium, color = AppAccent)
            }
            if (p.waiting) Bar(p, Modifier.padding(top = 6.dp))
        }
    }
}
