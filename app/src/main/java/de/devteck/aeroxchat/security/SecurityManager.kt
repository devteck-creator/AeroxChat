package de.devteck.aeroxchat.security

import android.content.Context
import android.os.Debug
import java.io.File

object SecurityManager {

    /**
     * Checks if the device is rooted by looking for common su binaries.
     */
    fun isDeviceRooted(): Boolean {
        return checkRootBinaries()
    }

    private fun checkRootBinaries(): Boolean {
        val paths = arrayOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/fullsu",
            "/bin/su",
            "/xbin/su",
            "/sbin/magisk",
            "/system/bin/.ext/.su",
            "/system/usr/we-root/su",
            "/system/xbin/mu",
            "/su/bin/su"
        )
        for (path in paths) {
            try {
                if (File(path).exists()) return true
            } catch (_: Exception) {}
        }
        return false
    }

    /**
     * Checks if a debugger is actively attached.
     */
    @Suppress("UNUSED_PARAMETER")
    fun isDebuggerAttached(context: Context): Boolean {
        return Debug.isDebuggerConnected() || Debug.waitingForDebugger()
    }

    /**
     * Performs a security check on app startup.
     * Returns true if root or active debugger is detected.
     */
    fun isDeviceCompromised(context: Context): Boolean {
        return isDeviceRooted() || isDebuggerAttached(context)
    }
}
