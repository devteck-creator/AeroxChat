package de.devteck.aeroxchat.ui.profile

import android.os.Build
import de.devteck.aeroxchat.crypto.Vault
import de.devteck.aeroxchat.crypto.VaultKeys
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhonelinkLock
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.security.AppLockState
import de.devteck.aeroxchat.service.Wake
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppBackground
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppDivider
import de.devteck.aeroxchat.ui.theme.AppError
import de.devteck.aeroxchat.ui.theme.AppOnBackground
import de.devteck.aeroxchat.ui.theme.AppErrorContainer
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppSurfaceHigh
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.ui.theme.Mono
import de.devteck.aeroxchat.tor.BridgeMode
import de.devteck.aeroxchat.tor.Bridges
import de.devteck.aeroxchat.util.AppSettings
import de.devteck.aeroxchat.util.LocalStorageManager

/**
 * Einstellungen als eigener Bildschirm (vorher ein Dialog im Profil).
 * Tor, App-Sperre und Schlüssel haben eigene Seiten, siehe [SettingsPage].
 * Die Rückfragen zum PIN und zum Löschen des Profils bleiben im Profil und werden über die Rückrufe geöffnet.
 *
 * @param pinTick zählt hoch, wenn sich die App-PIN geändert haben kann, damit die Sperr-Zeilen neu gelesen werden.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: OnboardingViewModel,
    pinTick: Int,
    onBack: () -> Unit,
    onOpenSecurityInfo: () -> Unit,
    onSetPin: () -> Unit,
    onLogout: () -> Unit,
    onDeleteProfile: () -> Unit
) {
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    val back: () -> Unit = {
        if (page == SettingsPage.MAIN) {
            onBack()
        } else {
            page = SettingsPage.MAIN
        }
    }
    BackHandler(onBack = back)
    // Zurück auf der Hauptseite steht die Liste noch dort, wo sie war.
    val mainScroll = rememberScrollState()
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val s = AppSettings.values
    var confirmTorOff by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    val hasPin = remember(pinTick) { LocalStorageManager.hasAppPin(context) }
    val versionName = remember {
        try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (_: Exception) { "" }
    }

    if (confirmTorOff) {
        AlertDialog(
            onDismissRequest = { confirmTorOff = false },
            containerColor = AppSurface,
            title = { Text("Tor ausschalten?") },
            text = { Text("Beim Senden sieht der Server dann deine IP-Adresse. Ein manipulierter Server könnte daran erraten, von wem eine Nachricht kommt. Der Inhalt bleibt Ende-zu-Ende verschlüsselt." + (if (s.receiveViaTor) " Auch der Empfang läuft dann nicht mehr über Tor." else "") + "\n\nAnrufe laufen dann über den Server, wenn dein Kontakt das auch erlaubt hat. Er kann sie nicht mithören, sieht aber eure IP-Adressen und wann ihr wie lange telefoniert. Ändern kannst du das mit „Anrufe über den Server“.\n\nSperrt dein Netz Tor, versuch vorher „Tor-Sperren umgehen“.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmTorOff = false
                    changeTor(context) { it.withSendViaTor(false) }
                }) { Text("Ausschalten", color = AppError) }
            },
            dismissButton = { TextButton(onClick = { confirmTorOff = false }) { Text("Abbrechen", color = AppAccent) } }
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            containerColor = AppSurface,
            title = { Text("Abmelden?") },
            text = {
                Column {
                    Text("Danach kommst du nur mit deinem Anmeldeschlüssel wieder an deine Chats, auch nach einem Neustart. Speichere ihn vorher außerhalb von AeroxChat. Nachrichten kommen weiter an.\n\nGegen fremde Blicke schützt die App-PIN besser: Den Anmeldeschlüssel können deine Kontakte aus deinem öffentlichen Schlüssel berechnen.")
                    TextButton(onClick = {
                        viewModel.copyLoginCodeToClipboard(context)
                        Toast.makeText(context, "Anmeldeschlüssel kopiert!", Toast.LENGTH_SHORT).show()
                    }) { Text("Anmeldeschlüssel kopieren", color = AppAccent) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    onLogout()
                }) { Text("Abmelden", color = AppError) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Abbrechen", color = AppAccent) } }
        )
    }

    Scaffold(
        containerColor = AppBackground,
        topBar = {
            TopAppBar(
                title = { Text(page.title, fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppBackground)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(if (page == SettingsPage.MAIN) mainScroll else remember(page) { androidx.compose.foundation.ScrollState(0) })
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (page) {
                SettingsPage.MAIN -> {
                    GroupLabel("SICHERHEIT")
                    GroupCard {
                        NavRow(
                            icon = Icons.Default.VpnLock,
                            title = "Tor & Bridges",
                            subtitle = "Wann der Server deine IP-Adresse nicht sieht.",
                            trailing = if (s.receiveViaTor) "Alles" else if (s.sendViaTor) "Senden" else "Aus",
                            onClick = { page = SettingsPage.TOR }
                        )
                        RowDivider()
                        NavRow(
                            icon = Icons.Default.Lock,
                            title = "App-Sperre",
                            subtitle = "PIN, starker Schutz und Notfall-PIN.",
                            trailing = if (hasPin) "Aktiv" else "Aus",
                            onClick = { page = SettingsPage.LOCK }
                        )
                        RowDivider()
                        SwitchRow(
                            icon = Icons.Default.ScreenLockPortrait,
                            title = "Screenshot-Schutz",
                            subtitle = "Blockiert Screenshots, Aufnahmen und die Vorschau im App-Wechsler.",
                            checked = s.screenshotProtection,
                            onChange = { on -> AppSettings.update(context) { it.copy(screenshotProtection = on) } }
                        )
                        RowDivider()
                        SwitchRow(
                            icon = Icons.Default.NotificationsOff,
                            title = "Absender verbergen",
                            subtitle = "In Benachrichtigungen steht nur \"Neue Nachricht\", auch bei entsperrtem Gerät.",
                            checked = s.hideNotificationNames,
                            onChange = { on -> AppSettings.update(context) { it.copy(hideNotificationNames = on) } }
                        )
                    }

                    GroupLabel("ALLGEMEIN")
                    GroupCard {
                        ChoiceRow(
                            icon = Icons.Default.Palette,
                            title = "Darstellung",
                            subtitle = "Hell, dunkel oder wie das System.",
                            value = AppSettings.themeLabel(s.themeMode),
                            options = listOf(AppSettings.THEME_DARK, AppSettings.THEME_LIGHT, AppSettings.THEME_SYSTEM).map { it to AppSettings.themeLabel(it) },
                            onSelect = { m -> AppSettings.update(context) { it.copy(themeMode = m) } }
                        )
                        RowDivider()
                        BatteryRow()
                        CallScreenRow()
                    }

                    GroupLabel("KONTO")
                    GroupCard {
                        NavRow(
                            icon = Icons.Default.Key,
                            title = "Schlüssel",
                            subtitle = "Anmeldeschlüssel und öffentlicher Schlüssel.",
                            trailing = null,
                            onClick = { page = SettingsPage.KEYS }
                        )
                        RowDivider()
                        ActionRow(
                            icon = Icons.Default.Info,
                            title = "Über AeroxChat & Sicherheit",
                            subtitle = "Was geschützt ist und was noch fehlt.",
                            onClick = onOpenSecurityInfo
                        )
                        RowDivider()
                        ActionRow(
                            icon = Icons.AutoMirrored.Filled.Logout,
                            title = "Abmelden",
                            subtitle = "Danach brauchst du deinen Anmeldeschlüssel.",
                            onClick = { confirmLogout = true }
                        )
                    }

                    GroupLabel("GEFAHRENBEREICH", color = AppError)
                    GroupCard(border = BorderStroke(1.dp, AppError)) {
                        ActionRow(
                            icon = Icons.Default.DeleteForever,
                            title = "Profil endgültig löschen",
                            subtitle = "Entfernt dein Profil und deine Daten.",
                            danger = true,
                            onClick = onDeleteProfile
                        )
                        RowDivider()
                        WipeNowRow()
                    }

                    Text(
                        text = if (versionName.isNotBlank()) "AeroxChat v$versionName • devteck.de" else "AeroxChat • devteck.de",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 32.dp)
                    )
                }
                SettingsPage.TOR -> TorPage(onTurnOff = { confirmTorOff = true })
                SettingsPage.LOCK -> LockPage(hasPin, onSetPin, onLocked = onBack)
                SettingsPage.KEYS -> KeysPage(viewModel)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Bausteine
// ---------------------------------------------------------------------------------------------

/** Die Seiten der Einstellungen. */
private enum class SettingsPage(val title: String) { MAIN("Einstellungen"), TOR("Tor & Bridges"), LOCK("App-Sperre"), KEYS("Schlüssel") }

@Composable
private fun TorPage(onTurnOff: () -> Unit) {
    val context = LocalContext.current
    GroupLabel("STATUS")
    GroupCard { de.devteck.aeroxchat.ui.tor.TorStatusRow() }
    GroupLabel("VERBINDUNG")
    GroupCard {
        SwitchRow(
            icon = Icons.Default.ArrowUpward,
            title = "Über Tor senden",
            subtitle = "Der Server sieht beim Senden deine IP-Adresse nicht. Dauert etwas länger.",
            checked = AppSettings.values.sendViaTor,
            onChange = { on -> if (on) changeTor(context) { it.withSendViaTor(true) } else onTurnOff() }
        )
        RowDivider()
        ReceiveViaTorRow()
    }
    GroupLabel("BRIDGES")
    GroupCard { BridgeRow() }
    GroupLabel("ANRUFE")
    GroupCard { CallsViaServerRow() }
    Hint("Anrufe laufen über Tor, auch wenn Senden und Empfangen über Tor aus sind. Über den Server laufen sie nur, wenn ihr das beide eingeschaltet habt. Deine IP-Adresse erfährt dein Gesprächspartner in keinem Fall.")
}

@Composable
private fun LockPage(hasPin: Boolean, onSetPin: () -> Unit, onLocked: () -> Unit) {
    val context = LocalContext.current
    val s = AppSettings.values
    GroupLabel("PIN")
    GroupCard {
        ActionRow(
            icon = Icons.Default.Pin,
            title = if (hasPin) "App-PIN ändern oder deaktivieren" else "App-PIN einrichten",
            subtitle = if (hasPin) "Die App fragt nach der PIN, sobald sie sich sperrt." else "Schützt die App mit einer PIN.",
            trailing = if (hasPin) "Aktiv" else "Aus",
            onClick = onSetPin
        )
        if (hasPin) {
            RowDivider()
            ChoiceRow(
                icon = Icons.Default.Timer,
                title = "Sperren nach",
                subtitle = "Zeit im Hintergrund, bis wieder die PIN gefragt wird.",
                value = AppSettings.lockDelayLabel(s.lockDelayMs),
                options = AppSettings.LOCK_DELAY_OPTIONS.map { it to AppSettings.lockDelayLabel(it) },
                onSelect = { ms -> AppSettings.update(context) { it.copy(lockDelayMs = ms) } }
            )
            RowDivider()
            ActionRow(
                icon = Icons.Default.Lock,
                title = "Jetzt sperren",
                subtitle = "Sperrt die App sofort.",
                onClick = {
                    de.devteck.aeroxchat.crypto.Vault.lock()
                    AppLockState.unlocked = false
                    onLocked()
                }
            )
        }
    }
    GroupLabel("STARKER SCHUTZ")
    GroupCard { StrongProtectionRow() }
    if (hasPin) {
        GroupLabel("NOTFALL")
        GroupCard { EmergencyPinRow() }
    }
}

@Composable
private fun KeysPage(viewModel: OnboardingViewModel) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    GroupCard {
        RevealRow(
            icon = Icons.Default.Key,
            title = "Anmeldeschlüssel",
            subtitle = "Wird für die erneute Anmeldung benötigt.",
            revealText = uiState.loginCode,
            revealMaxLines = Int.MAX_VALUE,
            onCopy = {
                viewModel.copyLoginCodeToClipboard(context)
                Toast.makeText(context, "Anmeldeschlüssel kopiert!", Toast.LENGTH_SHORT).show()
            }
        )
        RowDivider()
        RevealRow(
            icon = Icons.Default.VpnKey,
            title = "Öffentlicher Schlüssel",
            subtitle = "secp256r1, ist für deine Kontakte bestimmt.",
            revealText = uiState.publicKeyBase64,
            revealMaxLines = 4,
            onCopy = {
                viewModel.copyPublicKeyToClipboard(context)
                Toast.makeText(context, "Public Key kopiert!", Toast.LENGTH_SHORT).show()
            }
        )
    }
    Hint("Gib den Anmeldeschlüssel niemandem. Speichere ihn außerhalb von AeroxChat: Ohne ihn kommst du nach dem Abmelden nicht mehr an deine Chats.")
}

/** Erklärung unter einer Gruppe. */
@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = AppTextMuted, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 24.dp))
}

/** Zeile, die eine eigene Seite öffnet. */
@Composable
private fun NavRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon)
        Spacer(Modifier.width(12.dp))
        RowText(title, subtitle, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelMedium, color = AppAccent, fontFamily = Mono)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = AppTextMuted)
    }
}

/** Ausnahme vom Akku-Sparen. Erteilt und zurückgenommen wird sie in Android. */
@Composable
private fun BatteryRow() {
    val context = LocalContext.current
    var exempt by remember { mutableStateOf(Wake.isExempt(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { exempt = Wake.isExempt(context) }
    ActionRow(
        icon = Icons.Default.BatteryFull,
        title = "Zuverlässig im Hintergrund",
        subtitle = if (exempt) "Android spart bei AeroxChat keinen Akku." else "Android spart Akku, Nachrichten können später kommen.",
        trailing = if (exempt) "Aktiv" else "Aus",
        onClick = {
            try { launcher.launch(Wake.exemptionIntent(context)) } catch (_: Exception) {
                Toast.makeText(context, "Bitte in den Android-Einstellungen unter Akku ändern", Toast.LENGTH_LONG).show()
            }
        }
    )
}

/** Nur zu sehen, wenn Android den Anruf-Bildschirm bei gesperrtem Handy nicht zulässt (ab Android 14 möglich). */
@Composable
private fun CallScreenRow() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(de.devteck.aeroxchat.call.CallNotifications.fullScreenAllowed(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = de.devteck.aeroxchat.call.CallNotifications.fullScreenAllowed(context)
    }
    if (allowed || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
    RowDivider()
    ActionRow(
        icon = Icons.Default.Call,
        title = "Anrufe bei gesperrtem Handy",
        subtitle = "Android zeigt Anrufe bei gesperrtem Handy nur als Benachrichtigung. Hier lässt sich der ganze Bildschirm erlauben.",
        trailing = "Aus",
        onClick = {
            try {
                launcher.launch(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:" + context.packageName)))
            } catch (_: Exception) {
                Toast.makeText(context, "Bitte in den Android-Einstellungen erlauben", Toast.LENGTH_LONG).show()
            }
        }
    )
}

/** Stellt Tor um. Eine bestehende Verbindung wechselt sofort auf den neuen Weg. */
internal fun changeTor(context: android.content.Context, change: (AppSettings.Values) -> AppSettings.Values) {
    val before = AppSettings.values.receiveViaTor
    AppSettings.update(context, change)
    val now = AppSettings.values
    // Während eines Anrufs bleibt Tor an und geht danach von selbst aus.
    if (now.sendViaTor || de.devteck.aeroxchat.call.Calls.isBusy) de.devteck.aeroxchat.tor.Tor.start(context) else de.devteck.aeroxchat.tor.Tor.stop()
    if (now.receiveViaTor == before) return
    de.devteck.aeroxchat.tor.Tor.modeChanged()
    de.devteck.aeroxchat.service.TrivorBackgroundService.check(renew = true)
}

@Composable
private fun ReceiveViaTorRow() {
    val context = LocalContext.current
    val on = AppSettings.values.receiveViaTor
    var confirm by remember { mutableStateOf(false) }
    SwitchRow(
        icon = Icons.Default.ArrowDownward,
        title = "Über Tor empfangen",
        subtitle = "Der Server sieht auch beim Empfangen deine IP-Adresse nicht. Schaltet das Senden über Tor mit ein.",
        checked = on,
        onChange = { confirm = true }
    )
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = AppSurface,
            title = { Text(if (on) "Empfang über Tor ausschalten?" else "Über Tor empfangen?", color = AppOnBackground) },
            text = {
                Text(
                    if (on) "Der Server sieht deine IP-Adresse dann wieder, solange die App verbunden ist. Deine Nachrichten bleiben Ende-zu-Ende verschlüsselt."
                    else "Der Server sieht deine IP-Adresse dann weder beim Senden noch beim Empfangen. Deine Aerox-ID und wann du verbunden bist, sieht er weiterhin.\n\nNachrichten kommen etwas später an, nach einem Netzwechsel kann es länger dauern. Der Akku kann schneller leer werden. Kommt Tor in deinem Netz auch über Bridges nicht durch, kommt nichts an, bis du das Netz wechselst oder den Schalter ausschaltest. Von selbst verbindet sich die App dann nie direkt.",
                    color = AppTextMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    changeTor(context) { it.withReceiveViaTor(!on) }
                }) { Text(if (on) "Ausschalten" else "Einschalten", color = if (on) AppError else AppAccent) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }
}

/** Schnellerer, aber weniger verborgener Weg für Anrufe. */
@Composable
private fun CallsViaServerRow() {
    val context = LocalContext.current
    val s = AppSettings.values
    var confirm by remember { mutableStateOf(false) }
    SwitchRow(
        icon = Icons.Default.Call,
        title = "Anrufe über den Server",
        subtitle = if (s.receiveViaTor) "Geht nicht zusammen mit „Über Tor empfangen“." else "Statt über Tor. Der Server sieht dabei deine IP-Adresse.",
        checked = s.callsViaServer,
        onChange = { on ->
            when {
                !on -> AppSettings.update(context) { it.withCallsViaServer(false) }
                s.receiveViaTor -> Toast.makeText(context, "Schalte zuerst „Über Tor empfangen“ aus", Toast.LENGTH_LONG).show()
                else -> confirm = true
            }
        }
    )
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = AppSurface,
            title = { Text("Anrufe über den Server?", color = AppOnBackground) },
            text = {
                Text(
                    "Das Gespräch bleibt Ende-zu-Ende verschlüsselt, mithören kann der Server nicht. Er sieht dann aber deine IP-Adresse und die deines Kontakts, wann ihr telefoniert und wie lange. Über Tor sieht er das nicht.\n\nDafür steht die Verbindung meist schneller. Sperrt dein Netz Tor, hilft das nur, wenn auch „Über Tor senden“ aus ist: Sonst geht das Klingeln weiter über Tor.\n\nDas gilt nur mit Kontakten, die es auch eingeschaltet haben. Bei allen anderen läuft das Gespräch über Tor, der Server sieht aber deine IP-Adresse, wenn du anrufst.",
                    color = AppTextMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    AppSettings.update(context) { it.withCallsViaServer(true) }
                }) { Text("Einschalten", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }
}

/** Wie Tor durchkommt, wenn ein Anbieter oder ein Netz es sperrt. */
@Composable
private fun BridgeRow() {
    val context = LocalContext.current
    val s = AppSettings.values
    var asked by remember { mutableStateOf<BridgeMode?>(null) }
    var text by remember { mutableStateOf("") }
    val own = remember(text) { Bridges.parseAll(text) }

    fun apply(mode: BridgeMode, lines: List<String> = s.ownBridges) {
        AppSettings.update(context) { it.copy(bridgeMode = mode, ownBridges = lines) }
        de.devteck.aeroxchat.tor.Tor.bridgesChanged()
    }

    ChoiceRow(
        icon = Icons.AutoMirrored.Filled.AltRoute,
        title = "Tor-Sperren umgehen",
        subtitle = when (s.bridgeMode) {
            BridgeMode.AUTO -> "Kommt Tor nicht durch, versucht die App es über Bridges."
            BridgeMode.ALWAYS -> "Tor läuft immer über Bridges, nie direkt."
            BridgeMode.OWN -> "Tor läuft nur über deine eigene Bridge."
        },
        value = Bridges.label(s.bridgeMode),
        options = BridgeMode.entries.map { it to Bridges.label(it) },
        onSelect = { mode ->
            when {
                de.devteck.aeroxchat.call.Calls.isBusy -> Toast.makeText(context, "Geht erst nach dem Anruf", Toast.LENGTH_SHORT).show()
                mode == BridgeMode.AUTO -> if (s.bridgeMode != mode) apply(mode)
                else -> {
                    text = s.ownBridges.joinToString("\n")
                    asked = mode
                }
            }
        }
    )
    val mode = asked ?: return
    // Klingeln und Nachrichten kommen auf dem Weg des Empfangs an, und der läuft ab Werk nicht über Tor.
    val receiving = if (s.receiveViaTor) "" else "\n\nDas gilt für das Senden und für Gespräche. Klingeln und Nachrichten kommen weiter direkt vom Server. Sperrt dein Netz auch ihn, schalte zusätzlich „Über Tor empfangen“ ein."
    AlertDialog(
        onDismissRequest = { asked = null },
        containerColor = AppSurface,
        title = { Text(if (mode == BridgeMode.OWN) "Eigene Bridge" else "Immer über Bridges?", color = AppOnBackground) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    if (mode == BridgeMode.OWN) "Füge ein, was du vom Tor-Projekt bekommen hast (bridges.torproject.org), eine Bridge je Zeile. Möglich sind webtunnel, obfs4 und snowflake. Geht sie nicht, nimmt die App keinen anderen Weg."
                    else "Dein Anbieter soll dann möglichst nicht erkennen, dass du Tor benutzt. Sicher ist das nicht: Die mitgelieferten Bridges sind öffentlich bekannt. Verbinden dauert länger, und Anrufe können stocken." + receiving,
                    color = AppTextMuted
                )
                if (mode == BridgeMode.OWN) {
                    androidx.compose.material3.OutlinedTextField(
                        value = text,
                        onValueChange = { text = it.take(8_000) },
                        placeholder = { Text("webtunnel …", color = AppTextMuted) },
                        isError = text.isNotBlank() && own == null,
                        supportingText = {
                            if (text.isNotBlank()) Text(
                                when {
                                    own == null -> "Das ist keine gültige Bridge."
                                    own.size == 1 -> "1 Bridge erkannt"
                                    else -> "${own.size} Bridges erkannt"
                                }
                            )
                        },
                        minLines = 3,
                        maxLines = 6,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
                    )
                    if (receiving.isNotEmpty()) Text(receiving.trim(), color = AppTextMuted, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = mode != BridgeMode.OWN || own != null, onClick = {
                asked = null
                if (mode == BridgeMode.OWN) apply(mode, own.orEmpty()) else apply(mode)
            }) { Text(if (mode == BridgeMode.OWN) "Benutzen" else "Einschalten", color = if (mode == BridgeMode.OWN && own == null) AppTextMuted else AppAccent) }
        },
        dismissButton = { TextButton(onClick = { asked = null }) { Text("Abbrechen", color = AppTextMuted) } }
    )
}

/** Schalter für den starken Schutz: Chats lassen sich nur nach Entsperren mit der Handy-Sperre lesen. */
@Composable
private fun StrongProtectionRow() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(Vault.isEnabled(context.filesDir)) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val supported = remember { VaultKeys.isSupported(context) }

    fun finished(result: VaultKeys.Result) {
        busy = false
        enabled = Vault.isEnabled(context.filesDir)
        if (result == VaultKeys.Result.FAILED) {
            android.widget.Toast.makeText(context, "Umstellen fehlgeschlagen", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    SwitchRow(
        icon = Icons.Default.Lock,
        title = "Starker Schutz",
        subtitle = when {
            busy -> "Wird umgestellt …"
            !supported && !enabled -> "Braucht Android 11 und eine Displaysperre."
            else -> "Chats nur nach Fingerabdruck oder Handy-Code lesbar."
        },
        checked = enabled,
        onChange = { on ->
            if (busy || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@SwitchRow
            if (on) {
                if (supported) confirm = true
            } else {
                busy = true
                VaultKeys.disable(context, ::finished)
            }
        }
    )

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = AppSurface,
            title = { Text("Starken Schutz einschalten?", color = AppOnBackground) },
            text = {
                Text(
                    "Chats und Medien lassen sich dann nur nach Entsperren mit deiner Handy-Sperre lesen. Neue Nachrichten siehst du erst danach, und noch nicht gesendete gehen erst dann raus.\n\nWichtig: Entfernst du die Displaysperre deines Handys, sind alle Chats unwiderruflich verloren.",
                    color = AppTextMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        busy = true
                        VaultKeys.enable(context, ::finished)
                    }
                }) { Text("Einschalten", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen", color = AppTextMuted) } }
        )
    }
}

@Composable
private fun GroupLabel(text: String, color: androidx.compose.ui.graphics.Color = AppAccent) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        fontFamily = Mono,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp)
    )
}

@Composable
private fun GroupCard(border: BorderStroke = BorderStroke(1.dp, AppBorder), content: @Composable () -> Unit) {
    Surface(
        color = AppSurface,
        shape = RoundedCornerShape(16.dp),
        border = border,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) { content() }
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(color = AppDivider, modifier = Modifier.padding(start = 64.dp))
}

@Composable
private fun IconBadge(icon: ImageVector, danger: Boolean = false) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (danger) AppErrorContainer else AppSurfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (danger) AppError else AppAccent,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun RowText(title: String, subtitle: String, modifier: Modifier = Modifier, danger: Boolean = false) {
    Column(modifier = modifier) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = if (danger) AppError else MaterialTheme.colorScheme.onSurface
        )
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = AppTextMuted)
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: String? = null,
    danger: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon, danger)
        Spacer(Modifier.width(12.dp))
        RowText(title, subtitle, Modifier.weight(1f), danger)
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Text(trailing, style = MaterialTheme.typography.labelMedium, color = AppAccent, fontFamily = Mono)
        }
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon)
        Spacer(Modifier.width(12.dp))
        RowText(title, subtitle, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AppSurface,
                checkedTrackColor = AppAccent,
                uncheckedThumbColor = AppTextMuted,
                uncheckedTrackColor = AppSurfaceHigh,
                uncheckedBorderColor = AppBorder
            )
        )
    }
}

/** Zeile mit Auswahlmenü (Darstellung, Sperrzeit). */
@Composable
private fun <T> ChoiceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    value: String,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable { open = true }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBadge(icon)
            Spacer(Modifier.width(12.dp))
            RowText(title, subtitle, Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(value, style = MaterialTheme.typography.labelMedium, color = AppAccent, fontFamily = Mono)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (key, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { onSelect(key); open = false }
                )
            }
        }
    }
}

/** Zeile, die einen geheimen Wert erst nach Tippen zeigt. */
@Composable
private fun RevealRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    revealText: String,
    revealMaxLines: Int,
    onCopy: () -> Unit
) {
    var shown by remember { mutableStateOf(false) }
    Column(modifier = Modifier.animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable { shown = !shown }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBadge(icon)
            Spacer(Modifier.width(12.dp))
            RowText(title, subtitle, Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(if (shown) "Verbergen" else "Anzeigen", style = MaterialTheme.typography.labelMedium, color = AppAccent, fontFamily = Mono)
        }
        if (shown) {
            Surface(
                color = AppSurfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            ) {
                Text(
                    text = revealText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = revealMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = onCopy, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                    Text("Kopieren", color = MaterialTheme.colorScheme.onSurface)
                }
                OutlinedButton(onClick = { shown = false }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                    Text("Verbergen", color = AppTextMuted)
                }
            }
        }
    }
}

/** Zeile zum Setzen oder Entfernen der Notfall-PIN. Nur sichtbar, wenn eine App-PIN gesetzt ist. */
@Composable
private fun EmergencyPinRow() {
    val context = LocalContext.current
    var has by remember { mutableStateOf(LocalStorageManager.hasEmergencyPin(context)) }
    var showDialog by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable { showDialog = true }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(Icons.Default.Warning)
        Spacer(Modifier.width(12.dp))
        RowText("Notfall-PIN", "Löscht beim Entsperren sofort alles auf diesem Handy.", Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(
            if (has) "Gesetzt" else "Aus",
            style = MaterialTheme.typography.labelMedium,
            color = if (has) AppError else AppAccent,
            fontFamily = Mono
        )
    }

    if (showDialog) {
        var pin by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showDialog = false },
            containerColor = AppSurface,
            title = { Text("Notfall-PIN", color = MaterialTheme.colorScheme.onSurface) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Gibst du diese PIN am Sperrbildschirm ein, löscht die App sofort alle Chats, Kontakte, Medien, " +
                            "deine Aerox-ID und die Schlüssel auf diesem Handy und schließt sich ohne Hinweis. " +
                            "Das lässt sich nicht rückgängig machen. Deine Kontakte erfahren nichts davon.",
                        color = AppTextMuted, style = MaterialTheme.typography.bodySmall
                    )
                    if (!has) {
                        androidx.compose.material3.OutlinedTextField(
                            value = pin,
                            onValueChange = { v -> pin = v.filter { it.isDigit() }.take(6); error = null },
                            label = { Text("Neue Notfall-PIN") },
                            singleLine = true,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                            )
                        )
                        error?.let { Text(it, color = AppError, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            },
            confirmButton = {
                if (has) {
                    TextButton(onClick = {
                        LocalStorageManager.setEmergencyPin(context, null)
                        has = false
                        showDialog = false
                    }) { Text("Entfernen", color = AppError) }
                } else {
                    TextButton(onClick = {
                        val problem = de.devteck.aeroxchat.security.EmergencyPin.validate(
                            newPin = pin,
                            normalPinLength = LocalStorageManager.getAppPinLength(context),
                            sameAsNormalPin = pin.isNotEmpty() && LocalStorageManager.verifyAppPin(context, pin) == de.devteck.aeroxchat.security.PinRecord.Check.OK
                        )
                        if (problem != null) {
                            error = problem
                        } else {
                            LocalStorageManager.setEmergencyPin(context, pin)
                            has = true
                            showDialog = false
                        }
                    }) { Text("Speichern", color = AppAccent) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }
}

/** Zeile, die nach einer Rückfrage sofort alles löscht, ohne PIN. */
@Composable
private fun WipeNowRow() {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    ActionRow(
        icon = Icons.Default.Warning,
        title = "Jetzt alles löschen",
        subtitle = "Löscht sofort alles auf diesem Handy, ohne PIN.",
        danger = true,
        onClick = { confirm = true }
    )
    if (confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = AppSurface,
            title = { Text("Alles löschen?", color = AppError) },
            text = {
                Text(
                    "Löscht sofort alle Chats, Kontakte, Medien, deine Aerox-ID, die Schlüssel und die PIN auf diesem Handy. " +
                        "Danach ist die App wie frisch installiert. Das lässt sich nicht rückgängig machen, " +
                        "und deine Kontakte erfahren nichts davon.",
                    color = AppTextMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    de.devteck.aeroxchat.util.EmergencyWipe.wipeAndClose(context)
                }) { Text("Alles löschen", color = AppError) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("Abbrechen", color = AppTextMuted) }
            }
        )
    }
}
