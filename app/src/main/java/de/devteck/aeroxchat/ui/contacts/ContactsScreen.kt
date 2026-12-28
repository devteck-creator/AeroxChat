@file:Suppress("UNUSED_IMPORT")

package de.devteck.aeroxchat.ui.contacts

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import de.devteck.aeroxchat.ui.components.AppAvatar
import de.devteck.aeroxchat.ui.components.ConfirmDialog
import de.devteck.aeroxchat.ui.components.EmptyState
import de.devteck.aeroxchat.ui.components.PrimaryButton
import de.devteck.aeroxchat.ui.theme.AppOnAccent
import de.devteck.aeroxchat.ui.theme.AppAccentContainer
import de.devteck.aeroxchat.ui.theme.AppError
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.scale
import androidx.lifecycle.viewmodel.compose.viewModel
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSuccess
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.util.LocalStorageManager
import de.devteck.aeroxchat.util.QrCodeScannerDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

fun getAvatarBase64(uriString: String?): String {
    if (uriString.isNullOrBlank()) return ""
    try {
        val file = java.io.File(uriString)
        if (file.exists()) {
            val bitmap = de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(file.absolutePath) ?: return ""
            val scaled = bitmap.scale(256, 256)
            val stream = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, stream)
            val bytes = stream.toByteArray()
            if (bytes.isNotEmpty()) {
                return java.util.Base64.getEncoder().encodeToString(bytes).replace("\n", "").replace("\r", "")
            }
        }
    } catch (_: Exception) {}
    return ""
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    viewModel: OnboardingViewModel,
    onContactClick: (Contact) -> Unit = {},
    /** Treffer in einer Nachricht angetippt: Kontakt, Nachrichten-ID und Suchbegriff. */
    onMessageClick: (Contact, String, String) -> Unit = { _, _, _ -> },
    /** Von außen, damit die Liste nach einem Chat an derselben Stelle steht. */
    listState: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val networkClient = remember { SecureNetworkClient("https://trivor.devteck.de/api/v1") }

    var searchQuery by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var showScannerDialog by remember { mutableStateOf(false) }
    var addNotice by remember { mutableStateOf<Pair<String, String>?>(null) }
    var contactToDelete by remember { mutableStateOf<Contact?>(null) }
    var contactToManage by remember { mutableStateOf<Contact?>(null) }
    /** Annehmen würde einen vorhandenen Verlauf löschen: erst nachfragen. */
    var contactToRestart by remember { mutableStateOf<Contact?>(null) }
    /** Anfrage, die der Server sehen würde, mit Begründung: erst nachfragen. */
    var openRequest by remember { mutableStateOf<Pair<Contact, String>?>(null) }
    /** Eingefügte oder geteilte Einladung: erst bestätigen lassen. */
    var inviteToConfirm by remember { mutableStateOf<de.devteck.aeroxchat.crypto.ContactQr.Result.Full?>(null) }

    val contacts = remember { androidx.compose.runtime.mutableStateListOf<Contact>().also { it.addAll(LocalStorageManager.getContacts(context)) } }

    fun loadPreviews(list: List<Contact>): Map<String, de.devteck.aeroxchat.ui.chat.ChatPreview> = list.filter { !it.isPending }.mapNotNull { c ->
        de.devteck.aeroxchat.ui.chat.ChatPreview.of(LocalStorageManager.getChatMessages(context, c.trivorId))?.let { c.trivorId to it }
    }.toMap()
    var previews by remember { mutableStateOf(loadPreviews(contacts)) }

    LaunchedEffect(Unit) {
        LocalStorageManager.changes.collect {
            val (fresh, latest) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalStorageManager.getContacts(context).let { it to loadPreviews(it) }
            }
            if (latest != previews) previews = latest
            if (fresh != contacts.toList()) {
                // Wer ganz oben steht, bleibt oben. Sonst rutschen neue Anfragen und nach vorn gerückte Chats unbemerkt über den Rand.
                if (listState.firstVisibleItemIndex == 0 && !listState.isScrollInProgress) listState.requestScrollToItem(0)
                contacts.clear()
                contacts.addAll(fresh)
            }
        }
    }

    val filteredContacts = contacts.filter {
        it.name.contains(searchQuery, ignoreCase = true) ||
                de.devteck.aeroxchat.crypto.AeroxId.shown(it).contains(searchQuery.trim(), ignoreCase = true)
    }

    // Suche in den Nachrichten aller Chats (nur lokal, im Arbeitsspeicher, ab 2 Zeichen)
    var messageHits by remember { mutableStateOf<List<de.devteck.aeroxchat.ui.chat.ChatSearch.GlobalHit>>(emptyList()) }
    var searchTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(Unit) { LocalStorageManager.changes.collect { searchTick++ } }
    LaunchedEffect(searchQuery, searchTick, contacts.size) {
        if (searchQuery.trim().length < 2) {
            messageHits = emptyList()
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(200)
        val snapshot = contacts.toList()
        messageHits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            de.devteck.aeroxchat.ui.chat.ChatSearch.searchAll(
                snapshot.associate { it.trivorId to LocalStorageManager.getChatMessages(context, it.trivorId) },
                searchQuery
            )
        }
    }

    fun acceptContact(contact: Contact) {
        coroutineScope.launch {
            val ok = de.devteck.aeroxchat.util.Intros.accept(context, networkClient, uiState.trivorId, contact.trivorId)
            Toast.makeText(context, if (ok) "Kontaktanfrage bestätigt!" else "Anfrage ungültig. Bitte deinen Kontakt, neu anzufragen.", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp)) {
                Text(
                    text = "Chats",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 10.dp)
                )
                SearchField(value = searchQuery, onChange = { searchQuery = it }, modifier = Modifier.padding(bottom = 8.dp))
            }
        },
        floatingActionButton = {
            // Beim Scrollen nach unten schrumpft der Knopf, damit er keine Zeile verdeckt.
            val atTop by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex == 0 } }
            ExtendedFloatingActionButton(
                onClick = { showAddDialog = true },
                expanded = atTop,
                containerColor = AppAccentFill,
                contentColor = AppOnAccent,
                shape = RoundedCornerShape(18.dp),
                icon = { Icon(imageVector = Icons.Default.PersonAdd, contentDescription = "Kontakt hinzufügen") },
                text = { Text("Kontakt", style = MaterialTheme.typography.labelLarge) }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            de.devteck.aeroxchat.ui.tor.TorStrip()
            if (filteredContacts.isEmpty() && messageHits.isEmpty()) {
                if (contacts.isEmpty()) {
                    EmptyState(
                        icon = Icons.Default.Lock,
                        tag = "CHATS / 00",
                        title = "Noch keine Chats",
                        message = "Füge einen Kontakt per QR-Code, Einladung oder Aerox-ID hinzu, um sicher zu schreiben.",
                        action = { PrimaryButton(text = "Kontakt hinzufügen", onClick = { showAddDialog = true }, modifier = Modifier.fillMaxWidth(0.7f)) }
                    )
                } else {
                    EmptyState(
                        icon = Icons.Default.Search,
                        tag = "SUCHE / 00",
                        title = "Nichts gefunden",
                        message = "Für „$searchQuery“ gibt es keinen passenden Kontakt."
                    )
                }
            } else {
                // Anfragen, auf die du antworten sollst, stehen immer oben.
                val asking = filteredContacts.filter { it.restartAsked || (it.isPending && !it.lastMessage.startsWith("Warte")) }
                val chats = filteredContacts - asking.toSet()
                fun androidx.compose.foundation.lazy.LazyListScope.rows(list: List<Contact>) = items(list, key = { it.id }) { contact ->
                    ContactItem(
                        modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                        contact = contact,
                        preview = previews[contact.trivorId],
                        divider = contact != list.last(),
                        checked = remember(contact.verifiedSafetyNumber, contact.publicKeyBase64, uiState.trivorId, uiState.publicKeyBase64) {
                            de.devteck.aeroxchat.crypto.SafetyNumber.isChecked(uiState.trivorId, uiState.publicKeyBase64, contact)
                        },
                        onClick = { onContactClick(contact) },
                        onLongClick = { contactToManage = contact },
                        onConfirm = {
                            // Ein früherer Verlauf wird erst nach Rückfrage gelöscht.
                            if (contact.restartAsked || de.devteck.aeroxchat.util.Intros.hasHistory(context, contact.trivorId)) contactToRestart = contact
                            else acceptContact(contact)
                        },
                        onReject = {
                            coroutineScope.launch {
                                de.devteck.aeroxchat.util.Intros.reject(context, networkClient, uiState.trivorId, contact.trivorId)
                                Toast.makeText(context, "Anfrage abgelehnt.", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onCancel = {
                            coroutineScope.launch {
                                de.devteck.aeroxchat.util.Intros.cancel(context, networkClient, uiState.trivorId, contact.trivorId)
                                Toast.makeText(context, "Anfrage abgebrochen.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
                LazyColumn(
                    state = listState,
                    // Unten bleibt Platz, damit der Knopf die letzte Zeile nicht verdeckt.
                    contentPadding = PaddingValues(bottom = 88.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (asking.isNotEmpty()) {
                        item(key = "asking_header") { ListHeader(if (asking.size == 1) "Kontaktanfrage" else "Kontaktanfragen (${asking.size})") }
                        rows(asking)
                        if (chats.isNotEmpty()) item(key = "chats_header") { ListHeader("Chats") }
                    }
                    rows(chats)
                    if (messageHits.isNotEmpty()) {
                        item(key = "msg_header") { MessageSearchHeader(messageHits.size) }
                        items(messageHits, key = { "hit_" + it.contactId + "_" + it.messageId }) { hit ->
                            val owner = contacts.firstOrNull { it.trivorId == hit.contactId }
                            MessageSearchRow(
                                hit = hit,
                                contactName = owner?.name ?: hit.contactId,
                                avatarPath = owner?.avatarPath,
                                onClick = { owner?.let { onMessageClick(it, hit.messageId, searchQuery.trim()) } }
                            )
                        }
                    }
                }
            }
        }
    }

    /** Eingetippter oder gescannter Kontakt. Als geprüft gilt er nur mit Schlüssel aus einem direkt gescannten Code. */
    fun addContact(id: String, name: String, keyB64: String, fromCamera: Boolean, invite: String = "", fullId: String = "") {
        val existing = LocalStorageManager.getContacts(context).firstOrNull { it.trivorId.equals(id, ignoreCase = true) }
        val number = if (keyB64.isNotBlank() && fromCamera) {
            de.devteck.aeroxchat.crypto.SafetyNumber.computeB64(uiState.trivorId, uiState.publicKeyBase64, id, keyB64).orEmpty()
        } else ""
        val hint = when {
            number.isNotBlank() -> "Du hast den Schlüssel direkt vom Handy deines Kontakts gescannt. Der Kontakt ist geprüft."
            keyB64.isNotBlank() -> "Der Kontakt ist noch nicht geprüft. Vergleicht die Sicherheitsnummer oder scannt euch direkt vom Handy, bevor ihr Vertrauliches schreibt."
            else -> "Dieser Kontakt ist noch nicht geprüft. Scannt bei Gelegenheit gegenseitig eure QR-Codes, damit sich niemand dazwischenschalten kann."
        }
        when (val plan = de.devteck.aeroxchat.util.AddContact.plan(existing, uiState.trivorId, id, name, keyB64, number, System.currentTimeMillis(), fullId)) {
            de.devteck.aeroxchat.util.AddContact.Plan.OwnId ->
                addNotice = "Das bist du selbst" to "Das ist deine eigene Aerox-ID."
            de.devteck.aeroxchat.util.AddContact.Plan.ShortId ->
                addNotice = "Die kurze Aerox-ID reicht nicht" to "Mit viel Rechenleistung lässt sie sich nachahmen, deshalb nimmt die App sie nicht mehr an. Scanne den QR-Code deines Kontakts, füge seine Einladung ein oder gib die lange ID mit acht Vierergruppen aus seinem Profil ein. Es wurde nichts gesendet."
            de.devteck.aeroxchat.util.AddContact.Plan.KeyConflict ->
                addNotice = "Schlüssel stimmt NICHT überein" to "Für diesen Kontakt ist ein anderer Schlüssel gespeichert als im QR-Code, in der Einladung oder passend zur eingegebenen langen Aerox-ID. Möglich ist, dass sich jemand zwischen euch geschaltet hat. Es wurde nichts geändert. Schickt euch nichts Vertrauliches, bis ihr das persönlich geklärt habt."
            is de.devteck.aeroxchat.util.AddContact.Plan.Known -> {
                LocalStorageManager.addContact(context, plan.contact)
                addNotice = when {
                    plan.incoming -> "Anfrage wartet schon" to "${plan.contact.name} hat dir bereits eine Anfrage geschickt. Nimm sie in der Liste an. $hint"
                    number.isNotBlank() -> "Kontakt geprüft" to hint
                    else -> "Schon in deiner Liste" to "${plan.contact.name} ist bereits dein Kontakt."
                }
            }
            is de.devteck.aeroxchat.util.AddContact.Plan.Request -> {
                if (de.devteck.aeroxchat.util.Intros.canUse(invite)) coroutineScope.launch {
                    val sending = async { de.devteck.aeroxchat.util.Intros.request(context, networkClient, uiState.trivorId, plan.contact, invite) }
                    val quick = kotlinx.coroutines.withTimeoutOrNull(4_000L) { sending.await() }
                    // Über Tor kann es dauern: Bescheid geben, danach nur noch melden, wenn die Einladung nicht mehr gilt.
                    if (quick == null) addNotice = "Anfrage unterwegs" to "Die Verbindung über Tor braucht noch etwas. Die App sendet die Anfrage automatisch. $hint"
                    when (quick ?: sending.await().takeIf { it == de.devteck.aeroxchat.util.Intros.Sent.CODE_INVALID }) {
                        null -> {}
                        de.devteck.aeroxchat.util.Intros.Sent.OK -> addNotice = "Anfrage gesendet" to "Der Server kann nicht lesen, von wem sie kommt. $hint"
                        de.devteck.aeroxchat.util.Intros.Sent.LATER -> addNotice = "Anfrage gespeichert" to "Gerade gibt es keine Verbindung. Die App sendet sie automatisch. $hint"
                        de.devteck.aeroxchat.util.Intros.Sent.CODE_INVALID -> openRequest = plan.contact to "Dieser QR-Code oder diese Einladung gilt nicht mehr. Lass dir am besten den aktuellen QR-Code zeigen oder eine neue Einladung schicken."
                    }
                } else openRequest = plan.contact to
                    if (keyB64.isBlank()) "Bei einer eingetippten Aerox-ID oder einem sehr alten Code fehlt die Einladung. Scannst du den QR-Code deines Kontakts oder fügst du seine geteilte Einladung ein, bleibt die Anfrage verborgen."
                    else "Dieser QR-Code oder diese Einladung ist abgelaufen oder stammt von einer älteren App-Version. Mit einem aktuellen QR-Code oder einer neuen Einladung bleibt die Anfrage verborgen."
            }
        }
        contacts.clear()
        contacts.addAll(LocalStorageManager.getContacts(context))
    }

    /** Eingefügter, geteilter oder eingetippter Text. Gesendet wird nichts, bevor der Nutzer zustimmt. */
    fun importText(text: String) {
        when (val found = de.devteck.aeroxchat.crypto.InviteText.read(text)) {
            is de.devteck.aeroxchat.crypto.InviteText.Result.Found -> when (val c = found.contact) {
                is de.devteck.aeroxchat.crypto.ContactQr.Result.Full -> inviteToConfirm = c
                // Ohne Einladung: addContact fragt selbst, bevor etwas offen hinausgeht.
                is de.devteck.aeroxchat.crypto.ContactQr.Result.IdOnly -> addContact(c.id, "", "", false, fullId = c.fullId)
                else -> addNotice = "Einladung nicht vertrauenswürdig" to "Der Schlüssel gehört nicht zu der Aerox-ID. Der Kontakt wurde nicht hinzugefügt."
            }
            de.devteck.aeroxchat.crypto.InviteText.Result.Damaged ->
                addNotice = "Einladung unvollständig" to "Ein Teil der Einladung fehlt oder wurde verändert. Kopiere die ganze Nachricht noch einmal oder lass dir eine neue schicken. Es wurde nichts gesendet."
            de.devteck.aeroxchat.crypto.InviteText.Result.BadId ->
                addNotice = "Aerox-ID stimmt nicht" to BAD_ID
            de.devteck.aeroxchat.crypto.InviteText.Result.None ->
                addNotice = "Keine Einladung gefunden" to "In dem Text steht weder eine Einladung noch eine gültige Aerox-ID. Sie beginnt mit AER und hat acht Vierergruppen. Es wurde nichts gesendet."
        }
    }

    val sharedInvite by de.devteck.aeroxchat.SharedInvite.state.collectAsState()
    LaunchedEffect(sharedInvite) {
        if (sharedInvite != null) de.devteck.aeroxchat.SharedInvite.take()?.let {
            showAddDialog = false
            showScannerDialog = false
            importText(it)
        }
    }

    inviteToConfirm?.let { c ->
        AlertDialog(
            onDismissRequest = { inviteToConfirm = null },
            containerColor = AppSurface,
            title = { Text("Kontakt hinzufügen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
            text = {
                Text(
                    "Die Einladung gehört zu\n${de.devteck.aeroxchat.crypto.AeroxId.twoLines(de.devteck.aeroxchat.crypto.AeroxId.full(c.keyB64))}\n\nNur hinzufügen, wenn du sie von deinem Kontakt selbst bekommen hast. " +
                        "Er gilt erst als geprüft, wenn ihr die Sicherheitsnummer vergleicht oder euch direkt scannt.",
                    color = AppTextMuted, fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { inviteToConfirm = null; addContact(c.id, c.name, c.keyB64, false, c.invite) }) { Text("Hinzufügen", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = { inviteToConfirm = null }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }

    addNotice?.let { (title, text) ->
        AlertDialog(
            onDismissRequest = { addNotice = null },
            containerColor = AppSurface,
            title = { Text(title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
            text = { Text(text, color = AppTextMuted, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { addNotice = null }) { Text("OK", color = AppAccent) } }
        )
    }

    openRequest?.let { (contact, reason) ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = AppSurface,
            title = { Text("Anfrage offen senden?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
            text = { Text("$reason\n\nDu kannst die Anfrage auch offen senden. Dann sieht der Server, dass sie von dir an ${de.devteck.aeroxchat.crypto.AeroxId.shown(contact)} geht. Eure Nachrichten bleiben trotzdem Ende-zu-Ende-verschlüsselt.", color = AppTextMuted, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    openRequest = null
                    coroutineScope.launch {
                        de.devteck.aeroxchat.util.Intros.requestOpenly(context, networkClient, uiState.trivorId, contact)
                        addNotice = "Anfrage gesendet" to if (contact.verifiedSafetyNumber.isNotBlank()) "Du hast den Schlüssel direkt vom Handy deines Kontakts gescannt. Der Kontakt ist geprüft."
                            else "Dieser Kontakt ist noch nicht geprüft. Scannt bei Gelegenheit gegenseitig eure QR-Codes, damit sich niemand dazwischenschalten kann."
                    }
                }) { Text("Offen senden", color = AppAccent) }
            },
            dismissButton = {
                TextButton(onClick = {
                    openRequest = null
                    // Mit einem ungültigen Code wurde der Kontakt schon angelegt.
                    val saved = LocalStorageManager.getContacts(context).firstOrNull { it.trivorId == contact.trivorId }
                    if (saved?.isPending == true && saved.intro?.dead == true && saved.intro.peerRef == 0L) de.devteck.aeroxchat.util.Intros.endRequest(context, contact.trivorId)
                }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }

    contactToRestart?.let { contact ->
        AlertDialog(
            onDismissRequest = { contactToRestart = null },
            containerColor = AppSurface,
            title = { Text("Chat neu beginnen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
            text = {
                Text(
                    "${contact.name} hat dir eine neue Kontaktanfrage geschickt. Nimmst du sie an, wird euer bisheriger Verlauf auf diesem Handy mit allen Fotos und Videos gelöscht. " +
                        "Kommt dir die Anfrage seltsam vor, lehne sie ab. Dann bleibt der Verlauf erhalten.",
                    color = AppTextMuted, fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { contactToRestart = null; acceptContact(contact) }) { Text("Löschen und annehmen", color = AppError) }
            },
            dismissButton = { TextButton(onClick = { contactToRestart = null }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }

    if (showAddDialog) {
        AddContactDialog(
            onDismiss = { showAddDialog = false },
            onAddContact = { text ->
                showAddDialog = false
                importText(text)
            },
            onPaste = {
                showAddDialog = false
                importText(clipboardText(context))
            },
            onScanQr = {
                showAddDialog = false
                showScannerDialog = true
            }
        )
    }

    if (showScannerDialog) {
        QrCodeScannerDialog(
            onDismiss = { showScannerDialog = false },
            onQrScanned = { result, fromCamera ->
                showScannerDialog = false
                when (result) {
                    is de.devteck.aeroxchat.crypto.ContactQr.Result.Full -> addContact(result.id, result.name, result.keyB64, fromCamera, result.invite)
                    is de.devteck.aeroxchat.crypto.ContactQr.Result.IdOnly -> addContact(result.id, result.name, "", fromCamera, fullId = result.fullId)
                    de.devteck.aeroxchat.crypto.ContactQr.Result.KeyMismatch ->
                        addNotice = "QR-Code nicht vertrauenswürdig" to "Der Schlüssel in diesem Code gehört nicht zu der Aerox-ID. Der Kontakt wurde nicht hinzugefügt. Lass dir den Code direkt auf dem Handy deines Kontakts zeigen."
                    de.devteck.aeroxchat.crypto.ContactQr.Result.Invalid ->
                        addNotice = "Kein Kontakt-Code" to "Das ist kein QR-Code eines AeroxChat-Profils. Den richtigen Code findet dein Kontakt in seinem Profil."
                }
            }
        )
    }

    // Long-press Management Dialog (Pin / Unpin / Delete)
    contactToManage?.let { contact ->
        de.devteck.aeroxchat.ui.chat.ActionSheet(onDismiss = { contactToManage = null }) {
            de.devteck.aeroxchat.ui.chat.SheetTitle(contact.name)
            de.devteck.aeroxchat.ui.components.SheetAction(Icons.Default.PushPin, if (contact.isPinned) "Nicht mehr anpinnen" else "Oben anpinnen") {
                contactToManage = null
                if (!LocalStorageManager.togglePinContact(context, contact.trivorId)) {
                    Toast.makeText(context, "Maximal 3 Kontakte können angepinnt werden.", Toast.LENGTH_LONG).show()
                } else {
                    contacts.clear()
                    contacts.addAll(LocalStorageManager.getContacts(context))
                }
            }
            de.devteck.aeroxchat.ui.components.SheetAction(Icons.Default.Delete, "Kontakt löschen", tint = AppError) {
                contactToDelete = contact
                contactToManage = null
            }
        }
    }

    contactToDelete?.let { contact ->
        AlertDialog(
            onDismissRequest = { contactToDelete = null },
            containerColor = AppSurface,
            title = {
                Text("Kontakt löschen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Möchtest du '${contact.name}' und den gesamten Chatverlauf wirklich löschen? Diese Aktion kann nicht rückgängig gemacht werden.",
                    color = AppTextMuted,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targetId = contact.trivorId
                        contactToDelete = null
                        coroutineScope.launch {
                            if (contact.isPending) {
                                // Noch kein Kontakt: Statt „entfernt“ geht Ablehnung oder Abbruch hinaus.
                                if (contact.lastMessage.startsWith("Warte")) de.devteck.aeroxchat.util.Intros.cancel(context, networkClient, uiState.trivorId, targetId)
                                else de.devteck.aeroxchat.util.Intros.reject(context, networkClient, uiState.trivorId, targetId)
                                LocalStorageManager.deleteContact(context, targetId)
                                Toast.makeText(context, "Kontakt gelöscht.", Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            val deleteEnvelope = EncryptedMessageEnvelope(
                                messageId = System.currentTimeMillis().toString(),
                                senderId = uiState.trivorId,
                                recipientId = targetId,
                                encryptedPayloadBase64 = java.util.Base64.getEncoder().encodeToString("[TRIVOR_CONTACT_DELETED]".toByteArray()),
                                ivBase64 = "MOCK_IV",
                                signatureBase64 = "MOCK_SIGNATURE"
                            )
                            de.devteck.aeroxchat.util.Outbox.send(context, networkClient, deleteEnvelope)
                            // Erst nach dem Verschlüsseln und Senden löschen, sonst fehlen die Schlüssel des Kontakts.
                            LocalStorageManager.deleteContact(context, targetId)
                            contacts.clear()
                            contacts.addAll(LocalStorageManager.getContacts(context))
                            Toast.makeText(context, "Kontakt gelöscht.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Löschen", color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { contactToDelete = null }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
        )
    }
}

/** Nur Text, keine Adressen auflösen: Dahinter könnten Dateien anderer Apps liegen. */
private fun clipboardText(context: android.content.Context): String = try {
    (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
        .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
} catch (_: Exception) {
    ""
}

/** Zeigt eine Aerox-ID in Großbuchstaben. Lange Texte sind eine Einladung oder ein QR-Inhalt, dort zählt die Schreibweise. */
private val ShowUppercase = androidx.compose.ui.text.input.VisualTransformation { text ->
    val shown = if (text.length <= 48) String(CharArray(text.length) { text[it].uppercaseChar() }) else text.text
    androidx.compose.ui.text.input.TransformedText(androidx.compose.ui.text.AnnotatedString(shown), androidx.compose.ui.text.input.OffsetMapping.Identity)
}

private const val BAD_ID = "Diese Aerox-ID ist unvollständig oder enthält einen Tippfehler. Vergleiche alle acht Vierergruppen."

@Composable
fun AddContactDialog(
    onDismiss: () -> Unit,
    onAddContact: (String) -> Unit,
    onPaste: () -> Unit,
    onScanQr: () -> Unit
) {
    var trivorId by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppSurface,
        title = {
            Text(text = "Kontakt hinzufügen", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Scanne den QR-Code deines Kontakts, füge seine Einladung ein oder gib seine Aerox ID ein.",
                    fontSize = 13.sp,
                    color = AppTextMuted
                )

                OutlinedTextField(
                    value = trivorId,
                    // Den Text selbst nicht umwandeln: Beim schnellen Tippen gingen dabei Zeichen verloren.
                    onValueChange = { trivorId = it; problem = null },
                    visualTransformation = ShowUppercase,
                    placeholder = { Text("Aerox ID (AER-…)", color = AppTextMuted) },
                    // Lange IDs brechen um, damit beim Vergleichen alles sichtbar ist.
                    maxLines = 3,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done
                    ),
                    isError = problem != null,
                    supportingText = problem?.let { { Text(it) } },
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

                Spacer(modifier = Modifier.height(4.dp))

                OutlinedButton(
                    onClick = onScanQr,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppAccent),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = "QR scannen",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("QR-Code scannen", fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = onPaste,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppAccent),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Einladung einfügen", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    // Beim Tippfehler offen bleiben, sonst müsste man alles neu eintippen.
                    when (de.devteck.aeroxchat.crypto.InviteText.read(trivorId)) {
                        de.devteck.aeroxchat.crypto.InviteText.Result.BadId -> problem = BAD_ID
                        de.devteck.aeroxchat.crypto.InviteText.Result.None -> problem = "Das ist keine gültige Aerox-ID. Sie beginnt mit AER und hat acht Vierergruppen."
                        else -> onAddContact(trivorId)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill),
                enabled = trivorId.isNotBlank()
            ) {
                Text("Hinzufügen", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen", color = AppTextMuted)
            }
        }
    )
}
