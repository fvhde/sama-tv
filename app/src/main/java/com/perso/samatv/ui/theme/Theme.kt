package com.perso.samatv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import com.perso.samatv.R

/** Crunchyroll-ish orange on a Netflix-ish near-black. */
val Accent = Color(0xFFF47521)
val Background = Color(0xFF0A0A0C)
val CardSurface = Color(0xFF1A1A20)
val TextSecondary = Color(0xFFA9A9B4)

val Lato = FontFamily(
    Font(R.font.lato_regular, FontWeight.Normal),
    Font(R.font.lato_bold, FontWeight.Bold),
    Font(R.font.lato_black, FontWeight.Black),
)

private fun TextStyle.lato(weight: FontWeight? = null) = copy(fontFamily = Lato, fontWeight = weight ?: fontWeight)

private val typography = Typography().let { t ->
    Typography(
        displayLarge = t.displayLarge.lato(FontWeight.Black),
        displayMedium = t.displayMedium.lato(FontWeight.Black),
        displaySmall = t.displaySmall.lato(FontWeight.Black),
        headlineLarge = t.headlineLarge.lato(FontWeight.Black),
        headlineMedium = t.headlineMedium.lato(FontWeight.Black),
        headlineSmall = t.headlineSmall.lato(FontWeight.Bold),
        titleLarge = t.titleLarge.lato(FontWeight.Bold),
        titleMedium = t.titleMedium.lato(FontWeight.Bold),
        titleSmall = t.titleSmall.lato(FontWeight.Bold),
        bodyLarge = t.bodyLarge.lato(),
        bodyMedium = t.bodyMedium.lato(),
        bodySmall = t.bodySmall.lato(),
        labelLarge = t.labelLarge.lato(FontWeight.Bold),
        labelMedium = t.labelMedium.lato(FontWeight.Bold),
        labelSmall = t.labelSmall.lato(FontWeight.Bold),
    )
}

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    secondary = Color(0xFF2A2A33),
    onSecondary = Color.White,
    background = Background,
    onBackground = Color.White,
    surface = CardSurface,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF24242C),
    onSurfaceVariant = TextSecondary,
    border = Color.White,
)

@Composable
fun SamaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(LocalContentColor provides Color.White, content = content)
    }
}
