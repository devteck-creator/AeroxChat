package de.devteck.aeroxchat.crypto

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Base64
import javax.crypto.SecretKey

class VaultLockedException : IllegalStateException("Tresor gesperrt")

/**
 * "Starker Schutz": Chats, Medien und eigene Empfangsschlüssel werden mit einem Datenschlüssel verschlüsselt,
 * der nur nach Entsperren mit der Handy-Sperre im Arbeitsspeicher liegt (siehe [VaultKeys]).
 *
 * Gesperrt kann die App diese Dateien weder lesen noch schreiben. Eingehende Nachrichten werden dann
 * unverändert (weiterhin Ende-zu-Ende-verschlüsselt) abgelegt, siehe [de.devteck.aeroxchat.util.Inbox].
 *
 * Ob der Schutz an ist, zeigt die Datei [KEY_FILE] im Datenordner. Ohne Android-Abhängigkeit testbar.
 */
object Vault {
    const val KEY_FILE = "trivor_vault.json"
    val MAGIC = byteArrayOf(0x41, 0x58, 0x56, 0x31) // "AXV1"

    /** Mindestens so lange bleibt der Tresor nach dem Verlassen offen, damit Kamera und Dateiauswahl nicht ins Leere laufen. */
    private const val MIN_GRACE_MS = 60_000L
    private const val SEALED = "AXV:"

    @Volatile
    private var awaitingResult = false

    @Volatile
    private var key: SecretKey? = null

    @Volatile
    private var backgroundedAt = 0L

    private val _open = MutableStateFlow(false)
    /** Ändert sich beim Öffnen und Sperren, damit die Oberfläche reagieren kann. */
    val open: StateFlow<Boolean> = _open

    /** Wird gehalten, während eine eingehende Nachricht verarbeitet wird: Dann darf nicht gesperrt werden. */
    val gate = Any()

    /** Zum Aufräumen beim Sperren (Zwischenspeicher leeren), von der App gesetzt. */
    @Volatile
    var onLock: () -> Unit = {}

    val box = AesGcmBox({ key ?: throw VaultLockedException() }, MAGIC)

    fun isEnabled(dir: File): Boolean = File(dir, KEY_FILE).exists()

    fun isLocked(dir: File): Boolean = key == null && isEnabled(dir)

    /** Diese Dateien gehören in den Tresor. Kontakte, Einstellungen und Avatare braucht der Dienst auch gesperrt. */
    fun isVaultFile(name: String): Boolean =
        name.startsWith("trivor_chat_") || name.startsWith("media_") ||
            name == "trivor_prekeys.json" || name == "trivor_enckey.json" ||
            name.startsWith(FileBlobs.PREFIX) ||
            // Unbestätigte Nachrichten mit ihrem Schlüssel. Die Beschreibung daneben (.json) bleibt lesbar.
            (name.startsWith("trivor_unacked_") && name.endsWith(".msg"))

    fun protects(file: File): Boolean {
        val dir = file.parentFile ?: return false
        return isVaultFile(file.name) && isEnabled(dir)
    }

    fun unlockWith(dataKey: SecretKey) {
        key = dataKey
        backgroundedAt = 0L
        _open.value = true
    }

    fun lock() {
        synchronized(gate) {
            if (key == null) return
            key = null
            _open.value = false
            onLock()
        }
    }

    private fun now(): Long = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { System.currentTimeMillis() }

    fun onBackground(at: Long = now()) {
        backgroundedAt = at
    }

    /** Sperrt, wenn die App lange genug im Hintergrund war. */
    fun lockIfDue(relockAfterMs: Long, at: Long = now()) {
        val since = backgroundedAt
        val grace = if (awaitingResult) de.devteck.aeroxchat.security.AppLockState.AWAIT_RESULT_MS else MIN_GRACE_MS
        if (since > 0L && at - since >= maxOf(relockAfterMs, grace)) lock()
    }

    fun onForeground(relockAfterMs: Long, at: Long = now()) {
        lockIfDue(relockAfterMs, at)
        backgroundedAt = 0L
        awaitingResult = false
    }

    /** Kamera oder Dateiauswahl ist offen: Sperren würde die Aufnahme löschen und das Ergebnis verlieren. */
    fun expectResult() {
        awaitingResult = true
    }

    /** Für kurze Texte in Dateien, die nicht im Tresor liegen (Nachrichtenvorschau in der Kontaktliste). */
    fun sealText(dir: File, text: String): String {
        if (text.isEmpty() || text.startsWith(SEALED) || !isEnabled(dir)) return text
        return if (key == null) "" else SEALED + Base64.getEncoder().encodeToString(box.encrypt(text.toByteArray(Charsets.UTF_8)))
    }

    /** Gesperrt bleibt der Wert unverändert, damit er beim Speichern nicht verloren geht. */
    fun openText(text: String): String {
        if (!text.startsWith(SEALED) || key == null) return text
        return try {
            String(box.decrypt(Base64.getDecoder().decode(text.removePrefix(SEALED))), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun vaultFiles(dir: File): List<File> =
        dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") && isVaultFile(it.name) }.orEmpty()

    /**
     * Stellt alle Tresor-Dateien um: [intoVault] = true beim Einschalten, false beim Ausschalten.
     * Jede Datei wird erst ersetzt, wenn die neue Fassung sich wieder identisch entschlüsseln lässt.
     * Gemischte Zustände (Abbruch mittendrin) bleiben lesbar. Gibt die Zahl der Fehlschläge zurück.
     */
    fun convertAll(dir: File, intoVault: Boolean): Int {
        var failed = 0
        for (file in vaultFiles(dir)) {
            try {
                if (!SecureFileStore.convert(file, intoVault)) failed++
            } catch (_: Exception) {
                failed++
            }
        }
        return failed
    }

    /** Wenn der Schlüssel unwiderruflich weg ist: unlesbare Dateien und den Schutz entfernen. */
    fun discard(dir: File) {
        vaultFiles(dir).forEach { it.delete() }
        File(dir, KEY_FILE).delete()
        key = null
        _open.value = false
    }

    /** Beim Löschen aller Daten: Schlüssel vergessen. */
    fun forget() {
        key = null
        backgroundedAt = 0L
        awaitingResult = false
        _open.value = false
    }
}
