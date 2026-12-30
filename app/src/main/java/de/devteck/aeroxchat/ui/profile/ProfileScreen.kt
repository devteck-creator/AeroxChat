package de.devteck.aeroxchat.ui.profile

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.util.CropImageDialog
import de.devteck.aeroxchat.util.LocalStorageManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    viewModel: OnboardingViewModel,
    onOpenSecurityInfo: () -> Unit = {},
    onSettingsVisibleChange: (Boolean) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var nameInput by remember(uiState.displayName) { mutableStateOf(uiState.displayName) }
    var showQrDialog by remember { mutableStateOf(false) }
    var showNewQrConfirm by remember { mutableStateOf(false) }
    var showShareInvite by remember { mutableStateOf(false) }
    val shareScope = androidx.compose.runtime.rememberCoroutineScope()
    var showSettingsDialog by remember { mutableStateOf(false) }
    var pinTick by remember { mutableStateOf(0) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showNameDialog by remember { mutableStateOf(false) }
    var showPinDialog by remember { mutableStateOf(false) }
    // Nach dem PIN-Dialog neu lesen, ob eine PIN gesetzt ist (Einstellungen zeigen dann die richtigen Zeilen).
    LaunchedEffect(showPinDialog) { if (!showPinDialog) pinTick++ }
    // Meldet dem Hauptbildschirm, dass die Einstellungen offen sind (Leiste unten ausblenden).
    LaunchedEffect(showSettingsDialog) { onSettingsVisibleChange(showSettingsDialog) }
    DisposableEffect(Unit) { onDispose { onSettingsVisibleChange(false) } }
    var showWebsiteConfirmDialog by remember { mutableStateOf(false) }
    var editNameInput by remember { mutableStateOf("") }

    var selectedCropUri by remember { mutableStateOf<Uri?>(null) }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedCropUri = uri
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        imagePickerLauncher.launch("image/*")
    }

    val profileBitmap = remember(uiState.profileImageUri, uiState.profileImageUri?.let { java.io.File(it).lastModified() }) {
        uiState.profileImageUri?.let { path ->
            try {
                de.devteck.aeroxchat.crypto.SecureFileStore.decodeBitmap(path)
            } catch (_: Exception) {
                null
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Dein Profil",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSecurityInfo) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Über AeroxChat & Sicherheit",
                            tint = AppAccent
                        )
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Einstellungen",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentAlignment = Alignment.Center
        ) {
            if (uiState.isLoading) {
                CircularProgressIndicator(color = AppAccentFill)
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Profile Header Card (Avatar & Name)
                    Card(
                        colors = CardDefaults.cardColors(containerColor = AppSurface),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, AppBorder, RoundedCornerShape(12.dp))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(AppSurfaceVariant)
                                    .border(2.dp, AppAccent, androidx.compose.foundation.shape.CircleShape)
                                    .clickable {
                                        val permission = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                            android.Manifest.permission.READ_MEDIA_IMAGES
                                        } else {
                                            android.Manifest.permission.READ_EXTERNAL_STORAGE
                                        }
                                        permissionLauncher.launch(permission)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (profileBitmap != null) {
                                    Image(
                                        bitmap = profileBitmap.asImageBitmap(),
                                        contentDescription = "Profilbild",
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = nameInput.take(1).uppercase().ifEmpty { "T" },
                                        color = AppAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 36.sp
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Tippe, um Bild zu ändern",
                                fontSize = 12.sp,
                                color = AppTextMuted
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = uiState.displayName,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = {
                                        editNameInput = uiState.displayName
                                        showNameDialog = true
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Namen bearbeiten",
                                        tint = AppAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Trivor ID & QR Code Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = AppSurface),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, AppBorder, RoundedCornerShape(12.dp))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Aerox ID",
                                fontSize = 13.sp,
                                color = AppTextMuted
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = de.devteck.aeroxchat.crypto.AeroxId.twoLines(uiState.shownId),
                                fontSize = 17.sp,
                                lineHeight = 26.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = FontFamily.Monospace,
                                color = AppAccent
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        viewModel.copyIdToClipboard(context)
                                        Toast.makeText(context, "ID kopiert!", Toast.LENGTH_SHORT).show()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppSurfaceVariant),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("ID kopieren", color = MaterialTheme.colorScheme.onSurface)
                                }
                                Button(
                                    onClick = { viewModel.refreshQr(); showQrDialog = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.QrCode,
                                        contentDescription = "QR-Code",
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("QR-Code", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(36.dp))

                    Surface(
                        color = Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showWebsiteConfirmDialog = true }
                            .padding(vertical = 12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "by devteck.de",
                                fontSize = 12.5.sp,
                                color = AppAccent,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Website",
                                tint = AppAccent,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }
    }

        if (showSettingsDialog) {
            SettingsScreen(
                viewModel = viewModel,
                pinTick = pinTick,
                onBack = { showSettingsDialog = false },
                onOpenSecurityInfo = onOpenSecurityInfo,
                onSetPin = { showPinDialog = true },
                onLogout = {
                    showSettingsDialog = false
                    viewModel.logout()
                },
                onDeleteProfile = { showDeleteConfirmDialog = true }
            )
        }
    }

    if (showQrDialog) {
        FullBrightness()
        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            // Fast die ganze Breite: Je größer der Code, desto schneller wird er erkannt.
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier.fillMaxWidth(0.96f),
            containerColor = AppSurface,
            title = {
                Text(text = "Dein Öffentlicher QR-Code", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    uiState.qrCodeBitmap?.let { bitmap ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(androidx.compose.ui.graphics.Color.White)
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "Profile QR Code",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Lass diesen Code von Kontakten scannen. Er enthält deine Aerox-ID, deinen vollständigen Schlüssel und eine Einladung, mit der dich jemand verborgen anfragen kann. Wer ihn direkt von deinem Handy scannt, hat dich damit geprüft. Die Einladung gilt höchstens 30 Tage, die App erneuert sie von selbst.",
                        fontSize = 12.sp,
                        color = AppTextMuted,
                        textAlign = TextAlign.Center
                    )
                    TextButton(onClick = { showShareInvite = true }) { Text("Einladung teilen", color = AppAccent) }
                    TextButton(onClick = { showNewQrConfirm = true }) { Text("Neuen QR-Code erstellen", color = AppAccent) }
                }
            },
            confirmButton = {
                Button(
                    onClick = { showQrDialog = false },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) {
                    Text("Schließen", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    if (showShareInvite) {
        AlertDialog(
            onDismissRequest = { showShareInvite = false },
            containerColor = AppSurface,
            title = { Text("Einladung teilen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Du verschickst deinen QR-Code als Text über eine andere App. Dein Kontakt fügt ihn in AeroxChat ein und kann dich dann verborgen anfragen. Er braucht dafür mindestens Version 2.3.0.\n\n" +
                        "Die andere App sieht, wem du die Einladung schickst. Wer sie mitliest, kann dir selbst eine Anfrage schicken, aber keine Chats lesen. " +
                        "Vergleicht danach die Sicherheitsnummer oder scannt euch beim nächsten Treffen. Am sichersten ist es, den QR-Code direkt zu scannen.",
                    color = AppTextMuted, fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showShareInvite = false
                    shareScope.launch {
                        val message = viewModel.inviteMessage()
                        if (message == null || !shareText(context, message)) Toast.makeText(context, "Das hat nicht geklappt", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Teilen", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = { showShareInvite = false }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }

    if (showNewQrConfirm) {
        AlertDialog(
            onDismissRequest = { showNewQrConfirm = false },
            containerColor = AppSurface,
            title = { Text("Neuen QR-Code erstellen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Mit deinem bisherigen Code kann dich danach niemand mehr verborgen anfragen, auch nicht mit Fotos, Ausdrucken oder geteilten Einladungen. Deine Kontakte und Chats bleiben unverändert. " +
                        "Deine Aerox-ID bleibt gleich: Wer sie kennt, kann dir weiterhin eine offene Anfrage schicken.",
                    color = AppTextMuted, fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showNewQrConfirm = false
                    viewModel.refreshQr(replace = true) { ok ->
                        Toast.makeText(context, if (ok) "Neuer QR-Code erstellt" else "Das hat nicht geklappt", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Erstellen", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = { showNewQrConfirm = false }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            containerColor = AppSurface,
            title = {
                Text("Profil endgültig löschen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Möchtest du dein Profil und alle lokalen Schlüssel wirklich unwiderruflich löschen? Diese Aktion kann nicht rückgängig gemacht werden.",
                    color = AppTextMuted,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmDialog = false
                        viewModel.regenerateIdentity()
                        Toast.makeText(context, "Profil gelöscht", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Endgültig löschen", color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
        )
    }

    if (showNameDialog) {
        AlertDialog(
            onDismissRequest = { showNameDialog = false },
            containerColor = AppSurface,
            title = {
                Text(text = "Namen bearbeiten", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = editNameInput,
                        onValueChange = { editNameInput = it },
                        label = { Text("Name / Alias", color = AppTextMuted) },
                        singleLine = true,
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
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val success = viewModel.updateDisplayName(editNameInput, context)
                        if (success) {
                            showNameDialog = false
                            viewModel.broadcastProfileUpdate(context)
                            Toast.makeText(context, "Name gespeichert & an Kontakte gesendet!", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Name bereits vergeben!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) {
                    Text("Speichern", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNameDialog = false }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
        )
    }

    // App PIN setup / change dialog
    if (showPinDialog) {
        var pinInput by remember { mutableStateOf("") }
        var confirmPinInput by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        val currentSavedPin = if (LocalStorageManager.hasAppPin(context)) "gesetzt" else null

        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            containerColor = AppSurface,
            title = {
                Text(text = if (currentSavedPin != null) "App-PIN verwalten" else "App-PIN einrichten", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (currentSavedPin != null) "Gib eine neue PIN ein (leer lassen zum Deaktivieren):" else "Schütze AeroxChat mit einer 4- bis 6-stelligen PIN:",
                        fontSize = 13.sp,
                        color = AppTextMuted
                    )

                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (it.length <= 6) pinInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Neue PIN (4-6 Ziffern)", color = AppTextMuted) },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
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

                    if (pinInput.isNotBlank()) {
                        OutlinedTextField(
                            value = confirmPinInput,
                            onValueChange = { if (it.length <= 6) confirmPinInput = it.filter { c -> c.isDigit() } },
                            label = { Text("PIN bestätigen", color = AppTextMuted) },
                            singleLine = true,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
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
                    }

                    if (pinError != null) {
                        Text(text = pinError!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (pinInput.isBlank()) {
                            LocalStorageManager.saveAppPin(context, null)
                            showPinDialog = false
                            Toast.makeText(context, "App-PIN deaktiviert", Toast.LENGTH_SHORT).show()
                        } else if (pinInput.length < 4) {
                            pinError = "PIN muss mindestens 4 Ziffern haben."
                        } else if (pinInput != confirmPinInput) {
                            pinError = "Die PINs stimmen nicht überein."
                        } else {
                            LocalStorageManager.saveAppPin(context, pinInput)
                            showPinDialog = false
                            Toast.makeText(context, "App-PIN erfolgreich gespeichert!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) {
                    Text("Speichern", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
        )
    }

    if (showWebsiteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showWebsiteConfirmDialog = false },
            containerColor = AppSurface,
            title = {
                Text("Website öffnen?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Möchtest du die offizielle Website von devteck.de im Browser öffnen?",
                    color = AppTextMuted,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWebsiteConfirmDialog = false
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://devteck.de"))
                            context.startActivity(intent)
                        } catch (_: Exception) {}
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                ) {
                    Text("Öffnen", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showWebsiteConfirmDialog = false }) {
                    Text("Abbrechen", color = AppTextMuted)
                }
            }
        )
    }

    selectedCropUri?.let { cropUri ->
        CropImageDialog(
            imageUri = cropUri,
            onDismiss = { selectedCropUri = null },
            onCropSuccess = { croppedBitmap ->
                selectedCropUri = null
                viewModel.updateProfileImageBitmap(context, croppedBitmap)
                Toast.makeText(context, "Profilbild aktualisiert!", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

/** Öffnet die Auswahl zum Teilen, ohne AeroxChat selbst anzubieten. */
private fun shareText(context: android.content.Context, text: String): Boolean = try {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
    val own = android.content.ComponentName(context, de.devteck.aeroxchat.ReceiveInviteActivity::class.java)
    context.startActivity(
        android.content.Intent.createChooser(send, "Einladung teilen").putExtra(android.content.Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(own))
    )
    true
} catch (_: Exception) {
    false
}

/** Volle Bildschirmhelligkeit, solange der QR-Code zu sehen ist. Danach gilt wieder die Einstellung des Handys. */
@Composable
private fun FullBrightness() {
    val context = LocalContext.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        var c: android.content.Context? = context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val window = (c as? android.app.Activity)?.window
        fun set(value: Float) { window?.let { w -> w.attributes = w.attributes.also { it.screenBrightness = value } } }
        set(1f)
        onDispose { set(android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
}
