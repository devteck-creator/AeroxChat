package de.devteck.aeroxchat.call

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import de.devteck.aeroxchat.security.AppLockState
import de.devteck.aeroxchat.ui.components.AppAvatar
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.AppSettings
import kotlinx.coroutines.delay

/** Bildschirm eines Anrufs. Erscheint auch über dem Sperrbildschirm und bei gesperrter App, zeigt aber nie Chats. */
class CallActivity : ComponentActivity() {
    private var acceptWanted = false
    private var nearEar: PowerManager.WakeLock? = null

    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Calls.accept() else Toast.makeText(this, "Ohne Mikrofon-Berechtigung geht kein Anruf", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.load(this)
        if (Calls.ui.value == null) return finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else @Suppress("DEPRECATION") {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        if (AppSettings.values.screenshotProtection) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Fremde Apps sollen sich nicht über die Knöpfe legen können.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        val power = getSystemService(PowerManager::class.java)
        if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            nearEar = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "aeroxchat:ohr").apply { setReferenceCounted(false) }
        }
        if (savedInstanceState == null) take(intent)
        enableEdgeToEdge()
        setContent {
            TrivorTheme {
                val ui by Calls.ui.collectAsState()
                val now = ui
                LaunchedEffect(now == null) { if (now == null) finish() }
                val talking = now != null && now.phase != Calls.Phase.INCOMING && now.phase != Calls.Phase.ENDED
                LaunchedEffect(talking, now?.route) { ear(talking && now?.route == CallRoute.EARPIECE) }
                LaunchedEffect(now?.phase == Calls.Phase.INCOMING) {
                    if (now?.phase == Calls.Phase.INCOMING) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                if (now != null) CallScreen(now, showName(), ::accept)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        acceptWanted = intent?.getBooleanExtra(ACCEPT, false) == true && intent.getStringExtra(CallReceiver.CALL) == Calls.ui.value?.callId
    }

    override fun onResume() {
        super.onResume()
        // Erst wenn der Bildschirm zu sehen ist, erlaubt Android das Mikrofon.
        if (acceptWanted) {
            acceptWanted = false
            accept()
        }
    }

    private fun accept() {
        if (Calls.ui.value?.phase != Calls.Phase.INCOMING) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) Calls.accept()
        else askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    /** Sind Namen in Benachrichtigungen verborgen, steht bei gesperrtem Handy oder gesperrter App auch hier keiner. */
    private fun showName(): Boolean = !AppSettings.values.hideNotificationNames ||
        (AppLockState.unlocked && !getSystemService(KeyguardManager::class.java).isKeyguardLocked)

    private fun ear(on: Boolean) {
        val lock = nearEar ?: return
        if (on && !lock.isHeld) lock.acquire(4 * 60 * 60_000L)
        if (!on && lock.isHeld) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }

    override fun onStart() {
        super.onStart()
        val ui = Calls.ui.value ?: return
        ear(ui.phase != Calls.Phase.INCOMING && ui.phase != Calls.Phase.ENDED && ui.route == CallRoute.EARPIECE)
    }

    override fun onStop() {
        super.onStop()
        // Liegt das Handy am Ohr, ist der Bildschirm nur aus. Sonst benutzt der Nutzer gerade eine andere App.
        if (getSystemService(PowerManager::class.java).isInteractive) ear(false)
    }

    override fun onDestroy() {
        ear(false)
        super.onDestroy()
    }

    companion object {
        const val ACCEPT = "accept"

        fun open(context: Context) = context.startActivity(Intent(context, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun CallScreen(ui: Calls.Ui, showName: Boolean, onAccept: () -> Unit) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(ui.since) { while (ui.since > 0L) { now = SystemClock.elapsedRealtime(); delay(500) } }
    val status = when (ui.phase) {
        Calls.Phase.PREPARING -> "Sicherer Weg wird aufgebaut …"
        Calls.Phase.CALLING -> "Wird angerufen …"
        Calls.Phase.RINGING -> "Es klingelt …"
        Calls.Phase.INCOMING -> "Eingehender Anruf"
        Calls.Phase.CONNECTING -> "Wird verbunden …"
        Calls.Phase.ACTIVE -> CallResult.duration((now - ui.since) / 1000)
        Calls.Phase.RECONNECTING -> "Verbindung wird wiederhergestellt …"
        Calls.Phase.ENDED -> ui.note
    }
    val hint = when {
        ui.phase != Calls.Phase.ACTIVE -> ""
        ui.held -> "Gehalten, ein anderer Anruf läuft"
        ui.peerMuted -> "Die andere Seite ist stumm"
        else -> ""
    }
    Column(
        modifier = Modifier.fillMaxSize().background(AppBackground).safeDrawingPadding().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.padding(top = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            val tint = if (ui.checked) AppSuccess else AppWarning
            Icon(if (ui.checked) Icons.Default.VerifiedUser else Icons.Default.Lock, null, tint = tint, modifier = Modifier.size(15.dp))
            Text(
                (if (ui.checked) "Verschlüsselt und geprüft" else "Verschlüsselt, noch nicht geprüft") + when (ui.viaServer) {
                    true -> " · über den Server"
                    false -> " · über Tor"
                    null -> ""
                },
                color = tint, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp)
            )
        }
        Spacer(Modifier.weight(0.8f))
        AppAvatar(name = if (showName) ui.name else "AeroxChat", avatarPath = if (showName) ui.avatarPath else null, size = 132.dp, colorKey = if (showName) ui.contactId else "")
        Text(
            if (showName) ui.name else "AeroxChat", color = AppOnBackground, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 24.dp)
        )
        Text(status, color = AppTextMuted, fontSize = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        Text(hint, color = AppWarning, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(bottom = 44.dp).heightIn(min = 112.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            when (ui.phase) {
                Calls.Phase.INCOMING -> {
                    RoundButton(Icons.Default.CallEnd, "Ablehnen", AppError, AppOnError) { Calls.hangUp() }
                    RoundButton(Icons.Default.Call, "Annehmen", AppSuccess, AppOnError, onClick = onAccept)
                }
                Calls.Phase.ENDED -> Unit
                else -> {
                    RoundButton(
                        Icons.Default.MicOff, if (ui.muted) "Stumm an" else "Stumm",
                        if (ui.muted) AppAccentFill else AppSurfaceHigh, if (ui.muted) AppOnAccent else AppOnBackground
                    ) { Calls.setMuted(!ui.muted) }
                    RoundButton(Icons.Default.CallEnd, "Auflegen", AppError, AppOnError) { Calls.hangUp() }
                    RouteButton(ui)
                }
            }
        }
    }
}

/** Mit nur zwei Möglichkeiten schaltet er um, sonst öffnet er eine Auswahl. */
@Composable
private fun RouteButton(ui: Calls.Ui) {
    var open by remember { mutableStateOf(false) }
    val icon = { r: CallRoute ->
        when (r) {
            CallRoute.EARPIECE -> Icons.Default.PhoneInTalk
            CallRoute.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp
            CallRoute.WIRED -> Icons.Default.Headset
            CallRoute.BLUETOOTH -> Icons.Default.Bluetooth
        }
    }
    val simple = ui.routes.size <= 2
    val on = ui.route == CallRoute.SPEAKER
    Box {
        RoundButton(
            if (simple) icon(CallRoute.SPEAKER) else icon(ui.route), if (simple) (if (on) "Lautsprecher an" else "Lautsprecher") else ui.route.label,
            if (on) AppAccentFill else AppSurfaceHigh, if (on) AppOnAccent else AppOnBackground
        ) {
            if (simple) ui.routes.firstOrNull { it != ui.route }?.let(Calls::choose) else open = true
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = AppSurfaceVariant) {
            ui.routes.forEach { r ->
                DropdownMenuItem(
                    text = { Text(r.label, color = if (r == ui.route) AppAccent else AppOnBackground) },
                    leadingIcon = { Icon(icon(r), null, tint = if (r == ui.route) AppAccent else AppOnBackground) },
                    onClick = { open = false; Calls.choose(r) }
                )
            }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, fill: Color, content: Color, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    // Auch die Beschriftung reagiert.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(104.dp).clickable(interactionSource = touch, indication = null, role = Role.Button, onClick = onClick)
    ) {
        Box(
            Modifier.size(70.dp).clip(CircleShape).background(fill).indication(touch, ripple()),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(30.dp)) }
        Text(label, color = AppOnBackground, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.padding(top = 9.dp))
    }
}
