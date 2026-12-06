package com.jombantu.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Warm emerald + amber eldercare palette, tuned for high contrast (WCAG AA+ normal text / AAA large text) in both modes.
private val LightColors = lightColorScheme(
    primary = Color(0xFF0D6E66),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEFEB),
    onPrimaryContainer = Color(0xFF073B36),
    secondary = Color(0xFFB45309),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFF3DC),
    onSecondaryContainer = Color(0xFF5A3100),
    tertiary = Color(0xFFC2410C),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE5DC),
    onTertiaryContainer = Color(0xFF5C1904),
    background = Color(0xFFF9F6F0),
    onBackground = Color(0xFF1A1D1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1D1E),
    surfaceVariant = Color(0xFFEDEBE6),
    onSurfaceVariant = Color(0xFF454B4E),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    outline = Color(0xFFCBD2D6)
)

// Soft-charcoal + deep emerald: high contrast without harsh neon tones.
private val DarkColors = darkColorScheme(
    primary = Color(0xFF4FD1C5),
    onPrimary = Color(0xFF00201D),
    primaryContainer = Color(0xFF153B38),
    onPrimaryContainer = Color(0xFFD1FAF5),
    secondary = Color(0xFFE59A24),
    onSecondary = Color(0xFF1F1300),
    secondaryContainer = Color(0xFF282E30),
    onSecondaryContainer = Color(0xFFF1F5F6),
    tertiary = Color(0xFFEF4444),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF451A1A),
    onTertiaryContainer = Color(0xFFFECACA),
    background = Color(0xFF121617),
    onBackground = Color(0xFFF3F6F6),
    surface = Color(0xFF1B2123),
    onSurface = Color(0xFFF3F6F6),
    surfaceVariant = Color(0xFF252D30),
    onSurfaceVariant = Color(0xFFBCC6CA),
    error = Color(0xFFF87171),
    onError = Color(0xFF3B0909),
    errorContainer = Color(0xFF4C1D1D),
    onErrorContainer = Color(0xFFFECACA),
    outline = Color(0xFF3B464A)
)

// Large senior-friendly type: body 18-19sp, labels 16-18sp, titles 22-24sp —
// big enough to read easily without mid-word wraps inside chips and buttons.
private val SeniorTypography = Typography(
    displayLarge = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.Bold, lineHeight = 42.sp),
    displayMedium = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp),
    headlineLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold, lineHeight = 30.sp),
    titleLarge = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold, lineHeight = 30.sp),
    titleMedium = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Medium, lineHeight = 27.sp),
    titleSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium, lineHeight = 25.sp),
    bodyLarge = TextStyle(fontSize = 19.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 18.sp, lineHeight = 24.sp),
    bodySmall = TextStyle(fontSize = 16.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium, lineHeight = 23.sp),
    labelMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp),
    labelSmall = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
)

@Composable
fun JomBantuTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = SeniorTypography,
        content = content
    )
}
