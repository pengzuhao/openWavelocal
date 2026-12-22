package io.wavelocal.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val WaveNavy = Color(0xFF0B1120)
val WaveSurface = Color(0xFF131C31)
val WaveSurfaceElevated = Color(0xFF1B2742)
val WaveCyan = Color(0xFF38BDF8)
val WaveTeal = Color(0xFF2DD4BF)
val WaveAmber = Color(0xFFFBBF24)
val WaveRose = Color(0xFFFB7185)
val WaveTextPrimary = Color(0xFFF1F5F9)
val WaveTextSecondary = Color(0xFF94A3B8)

private val WaveDarkColorScheme = darkColorScheme(
    primary = WaveCyan,
    onPrimary = Color(0xFF062033),
    primaryContainer = Color(0xFF0E3A5C),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = WaveTeal,
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF134E4A),
    onSecondaryContainer = Color(0xFF99F6E4),
    tertiary = WaveAmber,
    onTertiary = Color(0xFF2E1A00),
    tertiaryContainer = Color(0xFF451A03),
    onTertiaryContainer = Color(0xFFFDE68A),
    background = WaveNavy,
    onBackground = WaveTextPrimary,
    surface = WaveSurface,
    onSurface = WaveTextPrimary,
    surfaceVariant = WaveSurfaceElevated,
    onSurfaceVariant = WaveTextSecondary,
    error = WaveRose,
    outline = Color(0xFF334155)
)

@Composable
fun WaveLocalTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = WaveDarkColorScheme,
        content = content
    )
}
