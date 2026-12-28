package de.devteck.aeroxchat.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------------------------
// AeroxChat "Instrument" (weiche Ecken): technisch, ein einziger bernsteinfarbener Akzent.
// Es gibt eine dunkle und eine helle Palette. Alle Farben unten sind Eigenschaften, die je nach
// Modus (ThemeState.dark) die passende Farbe liefern. Der Code im Rest der App bleibt dadurch unverändert.
// Dunkel: Flächen werden mit der Erhöhung heller (Background < Surface < SurfaceVariant < SurfaceHigh).
// Hell: Flächen werden mit der Erhöhung dunkler (SurfaceHigh am dunkelsten), Text und Akzent sind dunkler.
// Der Akzent steht nur für Bedeutung: eigene Nachrichten, Ungelesenes, die Hauptaktion.
// Kontrast (WCAG AA): Haupttext und Akzenttext auf der Hintergrundfläche > 4,5:1 in beiden Modi.
// ---------------------------------------------------------------------------------------------

/** Aktueller Modus. Wird in [TrivorTheme] gesetzt; Lesen in der Komposition löst bei Wechsel eine Neuzeichnung aus. */
object ThemeState {
    var dark by mutableStateOf(true)
}

private fun pick(dark: Color, light: Color): Color = if (ThemeState.dark) dark else light

// Flächen
val AppBackground: Color get() = pick(Color(0xFF0A0C10), Color(0xFFF5F6F8))
val AppSurface: Color get() = pick(Color(0xFF12161C), Color(0xFFFFFFFF))
val AppSurfaceVariant: Color get() = pick(Color(0xFF1A2028), Color(0xFFEBEEF3))
val AppSurfaceHigh: Color get() = pick(Color(0xFF222A34), Color(0xFFDFE4EB))
val AppNavBar: Color get() = pick(Color(0xFF0E1218), Color(0xFFFFFFFF))

// Akzent (Bernstein). Auf hellem Grund ist die Textfarbe ein dunkles Bernstein, die Fläche der Hauptaktion bleibt hell.
val AppAccent: Color get() = pick(Color(0xFFF2B134), Color(0xFF8A5A00))             // Text, Symbole und Markierungen
val AppAccentFill: Color get() = Color(0xFFF2B134)                                  // Fläche der Hauptaktion (in beiden Modi gleich)
val AppOnAccent: Color get() = Color(0xFF1A1204)                                    // Text und Symbole auf AppAccentFill
val AppAccentContainer: Color get() = pick(Color(0xFF2A2410), Color(0xFFFFE8B0))    // eigene Nachrichten, Auswahl
val AppAccentBorder: Color get() = pick(Color(0xFF6B5415), Color(0xFFE2B14A))       // Rahmen auf AppAccentContainer
val AppOnAccentContainer: Color get() = pick(Color(0xFFFBE3A6), Color(0xFF3B2A00))

// Chat: Hintergrund, Sprechblasen und was klein in der Blase steht (Uhrzeit, Häkchen, ungespielter Teil der Wellenform)
val AppChatBackground: Color get() = pick(Color(0xFF0A0C10), Color(0xFFE8ECF1))
val AppBubbleMine: Color get() = pick(Color(0xFF3A2E12), Color(0xFFFFE9B8))
val AppBubbleOther: Color get() = pick(Color(0xFF1B222B), Color(0xFFFFFFFF))
val AppMetaMine: Color get() = pick(Color(0xFFC7B283), Color(0xFF6E5519))
val AppMetaOther: Color get() = pick(Color(0xFF8E9AAA), Color(0xFF5B6778))
val AppErrorOnMine: Color get() = pick(Color(0xFFFF9C9C), Color(0xFFB3261E))

/** Farben für Kontakte ohne Profilbild. Weiße Schrift ist auf allen gut lesbar. */
val AvatarColors = listOf(
    Color(0xFFB4532A), Color(0xFF86600F), Color(0xFF2E7D4F), Color(0xFF1C7384),
    Color(0xFF2F6DB5), Color(0xFF6A57B8), Color(0xFF9C4080), Color(0xFFB23A48)
)

// Text
val AppOnBackground: Color get() = pick(Color(0xFFE6EAF0), Color(0xFF12161C))
val AppOnSurface: Color get() = pick(Color(0xFFD5DAE1), Color(0xFF1E242C))
val AppTextMuted: Color get() = pick(Color(0xFF8591A1), Color(0xFF566273))

// Linien
val AppBorder: Color get() = pick(Color(0xFF262D37), Color(0xFFD2D8E0))
val AppDivider: Color get() = pick(Color(0xFF1A2028), Color(0xFFE3E7ED))

// Status
val AppError: Color get() = pick(Color(0xFFFF6B6B), Color(0xFFC62828))
val AppOnError: Color get() = pick(Color(0xFF1A1204), Color(0xFFFFFFFF))              // Text auf AppError-Flächen (Löschen-Knöpfe)
val AppErrorContainer: Color get() = pick(Color(0xFF3A1B1D), Color(0xFFFDE2E2))
val AppWarning: Color get() = pick(Color(0xFFFF9F5A), Color(0xFFB35500))

// Bedeutung (nicht Marke): Grün = sicher/aktiv, Rot = Warnung/Verlust. Der Akzent bleibt Bernstein.
val AppSuccess: Color get() = pick(Color(0xFF5FD38D), Color(0xFF1B7F46))
val AppSuccessContainer: Color get() = pick(Color(0xFF12281C), Color(0xFFDDF3E6))
val AppOnErrorContainer: Color get() = pick(Color(0xFFFFD0D0), Color(0xFF5E1010))
