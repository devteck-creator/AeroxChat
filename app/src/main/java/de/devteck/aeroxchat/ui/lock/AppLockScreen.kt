package de.devteck.aeroxchat.ui.lock

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.security.PinRecord
import de.devteck.aeroxchat.ui.theme.*
import de.devteck.aeroxchat.util.LocalStorageManager
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

@Composable
fun AppLockScreen(
    pinLength: Int,
    verifyPin: (String) -> PinRecord.Check,
    onUnlocked: () -> Unit,
    /** Prüft, ob die Eingabe die Notfall-PIN ist. Dann wird [onEmergency] aufgerufen statt zu entsperren. */
    isEmergencyPin: (String) -> PinRecord.Check = { PinRecord.Check.WRONG },
    onEmergency: () -> Unit = {}
) {
    val context = LocalContext.current
    var enteredPin by remember { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var wrongAttempts by remember { mutableIntStateOf(LocalStorageManager.getWrongPinAttempts(context)) }
    var lockoutUntil by remember { mutableLongStateOf(LocalStorageManager.getLockoutUntil(context)) }
    var remainingSeconds by remember { mutableLongStateOf(0L) }
    var showWipeDialog by remember { mutableStateOf(false) }
    var wipeDone by remember { mutableStateOf(false) }

    LaunchedEffect(lockoutUntil) {
        while (true) {
            val now = System.currentTimeMillis()
            remainingSeconds = if (now < lockoutUntil) {
                (lockoutUntil - now) / 1000
            } else {
                0L
            }
            delay(1.seconds)
        }
    }

    if (showWipeDialog) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = AppSurface,
            title = { Text("Sicherheits-Reset", color = AppError, fontWeight = FontWeight.Bold) },
            text = { Text("Es wurde 7 Mal die falsche PIN eingegeben. Zum Schutz deiner Privatsphäre wurden alle Chats, Schlüssel und deine Aerox-ID dauerhaft gelöscht. Deine Kontakte wurden nicht benachrichtigt.", color = AppTextMuted) },
            confirmButton = {
                Button(
                    onClick = { de.devteck.aeroxchat.util.EmergencyWipe.closeApp(context) },
                    enabled = wipeDone,
                    colors = ButtonDefaults.buttonColors(containerColor = AppError)
                ) { Text(if (wipeDone) "OK" else "Wird gelöscht …", color = de.devteck.aeroxchat.ui.theme.AppOnError, fontWeight = FontWeight.Bold) }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                color = AppSurfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Gesperrt",
                        tint = AppAccent,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "AeroxChat gesperrt",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Gib deine PIN ein, um fortzufahren",
                fontSize = 14.sp,
                color = AppTextMuted
            )

            Spacer(modifier = Modifier.height(32.dp))

            // PIN Dots Indicator (4 to 6 dots)
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val maxDigits = maxOf(4, pinLength)
                for (i in 0 until maxDigits) {
                    val isFilled = i < enteredPin.length
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isFilled) AppAccent else AppSurfaceVariant)
                            .border(1.dp, if (isFilled) AppAccent else AppBorder, RoundedCornerShape(12.dp))
                    )
                }
            }

            if (remainingSeconds > 0) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Zu viele Fehlversuche ($wrongAttempts/7).\nBitte warte ${remainingSeconds}s.",
                    fontSize = 13.sp,
                    color = AppError,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            } else if (unavailable) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Die PIN lässt sich gerade nicht prüfen. Das zählt nicht als Fehlversuch. Hilft es nicht, starte dein Handy neu.",
                    fontSize = 13.sp,
                    color = AppError,
                    textAlign = TextAlign.Center
                )
            } else if (showError) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Falsche PIN. Versuch $wrongAttempts von 7.",
                    fontSize = 13.sp,
                    color = AppError,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.height(48.dp))

            // Numeric Keypad
            val buttons = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("", "0", "BACK")
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                buttons.forEach { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        row.forEach { label ->
                            if (label.isBlank()) {
                                Spacer(modifier = Modifier.size(68.dp))
                            } else if (label == "BACK") {
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppSurface)
                                        .clickable(enabled = remainingSeconds == 0L) {
                                            if (remainingSeconds == 0L && enteredPin.isNotEmpty()) {
                                                enteredPin = enteredPin.dropLast(1)
                                                showError = false
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                                        contentDescription = "Löschen",
                                        tint = if (remainingSeconds == 0L) MaterialTheme.colorScheme.onSurface else AppTextMuted,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppSurface)
                                        .clickable(enabled = remainingSeconds == 0L) {
                                            if (remainingSeconds == 0L && enteredPin.length < 6) {
                                                enteredPin += label
                                                showError = false
                                                unavailable = false
                                                val full = enteredPin.length >= pinLength
                                                val normal = if (full) verifyPin(enteredPin) else PinRecord.Check.WRONG
                                                val emergency = if (full && normal == PinRecord.Check.WRONG) isEmergencyPin(enteredPin) else PinRecord.Check.WRONG
                                                if (normal == PinRecord.Check.OK) {
                                                    LocalStorageManager.setWrongPinAttempts(context, 0)
                                                    LocalStorageManager.setLockoutUntil(context, 0L)
                                                    onUnlocked()
                                                } else if (emergency == PinRecord.Check.OK) {
                                                    // Kein Hinweis, kein Zähler: die App schließt sich einfach.
                                                    onEmergency()
                                                } else if (normal == PinRecord.Check.UNAVAILABLE || emergency == PinRecord.Check.UNAVAILABLE) {
                                                    // Der Keystore antwortet nicht: Nie als Fehlversuch zählen, sonst löscht sich die App von selbst.
                                                    unavailable = true
                                                    enteredPin = ""
                                                } else if (full) {
                                                    val newAttempts = wrongAttempts + 1
                                                    wrongAttempts = newAttempts
                                                    LocalStorageManager.setWrongPinAttempts(context, newAttempts)

                                                    if (de.devteck.aeroxchat.security.PinAttemptPolicy.shouldWipe(newAttempts)) {
                                                        // Alles löschen wie beim Notfall-Knopf: erst die Schlüssel, dann die Dateien.
                                                        de.devteck.aeroxchat.util.EmergencyWipe.destroyKeys(context)
                                                        showWipeDialog = true
                                                        val app = context.applicationContext
                                                        Thread {
                                                            try { de.devteck.aeroxchat.util.EmergencyWipe.wipeFiles(app) } catch (_: Throwable) {}
                                                            android.os.Handler(android.os.Looper.getMainLooper()).post { wipeDone = true }
                                                        }.start()
                                                    } else {
                                                        val cooldownSecs = de.devteck.aeroxchat.security.PinAttemptPolicy.cooldownSeconds(newAttempts)
                                                        if (cooldownSecs > 0L) {
                                                            val until = System.currentTimeMillis() + (cooldownSecs * 1000L)
                                                            lockoutUntil = until
                                                            LocalStorageManager.setLockoutUntil(context, until)
                                                        }
                                                        showError = true
                                                        enteredPin = ""
                                                    }
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                                 fontSize = 24.sp,
                                                 fontWeight = FontWeight.Bold,
                                                 color = if (remainingSeconds == 0L) MaterialTheme.colorScheme.onSurface else AppTextMuted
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
