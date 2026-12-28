package de.devteck.aeroxchat.ui.auth

import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppAccentFill
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted

/** Statt der Registrierung, solange noch ein abgemeldetes Profil auf dem Handy liegt. */
@Composable
private fun ExistingProfileCard(onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = AppSurface,
            title = { Text("Altes Profil löschen?", fontWeight = FontWeight.Bold) },
            text = { Text("Deine Aerox-ID, alle Chats und alle Kontakte auf diesem Handy werden endgültig gelöscht. Das lässt sich nicht rückgängig machen.", color = AppTextMuted) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    deleting = true
                    onDelete()
                }) { Text("Endgültig löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen", color = AppAccent) } }
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = AppSurface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Hier gibt es schon ein Profil",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Melde dich mit deinem Anmeldeschlüssel an. Hast du ihn nicht mehr, kannst du das alte Profil löschen und danach ein neues erstellen.",
                fontSize = 13.sp,
                color = AppTextMuted,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(20.dp))
            TextButton(onClick = { confirm = true }, enabled = !deleting) {
                Text(if (deleting) "Wird gelöscht …" else "Altes Profil löschen", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthScreen(
    viewModel: OnboardingViewModel,
    onLoginSuccess: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var selectedTab by remember { mutableIntStateOf(0) } // 0: Login, 1: Register

    // Registration inputs
    var nameInput by remember { mutableStateOf("") }
    var profileImageUri by remember { mutableStateOf<String?>(null) }
    var isEntropyStep by remember { mutableStateOf(false) }
    var entropyProgress by remember { mutableFloatStateOf(0f) }

    // Login input
    var loginCodeInput by remember { mutableStateOf("") }

    var selectedCropUri by remember { mutableStateOf<Uri?>(null) }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedCropUri = uri
        }
    }

    val profileBitmap = remember(profileImageUri) {
        profileImageUri?.let { uriString ->
            try {
                val uri = uriString.toUri()
                context.contentResolver.openInputStream(uri)?.use { inputStream ->
                    BitmapFactory.decodeStream(inputStream)
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentAlignment = Alignment.Center
        ) {
            // Angemeldet blendet die Seite schon aus: Das Formular soll dabei nicht noch einmal aufblitzen.
            if (uiState.isLoading || uiState.isLoggedIn) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(color = AppAccent)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Dein sicherer Schlüssel wird erstellt …",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppTextMuted
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Brand header
                    Spacer(modifier = Modifier.height(12.dp))
                    de.devteck.aeroxchat.ui.components.AeroxMark(size = 76.dp)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "AeroxChat",
                        style = MaterialTheme.typography.displayMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Spurlos und privat",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppTextMuted
                    )
                    Spacer(modifier = Modifier.height(28.dp))

                    // Tabs for Login vs Register
                    Card(
                        colors = CardDefaults.cardColors(containerColor = AppSurface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                    ) {
                        PrimaryTabRow(
                            selectedTabIndex = selectedTab,
                            containerColor = AppSurface,
                            contentColor = AppAccent
                        ) {
                            Tab(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                text = { Text("Anmelden", fontWeight = FontWeight.Bold) }
                            )
                            Tab(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                text = { Text("Registrieren", fontWeight = FontWeight.Bold) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    if (selectedTab == 0) {
                        // --- LOGIN VIEW ---
                        Card(
                            colors = CardDefaults.cardColors(containerColor = AppSurface),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Willkommen zurück!",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Gib deinen geheimen Anmeldeschlüssel ein, um deine Identität zu laden.",
                                    fontSize = 13.sp,
                                    color = AppTextMuted,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(20.dp))

                                OutlinedTextField(
                                    value = loginCodeInput,
                                    onValueChange = { loginCodeInput = it.uppercase() },
                                    placeholder = { Text("TRV-XXXX-XXXX-XXXX", color = AppTextMuted) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(18.dp),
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

                                Spacer(modifier = Modifier.height(20.dp))

                                Button(
                                    onClick = {
                                        if (loginCodeInput.isBlank()) {
                                            Toast.makeText(context, "Bitte Anmeldeschlüssel eingeben", Toast.LENGTH_SHORT).show()
                                        } else {
                                            viewModel.loginWithCode(loginCodeInput) { success ->
                                                if (success) {
                                                    Toast.makeText(context, "Erfolgreich angemeldet!", Toast.LENGTH_SHORT).show()
                                                    onLoginSuccess()
                                                } else {
                                                    Toast.makeText(context, "Ungültiger Anmeldeschlüssel", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill),
                                    shape = RoundedCornerShape(18.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp)
                                ) {
                                    Text("Anmelden", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                }
                            }
                        }
                    } else if (uiState.isLoggedOut) {
                        ExistingProfileCard(onDelete = { viewModel.regenerateIdentity() })
                    } else {
                        // --- REGISTER VIEW ---
                        Card(
                            colors = CardDefaults.cardColors(containerColor = AppSurface),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Neuen Account erstellen",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Wähle einen Namen und optional ein Profilbild. Dein secp256r1 Schlüssel wird sicher im KeyStore generiert.",
                                    fontSize = 13.sp,
                                    color = AppTextMuted,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(20.dp))

                                // Avatar Picker
                                Box(
                                    modifier = Modifier
                                        .size(90.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppSurfaceVariant)
                                        .border(2.dp, AppAccent, RoundedCornerShape(12.dp))
                                        .clickable {
                                            imagePickerLauncher.launch("image/*")
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (profileBitmap != null) {
                                        Image(
                                            bitmap = profileBitmap.asImageBitmap(),
                                            contentDescription = "Profile Picture",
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
                                    text = "Tippe, um Profilbild zu wählen",
                                    fontSize = 12.sp,
                                    color = AppTextMuted
                                )

                                Spacer(modifier = Modifier.height(16.dp))

                                OutlinedTextField(
                                    value = nameInput,
                                    onValueChange = { nameInput = it },
                                    placeholder = { Text("Dein Name / Alias", color = AppTextMuted) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(18.dp),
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

                                Spacer(modifier = Modifier.height(20.dp))

                                if (uiState.errorMessage != null) {
                                    Text(
                                        text = uiState.errorMessage ?: "",
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                }

                                if (!isEntropyStep) {
                                    Button(
                                        onClick = {
                                            if (nameInput.isBlank()) {
                                                Toast.makeText(context, "Bitte Namen eingeben", Toast.LENGTH_SHORT).show()
                                            } else {
                                                isEntropyStep = true
                                                entropyProgress = 0f
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill),
                                        shape = RoundedCornerShape(18.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(50.dp)
                                    ) {
                                        Text("Weiter zur Entropie-Generierung", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                    }
                                } else {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "Zufall (Entropie) sammeln",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Streiche mit dem Finger im Feld hin und her, bis der Balken voll ist.",
                                            fontSize = 12.sp,
                                            color = AppTextMuted,
                                            textAlign = TextAlign.Center
                                        )
                                        Spacer(modifier = Modifier.height(12.dp))

                                        // Swipe / Scribble Entropy Box
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(140.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(AppSurfaceVariant)
                                                .border(2.dp, AppAccent, RoundedCornerShape(12.dp))
                                                .pointerInput(Unit) {
                                                    detectDragGestures { change, dragAmount ->
                                                        change.consume()
                                                        val distance = kotlin.math.hypot(dragAmount.x, dragAmount.y)
                                                        entropyProgress = (entropyProgress + distance / 350f).coerceIn(0f, 1f)
                                                        if (entropyProgress >= 1f) {
                                                            viewModel.registerUser(context, nameInput, profileImageUri) { success ->
                                                                if (success) {
                                                                    Toast.makeText(context, "Schlüssel erfolgreich generiert & registriert!", Toast.LENGTH_SHORT).show()
                                                                    onLoginSuccess()
                                                                } else {
                                                                    Toast.makeText(context, uiState.errorMessage ?: "Registrierung fehlgeschlagen", Toast.LENGTH_LONG).show()
                                                                    isEntropyStep = false
                                                                    entropyProgress = 0f
                                                                }
                                                            }
                                                        }
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (entropyProgress < 1f) "👉 Hier wischen..." else "✨ Generiere...",
                                                color = AppAccent,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 16.sp
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(16.dp))

                                        LinearProgressIndicator(
                                            progress = { entropyProgress },
                                            color = AppAccent,
                                            trackColor = AppSurface,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(10.dp)
                                                .clip(RoundedCornerShape(5.dp))
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = "${(entropyProgress * 100).toInt()}%",
                                            color = AppAccent,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedCropUri?.let { cropUri ->
        de.devteck.aeroxchat.util.CropImageDialog(
            imageUri = cropUri,
            onDismiss = { selectedCropUri = null },
            onCropSuccess = { croppedBitmap ->
                selectedCropUri = null
                try {
                    val file = java.io.File(context.filesDir, "temp_profile_crop.jpg")
                    file.outputStream().use { out ->
                        croppedBitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    }
                    profileImageUri = file.toURI().toString()
                } catch (_: Exception) {}
            }
        )
    }
}
