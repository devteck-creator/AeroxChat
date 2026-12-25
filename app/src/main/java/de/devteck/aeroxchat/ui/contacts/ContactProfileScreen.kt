package de.devteck.aeroxchat.ui.contacts

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Key
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.ui.theme.AppOnAccent
import de.devteck.aeroxchat.ui.theme.AppBackground
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSuccess
import de.devteck.aeroxchat.ui.theme.AppSuccessContainer
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.util.LocalStorageManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen profile of a contact, opened by tapping the name in the chat header.
 *
 * All destructive actions are only reported via callbacks; the caller decides what to do
 * (clear chat locally / for both sides, delete contact ...).
 */
@Composable
fun ContactProfileScreen(
    contact: Contact,
    onDismiss: () -> Unit,
    onWriteMessage: () -> Unit,
    onClearChat: (forBoth: Boolean) -> Unit,
    onDeleteContact: () -> Unit,
    onSetDisappear: (Long) -> Unit = {}
) {
    val context = LocalContext.current
    BackHandler(onBack = onDismiss)

    // Re-read persisted state, so pin/note changes show up immediately.
    var refreshKey by remember { mutableStateOf(0) }
    val live = remember(refreshKey, contact.trivorId) {
        LocalStorageManager.getContacts(context).find { it.trivorId == contact.trivorId } ?: contact
    }
    val messageStats = remember(refreshKey, contact.trivorId) {
        val msgs = LocalStorageManager.getChatMessages(context, contact.trivorId)
            .filter { it.timestamp > 1000L && !it.text.startsWith("[TRIVOR_") && !it.isDeleted }
        Triple(
            msgs.size,
            msgs.count { (it.msgType == "image" || it.msgType == "video") && !it.viewOnce },
            msgs.count { it.msgType == "audio" }
        ) to msgs.minOfOrNull { it.timestamp }
    }

    var showNoteDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showDisappearDialog by remember { mutableStateOf(false) }
    var showSafetyDialog by remember { mutableStateOf(false) }
    var showSafetyScanner by remember { mutableStateOf(false) }
    var scanResult by remember { mutableStateOf<de.devteck.aeroxchat.crypto.SafetyNumber.QrResult?>(null) }
    val safetyNumber = remember(refreshKey, live.publicKeyBase64, contact.trivorId) {
        try {
            val me = de.devteck.aeroxchat.crypto.CryptoManager.getOrCreateKeyPair(context).public
            de.devteck.aeroxchat.crypto.SafetyNumber.compute(
                de.devteck.aeroxchat.crypto.CryptoManager.generateTrivorId(me), me.encoded,
                contact.trivorId,
                if (live.publicKeyBase64.isBlank()) ByteArray(0) else java.util.Base64.getDecoder().decode(live.publicKeyBase64)
            )
        } catch (_: Exception) { null }
    }
    val numberVerified = safetyNumber != null && live.verifiedSafetyNumber == safetyNumber
    var showDeleteDialog by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(
            color = AppBackground,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(56.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Zurück",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "Kontaktinfo",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .navigationBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(modifier = Modifier.height(8.dp))

                    // Avatar
                    val avatarBitmap = remember(live.avatarPath, live.avatarPath?.let { File(it).lastModified() }) {
                        live.avatarPath?.let { path ->
                            try { de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(path) } catch (_: Exception) { null }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(112.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppSurfaceVariant)
                            .border(BorderStroke(2.dp, AppAccent), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatarBitmap != null) {
                            Image(
                                bitmap = avatarBitmap.asImageBitmap(),
                                contentDescription = "Profilbild",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                text = live.name.take(1).uppercase(),
                                color = AppAccent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 44.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = live.name,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val stateColor = when {
                        !live.isVerified -> MaterialTheme.colorScheme.error
                        numberVerified -> AppSuccess
                        else -> de.devteck.aeroxchat.ui.theme.AppWarning
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (live.isVerified && numberVerified) Icons.Default.VerifiedUser else Icons.Default.Lock,
                            contentDescription = null,
                            tint = stateColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = when {
                                !live.isVerified -> "Konto nicht mehr verfügbar"
                                numberVerified -> "Verschlüsselt und geprüft"
                                else -> "Verschlüsselt, noch nicht geprüft"
                            },
                            fontSize = 12.sp,
                            color = stateColor,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Quick actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickAction(
                            icon = Icons.AutoMirrored.Filled.Chat,
                            label = "Nachricht",
                            modifier = Modifier.weight(1f),
                            onClick = onWriteMessage
                        )
                        QuickAction(
                            icon = Icons.Default.PushPin,
                            label = if (live.isPinned) "Loslösen" else "Anpinnen",
                            modifier = Modifier.weight(1f),
                            highlighted = live.isPinned,
                            onClick = {
                                val ok = LocalStorageManager.togglePinContact(context, live.trivorId)
                                if (!ok) {
                                    Toast.makeText(context, "Maximal 3 Kontakte können angepinnt werden.", Toast.LENGTH_LONG).show()
                                } else {
                                    refreshKey++
                                }
                            }
                        )
                        QuickAction(
                            icon = Icons.Default.ContentCopy,
                            label = "ID kopieren",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Aerox ID", de.devteck.aeroxchat.crypto.AeroxId.shown(live)))
                                Toast.makeText(context, "Aerox-ID kopiert", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Info card
                    ProfileCard {
                        Text("Aerox-ID", fontSize = 12.sp, color = AppTextMuted)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = de.devteck.aeroxchat.crypto.AeroxId.twoLines(de.devteck.aeroxchat.crypto.AeroxId.shown(live)),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = AppAccent
                        )
                        HorizontalDivider(color = AppBorder, modifier = Modifier.padding(vertical = 12.dp))

                        val (counts, firstTs) = messageStats
                        val (total, media, voice) = counts
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            StatItem(total.toString(), "Nachrichten")
                            StatItem(media.toString(), "Medien")
                            StatItem(voice.toString(), "Sprachnachr.")
                        }
                        if (firstTs != null) {
                            HorizontalDivider(color = AppBorder, modifier = Modifier.padding(vertical = 12.dp))
                            Text("Erste Nachricht", fontSize = 12.sp, color = AppTextMuted)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.getDefault()).format(Date(firstTs)),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Private note
                    ProfileCard(modifier = Modifier.clickable { showNoteDialog = true }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Private Notiz", fontSize = 12.sp, color = AppTextMuted)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = live.note.ifBlank { "Notiz hinzufügen…" },
                                    fontSize = 14.sp,
                                    color = if (live.note.isBlank()) AppTextMuted else MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Notiz bearbeiten",
                                tint = AppAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    ProfileCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showSafetyDialog = true }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = null,
                                tint = if (numberVerified) AppSuccess else AppAccent,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Sicherheitsnummer", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    when {
                                        safetyNumber == null -> "Schlüssel noch nicht ausgetauscht"
                                        numberVerified -> "Geprüft"
                                        else -> "Noch nicht geprüft. Antippen zum Prüfen."
                                    },
                                    fontSize = 12.sp,
                                    color = if (numberVerified) AppSuccess else AppTextMuted
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    ProfileCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showDisappearDialog = true }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(imageVector = Icons.Default.Timer, contentDescription = null, tint = AppAccent, modifier = Modifier.size(24.dp))
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Selbstlöschende Nachrichten", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    if (live.disappearAfterMs > 0L) "Neue Nachrichten verschwinden nach ${de.devteck.aeroxchat.util.Disappearing.label(live.disappearAfterMs)}" else "Aus",
                                    fontSize = 12.sp,
                                    color = AppTextMuted
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Danger zone
                    ProfileCard {
                        DangerRow(
                            icon = Icons.Default.DeleteSweep,
                            title = "Chat leeren",
                            subtitle = "Alle Nachrichten und Medien dieses Chats löschen",
                            onClick = { showClearDialog = true }
                        )
                        HorizontalDivider(color = AppBorder, modifier = Modifier.padding(vertical = 8.dp))
                        DangerRow(
                            icon = Icons.Default.Delete,
                            title = "Kontakt löschen",
                            subtitle = "Kontakt samt komplettem Chatverlauf entfernen",
                            onClick = { showDeleteDialog = true }
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }

    if (showSafetyDialog) {
        AlertDialog(
            onDismissRequest = { showSafetyDialog = false },
            containerColor = AppSurface,
            title = { Text("Sicherheitsnummer", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    if (safetyNumber == null) {
                        Text(
                            "Die Schlüssel von ${live.name} sind noch nicht ausgetauscht. Schreibt euch eine Nachricht, danach erscheint die Nummer.",
                            color = AppTextMuted, fontSize = 13.sp
                        )
                    } else {
                        Text(
                            "Vergleiche diese Nummer mit ${live.name}, am besten persönlich oder per Anruf. Sie muss auf beiden Handys genau gleich sein. Dann hat sich niemand dazwischengeschaltet.",
                            color = AppTextMuted, fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        safetyNumber.split(" ").chunked(3).forEach { row ->
                            Text(
                                row.joinToString("   "),
                                fontFamily = de.devteck.aeroxchat.ui.theme.Mono,
                                fontSize = 17.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        val qrBmp = remember(safetyNumber) {
                            de.devteck.aeroxchat.util.QrCodeGenerator.generateQrCode(
                                de.devteck.aeroxchat.crypto.SafetyNumber.qrPayload(safetyNumber),
                                sizePx = 480,
                                foregroundColor = android.graphics.Color.BLACK,
                                backgroundColor = android.graphics.Color.WHITE
                            )
                        }
                        qrBmp?.let {
                            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Image(
                                    bitmap = it.asImageBitmap(),
                                    contentDescription = "QR-Code der Sicherheitsnummer",
                                    modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp))
                                )
                            }
                            Text(
                                "Lass ${live.name} diesen Code scannen, oder scanne den Code auf dem anderen Handy. Der QR-Code aus dem Profil geht auch.",
                                color = AppTextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
                            )
                            TextButton(onClick = { scanResult = null; showSafetyScanner = true }) {
                                Text("Code von ${live.name} scannen", color = AppAccent)
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            if (numberVerified) "Du hast diese Nummer als verglichen markiert. Ändert sich ein Schlüssel, wird die Markierung ungültig." else "Noch nicht als verglichen markiert.",
                            color = if (numberVerified) AppSuccess else AppTextMuted,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            confirmButton = {
                if (safetyNumber != null) {
                    TextButton(onClick = {
                        LocalStorageManager.setVerifiedSafetyNumber(context, contact.trivorId, if (numberVerified) "" else safetyNumber)
                        refreshKey++
                        showSafetyDialog = false
                    }) { Text(if (numberVerified) "Markierung entfernen" else "Stimmt überein", color = AppAccent) }
                }
            },
            dismissButton = { TextButton(onClick = { showSafetyDialog = false }) { Text("Schließen", color = AppTextMuted) } }
        )
    }


    if (showSafetyScanner && safetyNumber != null) {
        de.devteck.aeroxchat.util.QrCodeScannerDialog(
            onDismiss = { showSafetyScanner = false },
            title = "Sicherheitsnummer scannen",
            hint = "Scanne den QR-Code aus dem Fenster „Sicherheitsnummer“ oder aus dem Profil auf dem Handy von ${live.name}.",
            onRawText = { text ->
                showSafetyScanner = false
                val r = de.devteck.aeroxchat.crypto.ContactQr.compare(contact.trivorId, live.publicKeyBase64, text)
                    ?: de.devteck.aeroxchat.crypto.SafetyNumber.checkScanned(safetyNumber, text)
                scanResult = r
                if (r == de.devteck.aeroxchat.crypto.SafetyNumber.QrResult.MATCH) {
                    LocalStorageManager.setVerifiedSafetyNumber(context, contact.trivorId, safetyNumber)
                    refreshKey++
                }
            }
        )
    }

    scanResult?.let { r ->
        val ok = r == de.devteck.aeroxchat.crypto.SafetyNumber.QrResult.MATCH
        AlertDialog(
            onDismissRequest = { scanResult = null },
            containerColor = AppSurface,
            title = {
                Text(
                    when (r) {
                        de.devteck.aeroxchat.crypto.SafetyNumber.QrResult.MATCH -> "Stimmt überein"
                        de.devteck.aeroxchat.crypto.SafetyNumber.QrResult.MISMATCH -> "Stimmt NICHT überein"
                        else -> "Kein passender Code"
                    },
                    color = if (ok) AppSuccess else MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium
                )
            },
            text = {
                Text(
                    when (r) {
                        de.devteck.aeroxchat.crypto.SafetyNumber.QrResult.MATCH -> "Die Schlüssel sind gleich. Der Kontakt ist als geprüft markiert."
                        de.devteck.aeroxchat.crypto.SafetyNumber.QrResult.MISMATCH -> "Die Schlüssel sind verschieden. Möglich ist, dass sich jemand zwischen euch geschaltet hat, oder dass dies der Code eines anderen Kontakts ist. Prüft beide, dass ihr den richtigen Chat geöffnet habt, und sprecht die Nummer sonst über einen anderen Weg durch. Schickt bis dahin nichts Vertrauliches."
                        else -> "Das ist kein passender QR-Code. Scanne auf dem Handy deines Kontakts den Code aus dem Fenster „Sicherheitsnummer“ oder aus seinem Profil."
                    },
                    color = AppTextMuted, fontSize = 13.sp
                )
            },
            confirmButton = { TextButton(onClick = { scanResult = null }) { Text("OK", color = AppAccent) } }
        )
    }
    if (showDisappearDialog) {
        AlertDialog(
            onDismissRequest = { showDisappearDialog = false },
            containerColor = AppSurface,
            title = { Text("Selbstlöschende Nachrichten", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    Text(
                        "Neue Nachrichten werden gelöscht, sobald dein Kontakt sie gelesen hat (bei empfangenen: sobald du sie liest), nach der gewählten Zeit. Dafür sieht der Absender, dass gelesen wurde. Bereits gesendete Nachrichten bleiben. Ein manipuliertes Gerät kann die Löschung umgehen.",
                        color = AppTextMuted,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    de.devteck.aeroxchat.util.Disappearing.OPTIONS.forEach { ms ->
                        val selected = ms == live.disappearAfterMs
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    showDisappearDialog = false
                                    LocalStorageManager.setDisappearAfter(context, contact.trivorId, ms)
                                    onSetDisappear(ms)
                                    refreshKey++
                                }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.material3.RadioButton(selected = selected, onClick = null)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(de.devteck.aeroxchat.util.Disappearing.label(ms), color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showDisappearDialog = false }) { Text("Schließen", color = AppTextMuted) } }
        )
    }

    if (showNoteDialog) {
        var noteInput by remember { mutableStateOf(live.note) }
        AlertDialog(
            onDismissRequest = { showNoteDialog = false },
            containerColor = AppSurface,
            title = { Text("Private Notiz", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    placeholder = { Text("Notiz hinzufügen…", color = AppTextMuted) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = AppSurfaceVariant,
                        unfocusedContainerColor = AppSurfaceVariant,
                        focusedBorderColor = AppAccent,
                        unfocusedBorderColor = AppBorder,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        LocalStorageManager.updateContactNote(context, live.trivorId, noteInput)
                        showNoteDialog = false
                        refreshKey++
                        Toast.makeText(context, "Notiz gespeichert", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) { Text("Speichern", color = AppOnAccent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showNoteDialog = false }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = AppSurface,
            title = { Text("Chat leeren?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Der gesamte Chatverlauf mit ${live.name} wird gelöscht. Der Kontakt bleibt erhalten. Das kann nicht rückgängig gemacht werden.",
                        color = AppTextMuted,
                        fontSize = 14.sp
                    )
                    OutlinedButton(
                        onClick = { showClearDialog = false; onClearChat(false) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Nur bei mir löschen", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { showClearDialog = false; onClearChat(true) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Für beide löschen", fontWeight = FontWeight.Bold) }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = AppSurface,
            title = { Text("Kontakt löschen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Möchtest du '${live.name}' und den gesamten Chatverlauf wirklich löschen? Diese Aktion kann nicht rückgängig gemacht werden.",
                    color = AppTextMuted,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { showDeleteDialog = false; onDeleteContact() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Löschen", color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }
}

@Composable
private fun QuickAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (highlighted) AppAccentFill else AppSurface)
            .clickable(onClick = onClick)
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = AppAccent, modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.height(8.dp))
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProfileCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AppSurface)
            .padding(16.dp)
    ) {
        content()
    }
}

@Composable
private fun StatItem(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AppAccent)
        Text(label, fontSize = 11.sp, color = AppTextMuted)
    }
}

@Composable
private fun DangerRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
            Text(subtitle, fontSize = 12.sp, color = AppTextMuted)
        }
    }
}
