package com.honk.color.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class HonkPalette(
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val chartUpload: Color,
    val chartDownload: Color,
    val cardBorder: Color
)

private val LightPalette = HonkPalette(
    success = Color(0xFF0E9F6E),
    successContainer = Color(0xFFDDF5EA),
    warning = Color(0xFFB7791F),
    warningContainer = Color(0xFFFDF3D9),
    danger = Color(0xFFD64545),
    dangerContainer = Color(0xFFFCE5E5),
    chartUpload = Color(0xFF356AE6),
    chartDownload = Color(0xFF0E9F6E),
    cardBorder = Color(0xFFE7EAF1)
)

private val DarkPalette = HonkPalette(
    success = Color(0xFF4BD3A2),
    successContainer = Color(0xFF14352B),
    warning = Color(0xFFF2B74B),
    warningContainer = Color(0xFF3A2D12),
    danger = Color(0xFFFF7B7B),
    dangerContainer = Color(0xFF3C1C1C),
    chartUpload = Color(0xFF8EAEFF),
    chartDownload = Color(0xFF4BD3A2),
    cardBorder = Color(0xFF2E3440)
)

val LocalHonkPalette = staticCompositionLocalOf { LightPalette }

private val LightColors = lightColorScheme(
    primary = Color(0xFF356AE6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDFE8FF),
    onPrimaryContainer = Color(0xFF0C2A66),
    secondary = Color(0xFF0E9F6E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF5EA),
    onSecondaryContainer = Color(0xFF063A27),
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF191C22),
    surface = Color.White,
    onSurface = Color(0xFF191C22),
    surfaceVariant = Color(0xFFEFF2F8),
    onSurfaceVariant = Color(0xFF6A7280),
    outline = Color(0xFFC6CCD8),
    outlineVariant = Color(0xFFE4E8F0),
    error = Color(0xFFD64545),
    onError = Color.White,
    errorContainer = Color(0xFFFCE5E5),
    onErrorContainer = Color(0xFF7A1515),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF8F9FD),
    surfaceContainerHigh = Color(0xFFF0F3F9),
    surfaceContainerHighest = Color(0xFFE9EDF5)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9DB8FF),
    onPrimary = Color(0xFF0D2A66),
    primaryContainer = Color(0xFF20335F),
    onPrimaryContainer = Color(0xFFD6E2FF),
    secondary = Color(0xFF6FD8B0),
    onSecondary = Color(0xFF043522),
    secondaryContainer = Color(0xFF173E30),
    onSecondaryContainer = Color(0xFFBFF2DE),
    background = Color(0xFF11141A),
    onBackground = Color(0xFFE6E9F0),
    surface = Color(0xFF1A1E26),
    onSurface = Color(0xFFE6E9F0),
    surfaceVariant = Color(0xFF262B36),
    onSurfaceVariant = Color(0xFFA8B0BF),
    outline = Color(0xFF5A6374),
    outlineVariant = Color(0xFF2D3442),
    error = Color(0xFFFF7B7B),
    onError = Color(0xFF3C0A0A),
    errorContainer = Color(0xFF3C1C1C),
    onErrorContainer = Color(0xFFFFDAD6),
    surfaceContainerLowest = Color(0xFF0E1117),
    surfaceContainerLow = Color(0xFF151920),
    surfaceContainer = Color(0xFF1E222B),
    surfaceContainerHigh = Color(0xFF232833),
    surfaceContainerHighest = Color(0xFF29303C)
)

@Composable
fun HonkTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (darkTheme) DarkColors else LightColors
    val palette = if (darkTheme) DarkPalette else LightPalette
    CompositionLocalProvider(LocalHonkPalette provides palette) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
