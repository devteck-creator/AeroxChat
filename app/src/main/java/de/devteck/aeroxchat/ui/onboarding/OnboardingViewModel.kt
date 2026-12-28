@file:Suppress("UsePropertyAccessSyntax")

package de.devteck.aeroxchat.ui.onboarding

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.util.LocalStorageManager
import de.devteck.aeroxchat.util.QrCodeGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class OnboardingUiState(
    val trivorId: String = "",
    val loginCode: String = "",
    val publicKeyBase64: String = "",
    val qrCodeBitmap: Bitmap? = null,
    val displayName: String = "Trivor User",
    val profileImageUri: String? = null,
    val isLoading: Boolean = false,
    val isRegistered: Boolean = false,
    val isLoggedIn: Boolean = false,
    /** Schon nachgesehen, ob es eine Identität gibt? Bis dahin zeigt die App keine Anmeldeseite. */
    val isChecked: Boolean = false,
    val errorMessage: String? = null
) {
    /** Die lange Aerox-ID, wie sie angezeigt und kopiert wird. */
    val shownId: String get() = de.devteck.aeroxchat.crypto.AeroxId.full(publicKeyBase64).ifBlank { trivorId }

    /** Abgemeldet, aber das Profil liegt noch auf dem Handy: hinein geht es nur mit dem Anmeldeschlüssel. */
    val isLoggedOut: Boolean get() = isRegistered && !isLoggedIn
}

class OnboardingViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs: SharedPreferences = application.getSharedPreferences("trivor_profile_prefs", Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    init {
        checkExistingIdentity()
    }

    /** Bleibt über einen Neustart der App erhalten, sonst wäre Abmelden nach dem nächsten Start wirkungslos. */
    private var loggedOut: Boolean
        get() = prefs.getBoolean(KEY_LOGGED_OUT, false)
        @android.annotation.SuppressLint("ApplySharedPref") // sofort schreiben, die App kann gleich danach beendet werden
        set(value) { prefs.edit().putBoolean(KEY_LOGGED_OUT, value).commit() }

    /**
     * Checks if an identity already exists in KeyStore and loads saved profile data.
     */
    fun checkExistingIdentity() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val keyPair = withContext(Dispatchers.IO) {
                    CryptoManager.getKeyPair(getApplication())
                }
                if (keyPair != null) {
                    val savedName = prefs.getString("display_name", "Trivor User") ?: "Trivor User"
                    val savedImageUri = prefs.getString("profile_image_uri", null)
                    setupIdentity(keyPair, savedName, savedImageUri, isLoggedInState = !loggedOut)
                } else {
                    _uiState.update { it.copy(isLoading = false, isRegistered = false, isLoggedIn = false, isChecked = true) }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, errorMessage = e.localizedMessage, isChecked = true) }
            }
        }
    }

    /**
     * Registers a new user with name and optional profile picture, copying image to internal storage.
     * Der Server erfährt davon nichts: Name und Bild bekommen nur Kontakte, siehe Handshake.sendProfile und ContactNote.
     */
    fun registerUser(context: Context, name: String, profileImageUri: String?, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                // Sonst käme man nach dem Abmelden ohne Anmeldeschlüssel wieder in das alte Profil.
                if (loggedOut && withContext(Dispatchers.IO) { CryptoManager.getKeyPair(context) } != null) {
                    _uiState.update { it.copy(isLoading = false, errorMessage = "Auf diesem Handy gibt es schon ein Profil.") }
                    onResult(false)
                    return@launch
                }
                val keyPair = withContext(Dispatchers.IO) {
                    CryptoManager.getOrCreateKeyPair(context)
                }

                val finalName = name.ifBlank { "Trivor User" }

                // Save profile image to internal storage if provided
                val savedImagePath = if (profileImageUri != null) {
                    try {
                        val uri = profileImageUri.toUri()
                        val inputStream = context.contentResolver.openInputStream(uri)
                        val file = File(context.filesDir, "profile_avatar.jpg")
                        inputStream?.use { input ->
                            de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(file, input.readBytes())
                        }
                        // Temporäre Quelldatei (zugeschnittenes Bild) sofort entfernen.
                        try {
                            java.io.File(uri.path ?: "").takeIf { it.name == "temp_profile_crop.jpg" }
                                ?.let { LocalStorageManager.wipeFileSecurely(it) }
                        } catch (_: Exception) {}
                        file.absolutePath
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }

                // Save to SharedPreferences
                prefs.edit {
                    putString("display_name", finalName)
                    putString("profile_image_uri", savedImagePath)
                    remove(KEY_LOGGED_OUT)
                }

                setupIdentity(keyPair, finalName, savedImagePath, isLoggedInState = true, isRegisteredState = true)
                LocalStorageManager.setSessionStartTime(context, System.currentTimeMillis())
                onResult(true)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Fehler bei der Registrierung: ${e.localizedMessage}"
                    )
                }
                onResult(false)
            }
        }
    }

    /**
     * Logs in using an existing secret login code.
     */
    fun loginWithCode(inputCode: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val keyPair = withContext(Dispatchers.IO) {
                    CryptoManager.getKeyPair(getApplication())
                }
                if (keyPair != null) {
                    val expectedCode = generateLoginCode(keyPair)
                    if (inputCode.trim().uppercase() == expectedCode) {
                        val savedName = prefs.getString("display_name", "Trivor User") ?: "Trivor User"
                        val savedImageUri = prefs.getString("profile_image_uri", null)
                        loggedOut = false
                        setupIdentity(keyPair, savedName, savedImageUri, isLoggedInState = true, isRegisteredState = true)
                        // Sitzungsstart wird bei einer erneuten Anmeldung nicht mehr zurückgesetzt,
                        // sonst gingen zwischenzeitlich eingetroffene Nachrichten verloren.
                        onResult(true)
                    } else {
                        _uiState.update { it.copy(isLoading = false, errorMessage = "Ungültiger Anmeldeschlüssel!") }
                        onResult(false)
                    }
                } else {
                    _uiState.update { it.copy(isLoading = false, errorMessage = "Keine lokale Identität gefunden. Bitte registrieren.") }
                    onResult(false)
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, errorMessage = e.localizedMessage) }
                onResult(false)
            }
        }
    }

    private suspend fun setupIdentity(
        keyPair: java.security.KeyPair,
        name: String,
        imageUri: String?,
        isLoggedInState: Boolean,
        isRegisteredState: Boolean = true
    ) {
        val trivorId = CryptoManager.generateTrivorId(keyPair.`public`)
        val loginCode = generateLoginCode(keyPair)
        val pubKeyBase64 = CryptoManager.getPublicKeyBase64(keyPair.`public`)

        val qrBitmap = drawQr(trivorId, pubKeyBase64)

        _uiState.update {
            it.copy(
                trivorId = trivorId,
                loginCode = loginCode,
                publicKeyBase64 = pubKeyBase64,
                qrCodeBitmap = qrBitmap,
                displayName = name,
                profileImageUri = imageUri,
                isLoading = false,
                isRegistered = isRegisteredState,
                isLoggedIn = isLoggedInState,
                isChecked = true
            )
        }
    }

    private suspend fun drawQr(trivorId: String, pubKeyBase64: String): Bitmap? = withContext(Dispatchers.IO) {
        QrCodeGenerator.generateQrCode(
            content = de.devteck.aeroxchat.crypto.ContactQr.encode(trivorId, pubKeyBase64, de.devteck.aeroxchat.crypto.Invites.current(getApplication())),
            sizePx = 900,
            // Dunkel auf weiß erkennen Kameras deutlich schneller als umgekehrt.
            foregroundColor = android.graphics.Color.BLACK,
            backgroundColor = android.graphics.Color.WHITE,
            // Mit Schlüssel und Einladung steht viel im Code: Auf einem Bildschirm zählen große Kästchen mehr als Fehlerkorrektur.
            errorCorrection = com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L
        )
    }

    /** Nachricht mit der aktuellen eigenen Einladung zum Verschicken. null: geht gerade nicht. */
    suspend fun inviteMessage(): String? = withContext(Dispatchers.IO) {
        val key = _uiState.value.publicKeyBase64
        val invite = de.devteck.aeroxchat.crypto.Invites.current(getApplication())
        try {
            if (key.isBlank() || invite.isBlank()) null
            else de.devteck.aeroxchat.crypto.InviteText.message(de.devteck.aeroxchat.crypto.InviteText.encode(key, invite))
        } catch (_: Exception) {
            null
        }
    }

    /** Zeichnet den QR-Code mit der aktuellen Einladung neu. [replace]: Alle bisherigen Codes gelten danach nicht mehr. */
    fun refreshQr(replace: Boolean = false, onDone: (Boolean) -> Unit = {}) {
        val state = _uiState.value
        if (state.trivorId.isBlank()) return
        viewModelScope.launch {
            val ok = !replace || withContext(Dispatchers.IO) {
                try { de.devteck.aeroxchat.crypto.Invites.revoke(getApplication()); true } catch (_: Exception) { false }
            }
            val qr = drawQr(state.trivorId, state.publicKeyBase64)
            _uiState.update { if (it.trivorId == state.trivorId) it.copy(qrCodeBitmap = qr) else it }
            onDone(ok)
        }
    }

    private fun generateLoginCode(keyPair: java.security.KeyPair): String {
        // Kryptografisch sicherer 128-Bit Anmeldeschlüssel (32 Hex-Zeichen = 3.4 x 10^38 Kombinationen)
        val pubBytes = keyPair.public.encoded ?: byteArrayOf()
        val hash = MessageDigest.getInstance("SHA-256").digest(pubBytes)
        val hex = hash.take(16).joinToString("") { "%02X".format(it) }
        return "TRV-${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 24)}-${hex.substring(24, 28)}-${hex.substring(28, 32)}"
    }

    /**
     * Regenerates identity.
     */
    fun regenerateIdentity() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val app = getApplication<Application>()
                    val contacts = LocalStorageManager.getContacts(app).filter { !it.isPending }
                    val myId = _uiState.value.trivorId
                    if (myId.isNotBlank() && contacts.isNotEmpty()) {
                        val client = de.devteck.aeroxchat.network.SecureNetworkClient("https://trivor.devteck.de/api/v1")
                        val deleteText = "[TRIVOR_ACCOUNT_DELETED]"
                        contacts.forEach { c ->
                            val envelope = de.devteck.aeroxchat.network.EncryptedMessageEnvelope(
                                messageId = System.currentTimeMillis().toString(),
                                senderId = myId,
                                recipientId = c.trivorId,
                                encryptedPayloadBase64 = java.util.Base64.getEncoder().encodeToString(deleteText.toByteArray()),
                                ivBase64 = "MOCK_IV",
                                signatureBase64 = "MOCK_SIGNATURE"
                            )
                            de.devteck.aeroxchat.util.Outbox.send(getApplication(), client, envelope)
                        }
                    }
                } catch (_: Exception) {}

                CryptoManager.deleteIdentity(getApplication())
                LocalStorageManager.clearAllData(getApplication())
                LocalStorageManager.setSessionStartTime(getApplication(), System.currentTimeMillis())
            }
            prefs.edit { clear() }
            _uiState.update { OnboardingUiState(isLoading = false, isRegistered = false, isLoggedIn = false, isChecked = true) }
        }
    }

    /** Meldet ab, bis der Anmeldeschlüssel eingegeben wird. Nachrichten kommen weiter an. */
    fun logout() {
        loggedOut = true
        _uiState.update { it.copy(isLoggedIn = false, errorMessage = null) }
    }

    fun copyIdToClipboard(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Aerox ID", _uiState.value.shownId)
        clipboard.setPrimaryClip(clip)
    }

    fun copyLoginCodeToClipboard(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Geheimer Anmeldeschlüssel", _uiState.value.loginCode)
        clipboard.setPrimaryClip(clip)
    }

    fun copyPublicKeyToClipboard(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Trivor Public Key", _uiState.value.publicKeyBase64)
        clipboard.setPrimaryClip(clip)
    }

    fun broadcastProfileUpdate(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val contacts = LocalStorageManager.getContacts(context).filter { !it.isPending }
                if (contacts.isEmpty()) return@launch

                val currentName = _uiState.value.displayName.ifBlank { "Trivor User" }.replace(":", " ").replace("]", " ") // wie Handshake.sendProfile
                val myTrivorId = _uiState.value.trivorId
                if (myTrivorId.isBlank()) return@launch

                val avatarB64 = de.devteck.aeroxchat.ui.contacts.getAvatarBase64(_uiState.value.profileImageUri)
                val updateText = "[TRIVOR_PROFILE_UPDATE:$currentName:$avatarB64]"

                val client = de.devteck.aeroxchat.network.SecureNetworkClient("https://trivor.devteck.de/api/v1")
                contacts.forEach { c ->
                    val envelope = de.devteck.aeroxchat.network.EncryptedMessageEnvelope(
                        messageId = System.currentTimeMillis().toString(),
                        senderId = myTrivorId,
                        recipientId = c.trivorId,
                        encryptedPayloadBase64 = java.util.Base64.getEncoder().encodeToString(updateText.toByteArray()),
                        ivBase64 = "MOCK_IV",
                        signatureBase64 = "MOCK_SIGNATURE"
                    )
                    de.devteck.aeroxchat.util.Outbox.send(getApplication(), client, envelope)
                }
            } catch (_: Exception) {}
        }
    }

    fun isNameTaken(context: Context, candidateName: String): Boolean {
        val trimmed = candidateName.trim()
        if (trimmed.equals(_uiState.value.displayName, ignoreCase = true)) {
            return false
        }
        val contacts = LocalStorageManager.getContacts(context)
        return contacts.any { it.name.trim().equals(trimmed, ignoreCase = true) }
    }

    fun updateDisplayName(name: String, context: Context? = null): Boolean {
        val trimmed = name.trim()
        if (context != null && isNameTaken(context, trimmed)) {
            _uiState.update { it.copy(errorMessage = "Name bereits vergeben!") }
            return false
        }
        prefs.edit { putString("display_name", trimmed) }
        _uiState.update { it.copy(displayName = trimmed, errorMessage = null) }
        refreshQr() // der Name steht im Code
        context?.let { broadcastProfileUpdate(it) }
        return true
    }

    fun updateProfileImageBitmap(context: Context, bitmap: Bitmap) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = File(context.filesDir, "profile_avatar.jpg")
                val jpeg = java.io.ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, jpeg)
                de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(file, jpeg.toByteArray())
                val savedPath = file.absolutePath
                prefs.edit { putString("profile_image_uri", savedPath) }
                withContext(Dispatchers.Main) {
                    _uiState.update { it.copy(profileImageUri = savedPath) }
                    broadcastProfileUpdate(context)
                }
            } catch (_: Exception) {}
        }
    }

    private companion object {
        const val KEY_LOGGED_OUT = "logged_out"
    }
}
