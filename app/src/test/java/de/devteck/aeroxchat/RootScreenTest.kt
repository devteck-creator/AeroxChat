package de.devteck.aeroxchat

import de.devteck.aeroxchat.ui.main.RootScreen
import de.devteck.aeroxchat.ui.onboarding.OnboardingUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootScreenTest {

    private val both = listOf(false, true)

    @Test
    fun `Anmeldeseite erscheint nie, bevor die Identitaet geprueft ist`() {
        for (locked in both) for (vault in both) for (loggedIn in both)
            assertNotEquals(RootScreen.AUTH, RootScreen.of(locked, vault, checked = false, loggedIn = loggedIn))
        assertEquals(RootScreen.START, RootScreen.of(locked = false, vaultLocked = false, checked = false, loggedIn = false))
    }

    @Test
    fun `Frisch gestartet gilt die Identitaet als ungeprueft`() {
        val fresh = OnboardingUiState()
        assertFalse(fresh.isChecked)
        assertEquals(RootScreen.START, RootScreen.of(false, false, fresh.isChecked, fresh.isLoggedIn))
    }

    @Test
    fun `Ohne Identitaet kommt nach der Pruefung die Anmeldeseite`() {
        assertEquals(RootScreen.AUTH, RootScreen.of(locked = false, vaultLocked = false, checked = true, loggedIn = false))
    }

    @Test
    fun `Abgemeldet mit Profil bleibt die Anmeldeseite, auch nach einem Neustart`() {
        val restarted = OnboardingUiState(trivorId = "AER-1", isRegistered = true, isLoggedIn = false, isChecked = true)
        assertTrue(restarted.isLoggedOut)
        assertEquals(RootScreen.AUTH, RootScreen.of(false, false, restarted.isChecked, restarted.isLoggedIn))
    }

    @Test
    fun `Ohne Profil oder angemeldet gilt man nicht als abgemeldet`() {
        assertFalse(OnboardingUiState(isChecked = true).isLoggedOut)
        assertFalse(OnboardingUiState(isRegistered = true, isLoggedIn = true, isChecked = true).isLoggedOut)
    }

    @Test
    fun `Angemeldet kommt die Hauptseite`() {
        assertEquals(RootScreen.MAIN, RootScreen.of(locked = false, vaultLocked = false, checked = true, loggedIn = true))
    }

    @Test
    fun `Sperre und Tresor gehen immer vor`() {
        for (checked in both) for (loggedIn in both) {
            for (vault in both) assertEquals(RootScreen.LOCK, RootScreen.of(true, vault, checked, loggedIn))
            assertEquals(RootScreen.VAULT, RootScreen.of(false, true, checked, loggedIn))
        }
    }
}
