package de.devteck.aeroxchat.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationManagerCompat
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.service.TrivorBackgroundService
import java.io.File
import java.io.RandomAccessFile

/**
 * Löscht alles, was die App auf diesem Handy hält: Schlüssel, Aerox-ID, Chats, Kontakte, Medien,
 * Einstellungen und PIN. Danach sieht die App aus wie frisch installiert.
 *
 * Reihenfolge: zuerst die Schlüssel (sofort, dann sind alle verschlüsselten Dateien unlesbar),
 * danach die Dateien selbst. Kontakte werden nicht benachrichtigt.
 */
object EmergencyWipe {

    /** Schritt 1, schnell und ohne Dateizugriff auf große Mengen: Schlüssel und Dienst. */
    fun destroyKeys(context: Context) {
        val app = context.applicationContext
        try { app.stopService(Intent(app, TrivorBackgroundService::class.java)) } catch (_: Exception) {}
        de.devteck.aeroxchat.service.Wake.cancel(app)
        try { de.devteck.aeroxchat.call.Calls.abort(app) } catch (_: Exception) {}
        de.devteck.aeroxchat.tor.Tor.kill(app)
        try { SecureFileStore.deleteKey() } catch (_: Exception) {}
        try { de.devteck.aeroxchat.crypto.Vault.forget(); de.devteck.aeroxchat.crypto.VaultKeys.deleteKey() } catch (_: Exception) {}
        de.devteck.aeroxchat.security.PinKey.deleteKey()
        try { CryptoManager.deleteIdentity(app) } catch (_: Exception) {}
        try { NotificationManagerCompat.from(app).cancelAll() } catch (_: Exception) {}
        LocalStorageManager.invalidateCache()
    }

    /** Schritt 2: Dateien überschreiben und löschen, Einstellungen leeren. */
    fun wipeFiles(context: Context) {
        val app = context.applicationContext
        listOf(app.filesDir, app.cacheDir, app.codeCacheDir, app.externalCacheDir).forEach { dir ->
            if (dir != null) wipeDirectory(dir)
        }
        try { wipeDirectory(de.devteck.aeroxchat.tor.TorNode.dir(app)) } catch (_: Exception) {}
        listOf("trivor_profile_prefs", "trivor_sec_prefs").forEach { name ->
            try { app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() } catch (_: Exception) {}
            try { app.deleteSharedPreferences(name) } catch (_: Exception) {}
        }
        AppSettings.reset()
    }

    /** Sucht die Activity hinter einem (evtl. mehrfach verpackten) Kontext. */
    fun findActivity(context: Context): Activity? {
        var c: Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    /** Beendet nur die App (ohne zu löschen), wenn die Löschung schon gelaufen ist. */
    fun closeApp(context: Context) {
        findActivity(context)?.finishAndRemoveTask()
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
    }

    /** Alles löschen und die App beenden. Das Aufräumen der Dateien läuft im Hintergrund weiter. */
    fun wipeAndClose(context: Context) {
        val app = context.applicationContext
        destroyKeys(app)
        findActivity(context)?.finishAndRemoveTask()
        Thread {
            try { wipeFiles(app) } catch (_: Throwable) {}
            // Prozess beenden, damit nichts aus dem Speicher übrig bleibt.
            Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
        }.start()
    }

    private fun wipeDirectory(dir: File) {
        dir.listFiles()?.forEach { f ->
            if (f.isDirectory) {
                wipeDirectory(f)
                try { f.delete() } catch (_: Exception) {}
            } else {
                overwriteAndDelete(f)
            }
        }
    }

    /** Überschreibt in kleinen Blöcken (kein Speicherbedarf in Dateigröße) und löscht die Datei. */
    private fun overwriteAndDelete(file: File) {
        try {
            val length = file.length()
            if (length > 0) {
                RandomAccessFile(file, "rw").use { raf ->
                    val zeros = ByteArray(64 * 1024)
                    var left = length
                    while (left > 0) {
                        val n = minOf(left, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, n)
                        left -= n
                    }
                    raf.fd.sync()
                }
            }
        } catch (_: Exception) {
        }
        try { file.delete() } catch (_: Exception) {}
    }
}
