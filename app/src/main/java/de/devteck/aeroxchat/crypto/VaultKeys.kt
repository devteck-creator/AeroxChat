package de.devteck.aeroxchat.crypto

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import de.devteck.aeroxchat.util.LocalStorageManager
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android-Teil des Tresors: Der Datenschlüssel liegt mit einem Keystore-Schlüssel verpackt in [Vault.KEY_FILE].
 * Der Keystore gibt diesen Schlüssel nur nach Fingerabdruck oder Geräte-Code frei, jedes Mal neu; die Hardware
 * bremst Fehlversuche. Wird die Displaysperre entfernt, vernichtet Android den Schlüssel endgültig.
 */
object VaultKeys {
    private const val ALIAS = "aerox_vault_kek_v1"
    private const val KEYSTORE = "AndroidKeyStore"

    enum class Result { OK, CANCELLED, KEY_LOST, FAILED }

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    fun deleteKey() {
        try {
            val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        } catch (_: Exception) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun createKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build()
        )
        return gen.generateKey()
    }

    private fun storedKey(): SecretKey? =
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    @RequiresApi(Build.VERSION_CODES.R)
    private fun prompt(context: Context, title: String, cipher: Cipher, done: (Cipher?, Result) -> Unit) {
        BiometricPrompt.Builder(context)
            .setTitle(title)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
            .authenticate(
                BiometricPrompt.CryptoObject(cipher),
                CancellationSignal(),
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        done(result.cryptoObject?.cipher, Result.OK)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        done(null, Result.CANCELLED)
                    }
                }
            )
    }

    /** Während des Umschlüsselns darf niemand sonst schreiben (Reihenfolge der Sperren wie beim Empfangen). */
    private fun <T> exclusive(block: () -> T): T =
        synchronized(Vault.gate) { synchronized(E2ee) { synchronized(LocalStorageManager) { block() } } }

    private fun background(context: Context, done: (Result) -> Unit, work: () -> Result) {
        val main = context.mainExecutor
        Thread {
            val result = work()
            main.execute { done(result) }
        }.start()
    }

    /** Fragt die Handy-Sperre ab und öffnet den Tresor. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun unlock(context: Context, done: (Result) -> Unit) {
        val cipher: Cipher
        val wrapped: ByteArray
        try {
            val dir = context.applicationContext.filesDir
            val o = JSONObject(SecureFileStore.readText(File(dir, Vault.KEY_FILE)))
            wrapped = Base64.getDecoder().decode(o.getString("wrapped"))
            val key = storedKey() ?: return done(Result.KEY_LOST)
            cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.getDecoder().decode(o.getString("iv"))))
        } catch (_: KeyPermanentlyInvalidatedException) {
            return done(Result.KEY_LOST)
        } catch (_: Exception) {
            return done(Result.FAILED)
        }
        prompt(context, "AeroxChat entsperren", cipher) { authorized, result ->
            if (authorized == null) return@prompt done(result)
            done(
                try {
                    Vault.unlockWith(SecretKeySpec(authorized.doFinal(wrapped), "AES"))
                    Result.OK
                } catch (_: Exception) {
                    Result.FAILED
                }
            )
        }
    }

    /** Neuen Datenschlüssel anlegen und alle Chats, Medien und Empfangsschlüssel damit verschlüsseln. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun enable(context: Context, done: (Result) -> Unit) {
        val dir = context.applicationContext.filesDir
        val cipher = try {
            deleteKey()
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, createKey()) }
        } catch (_: Exception) {
            return done(Result.FAILED)
        }
        prompt(context, "Starken Schutz einschalten", cipher) { authorized, result ->
            if (authorized == null) {
                deleteKey()
                return@prompt done(result)
            }
            background(context, done) {
                try {
                    val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    val o = JSONObject()
                        .put("wrapped", Base64.getEncoder().encodeToString(authorized.doFinal(raw)))
                        .put("iv", Base64.getEncoder().encodeToString(authorized.iv))
                    exclusive {
                        SecureFileStore.writeText(File(dir, Vault.KEY_FILE), o.toString(), durable = true)
                        Vault.unlockWith(SecretKeySpec(raw, "AES"))
                        Vault.convertAll(dir, intoVault = true)
                        LocalStorageManager.saveContacts(context, LocalStorageManager.getContacts(context))
                    }
                    java.util.Arrays.fill(raw, 0)
                    Result.OK
                } catch (_: Exception) {
                    Result.FAILED
                }
            }
        }
    }

    /** Zurück zum normalen Schutz. Verlangt ebenfalls die Handy-Sperre. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun disable(context: Context, done: (Result) -> Unit) {
        val dir = context.applicationContext.filesDir
        unlock(context) { result ->
            if (result != Result.OK) return@unlock done(result)
            background(context, done) {
                try {
                    exclusive {
                        val contacts = LocalStorageManager.getContacts(context)
                        // Nur wenn alles zurückgestellt ist, darf der Datenschlüssel weg.
                        if (Vault.convertAll(dir, intoVault = false) == 0) {
                            File(dir, Vault.KEY_FILE).delete()
                            LocalStorageManager.saveContacts(context, contacts)
                            deleteKey()
                            Vault.forget()
                            Result.OK
                        } else Result.FAILED
                    }
                } catch (_: Exception) {
                    Result.FAILED
                }
            }
        }
    }
}
