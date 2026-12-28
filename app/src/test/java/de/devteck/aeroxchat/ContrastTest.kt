package de.devteck.aeroxchat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import de.devteck.aeroxchat.ui.theme.*
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** Prüft die Farbpaare des Designs gegen WCAG AA (4,5:1 für Text). */
class ContrastTest {

    private fun lin(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double {
        val argb = color.toArgb()
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }

    private fun ratio(a: Color, b: Color): Double {
        val l1 = luminance(a)
        val l2 = luminance(b)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun assertAA(name: String, fg: Color, bg: Color, min: Double = 4.5) {
        val r = ratio(fg, bg)
        assertTrue("$name: Kontrast ${"%.2f".format(r)}:1 liegt unter $min:1", r >= min)
    }

    @Test
    fun textOnSurfaces() {
        for ((n, bg) in listOf("Background" to AppBackground, "Surface" to AppSurface, "SurfaceVariant" to AppSurfaceVariant, "SurfaceHigh" to AppSurfaceHigh)) {
            assertAA("Haupttext auf $n", AppOnBackground, bg)
            assertAA("Text auf $n", AppOnSurface, bg)
            assertAA("Gedämpfter Text auf $n", AppTextMuted, bg)
            assertAA("Akzent auf $n", AppAccent, bg)
        }
    }

    @Test
    fun actionsAndBubbles() {
        assertAA("Text auf Hauptaktion", AppOnAccent, AppAccentFill)
        assertAA("Text auf eigener Nachricht", AppOnAccentContainer, AppAccentContainer)
        assertAA("Haupttext auf eigener Nachricht", AppOnBackground, AppAccentContainer)
        assertAA("Gedämpfter Text auf eigener Nachricht", AppTextMuted, AppAccentContainer, 4.0)
    }

    @Test
    fun statusColors() {
        assertAA("Grün auf Grün-Fläche", AppSuccess, AppSuccessContainer)
        assertAA("Text im Erfolgsbanner", AppOnSurface, AppSuccessContainer)
        assertAA("Rot auf Rot-Fläche", AppError, AppErrorContainer, 3.0)
        assertAA("Text im Warnbanner", AppOnErrorContainer, AppErrorContainer)
        assertAA("Text auf rotem Knopf", AppOnAccent, AppError)
        assertAA("Warnorange auf Hintergrund", AppWarning, AppBackground)
    }

    /** Blasen, Uhrzeit, Häkchen und Zitate im Chat, dunkel und hell. */
    @Test
    fun chatColorsInBothModes() {
        try {
            for (dark in listOf(true, false)) {
                ThemeState.dark = dark
                val m = if (dark) "dunkel" else "hell"
                for ((n, bubble, meta) in listOf(Triple("eigene", AppBubbleMine, AppMetaMine), Triple("fremde", AppBubbleOther, AppMetaOther))) {
                    assertAA("$m, Text auf $n", AppOnSurface, bubble)
                    assertAA("$m, Uhrzeit auf $n", meta, bubble)
                    assertAA("$m, Akzent auf $n", AppAccent, bubble)
                }
                assertAA("$m, Fehler auf eigene", AppErrorOnMine, AppBubbleMine)
                assertAA("$m, Datum", AppTextMuted, AppSurface)
                assertAA("$m, Vorschau in der Liste", AppTextMuted, AppBackground)
            }
        } finally {
            ThemeState.dark = true
        }
        AvatarColors.forEachIndexed { i, c -> assertAA("Buchstabe auf Farbe $i", Color.White, c) }
    }
}
