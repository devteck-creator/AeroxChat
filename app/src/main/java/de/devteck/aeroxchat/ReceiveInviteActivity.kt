package de.devteck.aeroxchat

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import de.devteck.aeroxchat.crypto.InviteText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Nimmt Text an, den der Nutzer in einer anderen App über „Teilen“ an AeroxChat schickt, und öffnet die App.
 *
 * Hier wird nichts entschieden: Der Text liegt nur im Arbeitsspeicher. Gelesen wird er erst in der Kontaktliste, also nach
 * PIN und starkem Schutz, und ohne Bestätigung geht keine Anfrage hinaus. Jede App kann diese Activity aufrufen.
 */
class ReceiveInviteActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_SEND) {
            val text = try { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() } catch (_: Exception) { null }
            SharedInvite.put(text.orEmpty())
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        finish()
    }
}

/** Geteilter Text, der auf die Kontaktliste wartet. */
object SharedInvite {
    /** Danach wird er vergessen, etwa wenn die App so lange gesperrt bleibt. */
    private const val KEEP_MS = 5 * 60_000L

    private val waiting = MutableStateFlow<Pair<String, Long>?>(null)
    val state: StateFlow<Pair<String, Long>?> = waiting

    fun put(text: String) {
        waiting.value = text.take(InviteText.MAX_INPUT) to SystemClock.elapsedRealtime()
    }

    /** Genau einmal abholen. null: nichts da oder zu alt. */
    fun take(): String? {
        val (text, at) = waiting.value ?: return null
        waiting.value = null
        return text.takeIf { SystemClock.elapsedRealtime() - at < KEEP_MS }
    }
}
