package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Which look the user has chosen. */
enum class ThemeChoice(val key: String, val label: String) {
    DARK("dark", "Tumma"),
    LIGHT("light", "Vaalea"),
    SYSTEM("system", "Laitteen mukaan"),
    ;

    companion object {
        fun of(key: String?): ThemeChoice = entries.firstOrNull { it.key == key } ?: DARK
    }
}

/**
 * The colours of the app. The phone has a colour and the computer has a colour, and what runs
 * between the two is drawn as one flowing into the other. That is the only gradient there is.
 */
@Immutable
class Palette(
    val dark: Boolean,
    val background: Color,
    val panel: Color,
    val raised: Color,
    val line: Color,
    val text: Color,
    val muted: Color,
    /** The phone's colour. */
    val phone: Color,
    /** The computer's colour; also the colour of buttons. */
    val computer: Color,
    /** Text on [phone] and [computer]. */
    val onAccent: Color,
    val warning: Color,
    val danger: Color,
) {
    val between: Brush get() = Brush.horizontalGradient(listOf(phone, computer))
}

private val Night = Palette(
    dark = true,
    background = Color(0xFF0C1122),
    panel = Color(0xFF151C33),
    raised = Color(0xFF212B4A),
    line = Color(0xFF2A3558),
    text = Color(0xFFEAF0FF),
    muted = Color(0xFF9AA8CC),
    phone = Color(0xFF3FE0C0),
    computer = Color(0xFF7C98FF),
    onAccent = Color(0xFF0A1024),
    warning = Color(0xFFFFBE5C),
    danger = Color(0xFFFF7D8B),
)

private val Day = Palette(
    dark = false,
    background = Color(0xFFEDF1FA),
    panel = Color(0xFFFFFFFF),
    raised = Color(0xFFDFE6F6),
    line = Color(0xFFCCD6EC),
    text = Color(0xFF111A35),
    muted = Color(0xFF55628A),
    phone = Color(0xFF007561),
    computer = Color(0xFF3353D8),
    onAccent = Color(0xFFFFFFFF),
    warning = Color(0xFF8F5A00),
    danger = Color(0xFFC22339),
)

/** The two typefaces: a wide one for names of places in the app, and one for everything that is read. */
@Immutable
class Typefaces(val display: FontFamily, val text: FontFamily)

@Immutable
class Typography(faces: Typefaces) {
    val title = TextStyle(fontFamily = faces.display, fontWeight = FontWeight.Medium, fontSize = 24.sp, lineHeight = 30.sp)
    val headline = TextStyle(fontFamily = faces.display, fontWeight = FontWeight.Medium, fontSize = 18.sp, lineHeight = 25.sp)
    val section = TextStyle(fontFamily = faces.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp)
    val body = TextStyle(fontFamily = faces.text, fontSize = 15.sp, lineHeight = 22.sp)
    val strong = TextStyle(fontFamily = faces.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp)
    val small = TextStyle(fontFamily = faces.text, fontSize = 13.sp, lineHeight = 19.sp)
    val tiny = TextStyle(fontFamily = faces.text, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp)
    val noteTitle = TextStyle(fontFamily = faces.text, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 30.sp)
    val note = TextStyle(fontFamily = faces.text, fontSize = 16.sp, lineHeight = 26.sp)
}

private val LocalPalette = staticCompositionLocalOf { Night }
private val LocalTypography = staticCompositionLocalOf { Typography(Typefaces(FontFamily.Default, FontFamily.Default)) }

object Look {
    val colors: Palette
        @Composable @ReadOnlyComposable
        get() = LocalPalette.current
    val type: Typography
        @Composable @ReadOnlyComposable
        get() = LocalTypography.current
}

@Composable
fun MyFolderTheme(choice: ThemeChoice, faces: Typefaces, content: @Composable () -> Unit) {
    val dark = when (choice) {
        ThemeChoice.DARK -> true
        ThemeChoice.LIGHT -> false
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
    }
    val typography = remember(faces) { Typography(faces) }
    CompositionLocalProvider(LocalPalette provides if (dark) Night else Day, LocalTypography provides typography, content = content)
}
