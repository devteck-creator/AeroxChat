package de.devteck.aeroxchat.ui.lock

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import de.devteck.aeroxchat.crypto.Vault
import de.devteck.aeroxchat.crypto.VaultKeys
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.LocalStorageManager

/** Sperrbildschirm des starken Schutzes: fragt die Handy-Sperre ab, bevor Chats gelesen werden können. */
@Composable
fun VaultLockScreen(onChanged: () -> Unit) {
    val context = LocalContext.current
    var keyLost by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }

    fun ask() {
        if (asking || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        asking = true
        failed = false
        VaultKeys.unlock(context) { result ->
            asking = false
            keyLost = result == VaultKeys.Result.KEY_LOST
            failed = result == VaultKeys.Result.FAILED
            if (result == VaultKeys.Result.OK) onChanged()
        }
    }

    // Erst fragen, wenn die App sichtbar ist: Gesperrt wird oft im Hintergrund, dort verfällt die Abfrage.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) { lifecycleOwner.withResumed { ask() } }

    Surface(color = AppBackground, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = AppAccent, modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(20.dp))
            Text("Chats sind verschlossen", style = MaterialTheme.typography.titleLarge, color = AppOnBackground, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(
                text = when {
                    keyLost -> "Der Schlüssel ist nicht mehr vorhanden, meist weil die Displaysperre des Handys entfernt wurde. Die bisherigen Chats und Medien lassen sich nicht mehr lesen."
                    failed -> "Entsperren ist fehlgeschlagen. Bitte versuche es noch einmal."
                    else -> "Entsperre mit Fingerabdruck oder dem Code deines Handys."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = AppTextMuted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { if (keyLost) confirmDiscard = true else ask() },
                colors = ButtonDefaults.buttonColors(containerColor = if (keyLost) AppError else AppAccentFill)
            ) {
                Text(
                    if (keyLost) "Chats löschen und weiter" else "Entsperren",
                    color = if (keyLost) AppOnError else AppOnAccent,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            containerColor = AppSurface,
            title = { Text("Chats wirklich löschen?", color = AppError) },
            text = { Text("Alle Chats und Medien auf diesem Handy werden gelöscht und der starke Schutz ausgeschaltet. Kontakte und deine Aerox-ID bleiben.", color = AppTextMuted) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    Vault.discard(context.applicationContext.filesDir)
                    VaultKeys.deleteKey()
                    LocalStorageManager.invalidateCache()
                    onChanged()
                }) { Text("Löschen", color = AppError) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }
}
