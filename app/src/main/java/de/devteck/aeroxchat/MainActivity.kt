package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.Vault
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.viewmodel.compose.viewModel
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.security.SecurityManager
import de.devteck.aeroxchat.ui.auth.AuthScreen
import de.devteck.aeroxchat.ui.lock.AppLockScreen
import de.devteck.aeroxchat.ui.main.MainScreen
import de.devteck.aeroxchat.ui.main.RootScreen
import de.devteck.aeroxchat.ui.main.StartScreen
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.LocalStorageManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        Vault.onForeground(de.devteck.aeroxchat.security.AppLockState.relockAfterMs)
        de.devteck.aeroxchat.security.AppLockState.onStart(LocalStorageManager.hasAppPin(this))
        de.devteck.aeroxchat.tor.TorPaths.foreground(true)
    }

    /** Alle Kamera- und Dateiaufrufe laufen hier durch. */
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: Bundle?) {
        de.devteck.aeroxchat.security.AppLockState.expectResult()
        Vault.expectResult()
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onStop() {
        super.onStop()
        de.devteck.aeroxchat.tor.TorPaths.foreground(false)
        de.devteck.aeroxchat.security.AppLockState.onStop(isChangingConfigurations)
        if (!isChangingConfigurations) Vault.onBackground()
    }

    /** FLAG_SECURE blockiert Screenshots, Aufnahmen und die Vorschau im App-Wechsler. */
    private fun applyScreenshotProtection(enabled: Boolean) {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Fremde Apps sollen sich nicht über AeroxChat legen und Eingaben abfangen können. */
    private fun applyOverlayProtection() {
        // Ab Android 12 werden Overlays ausgeblendet; darunter werden Berührungen durch ein Overlay ignoriert.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        de.devteck.aeroxchat.security.AppLockState.onCreate(LocalStorageManager.hasAppPin(this))
        if (savedInstanceState == null) {
            // Entschlüsselte Zwischendateien aus der letzten Sitzung entfernen.
            val appContext = applicationContext
            Thread {
                LocalStorageManager.bindPins(appContext)
                LocalStorageManager.migrateToEncryptedStorage(appContext)
                LocalStorageManager.clearCachedMedia(appContext)
            }.start()
        }

        // Einstellungen laden und Screenshot-Schutz setzen (Standard: an, wie bisher).
        de.devteck.aeroxchat.util.AppSettings.load(this)
        applyScreenshotProtection(de.devteck.aeroxchat.util.AppSettings.values.screenshotProtection)

        enableEdgeToEdge()
        applyOverlayProtection()
        val cacheContext = applicationContext
        Vault.onLock = {
            LocalStorageManager.invalidateCache()
            LocalStorageManager.clearCachedMedia(cacheContext)
        }

        val isCompromised = SecurityManager.isDeviceCompromised(this)

        setContent {
            TrivorTheme {
            de.devteck.aeroxchat.security.PrivateKeyboard {
                androidx.compose.runtime.LaunchedEffect(de.devteck.aeroxchat.util.AppSettings.values.screenshotProtection) {
                    applyScreenshotProtection(de.devteck.aeroxchat.util.AppSettings.values.screenshotProtection)
                }
                var updateInfo by remember { mutableStateOf<SecureNetworkClient.UpdateInfo?>(null) }

                LaunchedEffect(Unit) {
                    try {
                        val client = SecureNetworkClient()
                        val result = client.checkForUpdate()
                        result.getOrNull()?.let { info ->
                            if (info.latestVersionCode > BuildConfig.VERSION_CODE) {
                                updateInfo = info
                            }
                        }
                    } catch (_: Exception) {}
                }

                if (updateInfo != null) {
                    AlertDialog(
                        onDismissRequest = { if (!updateInfo!!.forceUpdate) updateInfo = null },
                        containerColor = AppSurface,
                        title = { Text("Neues Update verfügbar!", color = AppAccent, fontWeight = FontWeight.Bold) },
                        text = { Text("Version ${updateInfo!!.latestVersionName} ist jetzt verfügbar. Bitte aktualisieren Sie AeroxChat, um die neuesten Funktionen und Sicherheitsupdates zu nutzen.", color = AppTextMuted) },
                        confirmButton = {
                            Button(
                                onClick = {
                                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(updateInfo!!.updateUrl))
                                    try {
                                        startActivity(intent)
                                    } catch (_: Exception) {}
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AppAccentFill)
                            ) { Text("Jetzt aktualisieren", color = de.devteck.aeroxchat.ui.theme.AppOnAccent, fontWeight = FontWeight.Bold) }
                        },
                        dismissButton = {
                            if (!updateInfo!!.forceUpdate) {
                                TextButton(onClick = { updateInfo = null }) {
                                    Text("Später", color = AppTextMuted)
                                }
                            }
                        }
                    )
                }

                if (isCompromised) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        AlertDialog(
                            onDismissRequest = {},
                            containerColor = AppSurface,
                            title = { Text("Sicherheitswarnung", color = AppError, fontWeight = FontWeight.Medium) },
                            text = { Text("Auf diesem Gerät wurde ein Root-Zugriff oder ein aktiver Debugger festgestellt. Aus Sicherheitsgründen zum Schutz Ihrer verschlüsselten Nachrichten kann AeroxChat hier nicht ausgeführt werden.", color = AppTextMuted) },
                            confirmButton = {
                                Button(
                                    onClick = { finish() },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppError)
                                ) { Text("App schließen", color = de.devteck.aeroxchat.ui.theme.AppOnError, fontWeight = FontWeight.Medium) }
                            }
                        )
                    }
                } else {
                    val context = applicationContext
                    val isUnlocked = de.devteck.aeroxchat.security.AppLockState.unlocked
                    val hasPin = LocalStorageManager.hasAppPin(context)
                    val vaultOpen by Vault.open.collectAsState()
                    var vaultTick by remember { mutableIntStateOf(0) }
                    val vaultLocked = remember(vaultOpen, vaultTick) { Vault.isLocked(context.filesDir) }

                    val viewModel: OnboardingViewModel = viewModel()
                    val uiState by viewModel.uiState.collectAsState()

                    LaunchedEffect(Unit) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                val contacts = LocalStorageManager.getContacts(context)
                                contacts.forEach { c ->
                                    LocalStorageManager.getChatMessages(context, c.trivorId)
                                }
                            } catch (_: Exception) {}
                        }
                    }

                    LaunchedEffect(uiState.trivorId, isUnlocked) {
                        if (isUnlocked && uiState.trivorId.isNotBlank()) {
                            val serviceIntent = android.content.Intent(context, de.devteck.aeroxchat.service.TrivorBackgroundService::class.java).apply {
                                putExtra(de.devteck.aeroxchat.service.TrivorBackgroundService.EXTRA_TRIVOR_ID, uiState.trivorId)
                            }
                            try {
                                context.startForegroundService(serviceIntent)
                            } catch (_: Exception) {
                                try { context.startService(serviceIntent) } catch (_: Exception) {}
                            }
                        }
                    }

                    val rootState = remember(isUnlocked, hasPin, uiState.isLoggedIn, uiState.isChecked, vaultLocked) {
                        RootScreen.of(
                            locked = !isUnlocked && hasPin,
                            vaultLocked = vaultLocked,
                            checked = uiState.isChecked,
                            loggedIn = uiState.isLoggedIn
                        )
                    }

                    AnimatedContent(
                        targetState = rootState,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(300, easing = FastOutSlowInEasing))
                                .togetherWith(fadeOut(animationSpec = tween(200, easing = FastOutSlowInEasing)))
                        },
                        label = "RootTransition"
                    ) { state ->
                        when (state) {
                            RootScreen.LOCK -> {
                                AppLockScreen(
                                    pinLength = LocalStorageManager.getAppPinLength(context),
                                    verifyPin = { LocalStorageManager.verifyAppPin(context, it) },
                                    onUnlocked = { de.devteck.aeroxchat.security.AppLockState.unlocked = true },
                                    isEmergencyPin = { LocalStorageManager.isEmergencyPin(context, it) },
                                    onEmergency = { de.devteck.aeroxchat.util.EmergencyWipe.wipeAndClose(this@MainActivity) }
                                )
                            }
                            RootScreen.VAULT -> de.devteck.aeroxchat.ui.lock.VaultLockScreen(onChanged = { vaultTick++ })
                            RootScreen.START -> StartScreen()
                            RootScreen.AUTH -> {
                                AuthScreen(
                                    viewModel = viewModel,
                                    onLoginSuccess = {}
                                )
                            }
                            RootScreen.MAIN -> {
                                MainScreen(viewModel = viewModel)
                            }
                        }
                    }
                }
            }
            }
        }
    }
}
