// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.theme

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Restrained Material 3 tonal palette (neutral cool-slate surfaces + calm sky-blue primary),
 * inspired by open-source Material 3 Android clients such as XrayFA.
 * No neon saturation, no rainbow badges — color is reserved for active state and subtle metrics.
 */
@Immutable
data class AppPalette(
    val isDark: Boolean,
    val uploadAccent: Color,
    val downloadAccent: Color,
    val delayFast: Color,
    val delayMedium: Color,
    val delaySlow: Color,
    val connectGradStart: Color,
    val connectGradMid: Color,
    val connectGradEnd: Color,
    val warn: Color,
    val ok: Color,
)

private val DarkMaterialScheme = darkColorScheme(
    primary = Color(0xFF9ECAFF),
    onPrimary = Color(0xFF003258),
    primaryContainer = Color(0xFF00497D),
    onPrimaryContainer = Color(0xFFD1E4FF),
    secondary = Color(0xFFBBC7DB),
    onSecondary = Color(0xFF253140),
    secondaryContainer = Color(0xFF3B4858),
    onSecondaryContainer = Color(0xFFD7E3F7),
    tertiary = Color(0xFFD7BEE4),
    onTertiary = Color(0xFF3B2948),
    tertiaryContainer = Color(0xFF523F5F),
    onTertiaryContainer = Color(0xFFF2DAFF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF43474E),
    onSurfaceVariant = Color(0xFFC3C7CF),
    outline = Color(0xFF8D9199),
    outlineVariant = Color(0xFF43474E),
    surfaceDim = Color(0xFF111318),
    surfaceBright = Color(0xFF37393E),
    surfaceContainerLowest = Color(0xFF0C0E14),
    surfaceContainerLow = Color(0xFF1A1B20),
    surfaceContainer = Color(0xFF1E2024),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
)

private val LightMaterialScheme = lightColorScheme(
    primary = Color(0xFF0061A4),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD1E4FF),
    onPrimaryContainer = Color(0xFF001D36),
    secondary = Color(0xFF535F70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E3F7),
    onSecondaryContainer = Color(0xFF101C2B),
    tertiary = Color(0xFF6B5778),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF2DAFF),
    onTertiaryContainer = Color(0xFF251431),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF8F9FF),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFF8F9FF),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFDFE2EB),
    onSurfaceVariant = Color(0xFF43474E),
    outline = Color(0xFF73777F),
    outlineVariant = Color(0xFFC3C6CF),
    surfaceDim = Color(0xFFD9DADF),
    surfaceBright = Color(0xFFF8F9FF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F3F9),
    surfaceContainer = Color(0xFFEDEDF3),
    surfaceContainerHigh = Color(0xFFE7E8EE),
    surfaceContainerHighest = Color(0xFFE1E2E8),
)

private val DarkPalette = AppPalette(
    isDark = true,
    uploadAccent = Color(0xFF54DCCB),
    downloadAccent = Color(0xFF76A9FF),
    delayFast = Color(0xFF6DD58C),
    delayMedium = Color(0xFFF5C451),
    delaySlow = Color(0xFFFFB4AB),
    connectGradStart = Color(0xFF1995A8),
    connectGradMid = Color(0xFF1976D2),
    connectGradEnd = Color(0xFF0D47A1),
    warn = Color(0xFFF5C451),
    ok = Color(0xFF6DD58C),
)

private val LightPalette = AppPalette(
    isDark = false,
    uploadAccent = Color(0xFF087F79),
    downloadAccent = Color(0xFF426EBD),
    delayFast = Color(0xFF146C2E),
    delayMedium = Color(0xFF8A5A00),
    delaySlow = Color(0xFFBA1A1A),
    connectGradStart = Color(0xFF16A0B0),
    connectGradMid = Color(0xFF1976D2),
    connectGradEnd = Color(0xFF0D47A1),
    warn = Color(0xFF8A5A00),
    ok = Color(0xFF146C2E),
)

val LocalAppPalette = staticCompositionLocalOf { DarkPalette }

object AppTheme {
    val palette: AppPalette
        @Composable get() = LocalAppPalette.current

    val RadiusMedium = 16.dp
    val RadiusLarge = 22.dp
    val RadiusCard = 20.dp
    val RadiusPill = 999.dp

    fun tabularStyle(
        fontSize: TextUnit,
        fontWeight: FontWeight = FontWeight.SemiBold,
        color: Color = Color.Unspecified,
    ): TextStyle = TextStyle(
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = FontFamily.SansSerif,
        fontFeatureSettings = "tnum",
        color = color,
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 32.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 28.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 26.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    titleMedium = TextStyle(
        fontSize = 15.5.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 22.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 20.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 22.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 17.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 20.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 16.sp,
        fontFamily = FontFamily.SansSerif,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 14.sp,
        fontFamily = FontFamily.SansSerif,
    ),
)

@Composable
fun EnpGuardTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) DarkMaterialScheme else LightMaterialScheme
    val palette = if (darkTheme) DarkPalette else LightPalette
    CompositionLocalProvider(
        LocalAppPalette provides palette,
        LocalOverscrollFactory provides null,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = AppShapes,
            typography = AppTypography,
            content = content,
        )
    }
}
