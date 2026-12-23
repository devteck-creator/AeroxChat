package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.LocalStorageManager
import org.junit.Assert.assertEquals
import org.junit.Test

class CleanIconsTest {
    @Test
    fun removesLegacyEmojiPrefixes() {
        assertEquals("Bild", LocalStorageManager.cleanIcons("\uD83D\uDCF7 Bild"))
        assertEquals("Video", LocalStorageManager.cleanIcons("\uD83C\uDFA5 Video"))
        assertEquals("Sprachnachricht", LocalStorageManager.cleanIcons("\uD83C\uDFA4 Sprachnachricht"))
        assertEquals("Diese Nachricht wurde gelöscht", LocalStorageManager.cleanIcons("\uD83D\uDEAB Diese Nachricht wurde gelöscht"))
    }

    @Test
    fun leavesNormalTextUntouched() {
        assertEquals("Hallo Welt", LocalStorageManager.cleanIcons("Hallo Welt"))
    }
}
