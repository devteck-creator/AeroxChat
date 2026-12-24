package de.devteck.aeroxchat.tor

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.torproject.jni.TorService
import java.io.File
import kotlin.concurrent.thread

/**
 * Tor in einem eigenen Prozess (siehe Manifest): Ein Fehler darin beendet nicht die App und kommt nicht an Schlüssel, die
 * gerade offen im Speicher der App liegen.
 *
 * Tor nimmt Verbindungen nur über eine Datei im privaten Ordner der App an. Der übliche Anschluss auf 127.0.0.1 wäre für
 * jede andere App auf dem Handy benutzbar.
 */
class TorNode : TorService() {

    override fun onCreate() {
        getTorrc(this).apply { parentFile?.mkdirs() }.writeText(CONFIG)
        super.onCreate()
        thread(name = "tor-socket") { openSocket() }
    }

    /** Erst nach dem Start: Mit einem solchen Eintrag in der Startdatei kommt die Bibliothek nicht zurecht. */
    private fun openSocket() {
        val end = SystemClock.elapsedRealtime() + START_MS
        while (SystemClock.elapsedRealtime() < end) {
            val control = torControlConnection
            if (control != null && getSocksPort() == 0 && getHttpTunnelPort() == 0) {
                try {
                    control.setConf("SOCKSPort", "unix:" + socketFile(this).absolutePath)
                    return
                } catch (_: Exception) {
                    break
                }
            }
            Thread.sleep(50)
        }
        Process.killProcess(Process.myPid()) // Android startet den Dienst neu, solange die App ihn braucht.
    }

    override fun onDestroy() {
        super.onDestroy()
        // Die Bibliothek merkt sich Zustände im Prozess: jedes Mal frisch beginnen.
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 1_000)
    }

    companion object {
        private const val START_MS = 30_000L
        private const val DIR = "TorService" // von der Bibliothek vorgegeben

        private const val CONFIG = "ClientOnly 1\nSOCKSPort 0\nHTTPTunnelPort 0\nAvoidDiskWrites 1\nSafeLogging 1\n" +
            "ClientUseIPv6 1\nDormantCanceledByStartup 1\n"

        fun dir(context: Context): File = context.getDir(DIR, Context.MODE_PRIVATE)

        fun socketFile(context: Context): File = File(dir(context), "data/socks")
    }
}
