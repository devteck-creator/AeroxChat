package de.devteck.aeroxchat.security

import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * Bittet die Tastatur bei allen Textfeldern darunter (auch in Dialogen), aus der Eingabe nichts zu lernen
 * ("Inkognito"). Das ist eine Bitte an die Tastatur-App: Gängige Tastaturen halten sich daran, erzwingen lässt es sich nicht.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PrivateKeyboard(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            val private = PlatformTextInputMethodRequest { outAttributes: EditorInfo ->
                val connection = request.createInputConnection(outAttributes)
                outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                connection
            }
            nextHandler.startInputMethod(private)
        },
        content = content
    )
}
