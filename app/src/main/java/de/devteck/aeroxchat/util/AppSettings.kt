package de.devteck.aeroxchat.util

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.tor.BridgeMode
import de.devteck.aeroxchat.tor.Bridges
import org.json.JSONObject
import java.io.File

/** Einstellungen, die der Nutzer selbst wählt. Liegen verschlüsselt auf dem Gerät. */
object AppSettings {

    data class Values(
        /** Blockiert Screenshots, Bildschirmaufnahmen und die Vorschau im App-Wechsler (bisher immer an). */
        val screenshotProtection: Boolean = true,
        /** Zeit im Hintergrund, nach der die App wieder die PIN verlangt. 0 = sofort. */
        val lockDelayMs: Long = DEFAULT_LOCK_DELAY_MS,
        /** Benachrichtigungen nennen den Absender nicht. */
        val hideNotificationNames: Boolean = false,
        /** Verborgene Nachrichten gehen über Tor hinaus, der Server sieht die IP-Adresse dabei nicht. */
        val sendViaTor: Boolean = true,
        /** Auch Empfangen und Anmelden laufen über Tor. Setzt [sendViaTor] voraus, sonst zeigte das Senden die IP-Adresse doch. */
        val receiveViaTor: Boolean = false,
        /**
         * Anrufe laufen über den eigenen Server, wenn der Kontakt das auch eingeschaltet hat. Der Server sieht dabei die IP-Adresse.
         * Deshalb nie zusammen mit [receiveViaTor].
         */
        val callsViaServer: Boolean = false,
        /** Wie Tor mit Sperren im Netz umgeht. */
        val bridgeMode: BridgeMode = BridgeMode.AUTO,
        /** Selbst eingetragene Bridges, nur bei [BridgeMode.OWN] benutzt. */
        val ownBridges: List<String> = emptyList(),
        /** Die Frage nach der Ausnahme vom Akku-Sparen erscheint nur einmal von selbst. */
        val batteryAsked: Boolean = false,
        val lockedCallAsked: Boolean = false,
        /** Darstellung: 0 = wie das System, 1 = hell, 2 = dunkel. */
        val themeMode: Int = THEME_DARK
    ) {
        /** Wer Tor ausschaltet, telefoniert auch ohne Tor. Der Dialog davor sagt das. */
        fun withSendViaTor(on: Boolean) = copy(sendViaTor = on, receiveViaTor = receiveViaTor && on, callsViaServer = !on)
        fun withReceiveViaTor(on: Boolean) = copy(sendViaTor = sendViaTor || on, receiveViaTor = on, callsViaServer = callsViaServer && !on)
        fun withCallsViaServer(on: Boolean) = copy(callsViaServer = on && !receiveViaTor)
    }

    const val THEME_SYSTEM = 0
    const val THEME_LIGHT = 1
    const val THEME_DARK = 2
    const val DEFAULT_LOCK_DELAY_MS = 30_000L
    val LOCK_DELAY_OPTIONS = listOf(0L, 30_000L, 60_000L, 300_000L)
    private const val FILE_NAME = "trivor_settings.json"

    var values by mutableStateOf(Values())
        private set

    fun themeLabel(mode: Int): String = when (mode) {
        THEME_SYSTEM -> "Wie das System"
        THEME_LIGHT -> "Hell"
        else -> "Dunkel"
    }

    fun isDark(mode: Int, systemDark: Boolean): Boolean = when (mode) {
        THEME_SYSTEM -> systemDark
        THEME_LIGHT -> false
        else -> true
    }

    fun lockDelayLabel(ms: Long): String = when (ms) {
        0L -> "Sofort"
        30_000L -> "Nach 30 Sekunden"
        60_000L -> "Nach 1 Minute"
        300_000L -> "Nach 5 Minuten"
        else -> "Nach ${ms / 1000} Sekunden"
    }

    fun toJson(v: Values): String = JSONObject().apply {
        put("v", 1)
        put("screenshotProtection", v.screenshotProtection)
        put("lockDelayMs", v.lockDelayMs)
        put("hideNotificationNames", v.hideNotificationNames)
        put("sendViaTor", v.sendViaTor)
        put("receiveViaTor", v.receiveViaTor)
        put("callsViaServer", v.callsViaServer)
        put("bridgeMode", v.bridgeMode.name)
        put("ownBridges", v.ownBridges.joinToString("\n"))
        put("batteryAsked", v.batteryAsked)
        put("lockedCallAsked", v.lockedCallAsked)
        put("themeMode", v.themeMode)
    }.toString()

    /** Liest Einstellungen. Unbekannte oder ungültige Werte fallen auf den Standard zurück. */
    fun fromJson(json: String): Values {
        val o = JSONObject(json)
        val delay = o.optLong("lockDelayMs", DEFAULT_LOCK_DELAY_MS)
        val own = o.optString("ownBridges").lines().mapNotNull(Bridges::parse)
        // Steht dort etwas Unbekanntes, geht Tor im Zweifel nie direkt ins Netz.
        val mode = o.optString("bridgeMode").let { name -> if (name.isEmpty()) BridgeMode.AUTO else BridgeMode.entries.find { it.name == name } ?: BridgeMode.ALWAYS }
        return Values(
            screenshotProtection = o.optBoolean("screenshotProtection", true),
            lockDelayMs = if (delay in LOCK_DELAY_OPTIONS) delay else DEFAULT_LOCK_DELAY_MS,
            hideNotificationNames = o.optBoolean("hideNotificationNames", false),
            sendViaTor = o.optBoolean("sendViaTor", true) || o.optBoolean("receiveViaTor", false),
            receiveViaTor = o.optBoolean("receiveViaTor", false),
            callsViaServer = o.optBoolean("callsViaServer", false) && !o.optBoolean("receiveViaTor", false),
            bridgeMode = if (mode == BridgeMode.OWN && own.isEmpty()) BridgeMode.ALWAYS else mode,
            ownBridges = own,
            batteryAsked = o.optBoolean("batteryAsked", false),
            lockedCallAsked = o.optBoolean("lockedCallAsked", false),
            themeMode = o.optInt("themeMode", THEME_DARK).let { if (it in THEME_SYSTEM..THEME_DARK) it else THEME_DARK }
        )
    }

    /** Setzt die Einstellungen im Speicher zurück (nach dem Notfall-Löschen). */
    fun reset() {
        values = Values()
    }

    fun load(context: Context) {
        val f = File(context.applicationContext.filesDir, FILE_NAME)
        values = try {
            if (f.exists()) fromJson(SecureFileStore.readText(f)) else Values()
        } catch (_: Exception) {
            // Unlesbar: Ob der Empfang über Tor eingeschaltet war, ist unbekannt. Im Zweifel nie von selbst direkt verbinden.
            Values(receiveViaTor = true, bridgeMode = BridgeMode.ALWAYS)
        }
        de.devteck.aeroxchat.security.AppLockState.relockAfterMs = values.lockDelayMs
    }

    fun update(context: Context, transform: (Values) -> Values) {
        val next = transform(values)
        values = next
        de.devteck.aeroxchat.security.AppLockState.relockAfterMs = next.lockDelayMs
        try {
            SecureFileStore.writeText(File(context.applicationContext.filesDir, FILE_NAME), toJson(next), durable = true)
        } catch (e: Exception) {
            android.util.Log.e("AppSettings", "Speichern fehlgeschlagen: ${e.javaClass.simpleName}")
        }
    }
}
