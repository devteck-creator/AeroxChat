package de.devteck.aeroxchat.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import de.devteck.aeroxchat.ui.theme.AppAccent

/** Welche Seite die App ganz außen zeigt. */
enum class RootScreen {
    LOCK, VAULT, START, AUTH, MAIN;

    companion object {
        /**
         * [checked]: Die App weiß schon, ob es auf diesem Gerät eine Identität gibt. Vorher darf
         * die Anmeldeseite nicht erscheinen, sonst blitzt sie bei jedem Start kurz auf.
         * Sperre und Tresor gehen immer vor.
         */
        fun of(locked: Boolean, vaultLocked: Boolean, checked: Boolean, loggedIn: Boolean): RootScreen = when {
            locked -> LOCK
            vaultLocked -> VAULT
            loggedIn -> MAIN
            !checked -> START
            else -> AUTH
        }
    }
}

/** Leere Seite in der Farbe der App, bis die Identität geladen ist. Ein Kreis erscheint nur, wenn es länger dauert. */
@Composable
fun StartScreen() {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(1_000)
        slow = true
    }
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        if (slow) CircularProgressIndicator(color = AppAccent)
    }
}
