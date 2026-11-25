package tn.onedropmusic.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// The desktop's "default" theme (index.css): primary hsl(357 82% 50%).
val OneDropRed = Color(0xFFE81722)

private val Dark = darkColorScheme(
    primary = OneDropRed,
    onPrimary = Color.White,
    secondary = Color(0xFFB8B8C0),
    secondaryContainer = Color(0xFF2C2C33),
    onSecondaryContainer = Color(0xFFEDEDF0),
    background = Color(0xFF0E0E11),
    onBackground = Color(0xFFEDEDF0),
    surface = Color(0xFF16161A),
    onSurface = Color(0xFFEDEDF0),
    surfaceVariant = Color(0xFF24242A),
    onSurfaceVariant = Color(0xFFA0A0AA),
)

private val Light = lightColorScheme(
    primary = OneDropRed,
    onPrimary = Color.White,
    secondary = Color(0xFF5A5A64),
    secondaryContainer = Color(0xFFEDEDF0),
    onSecondaryContainer = Color(0xFF1C1C21),
    background = Color(0xFFFAFAFB),
    surface = Color.White,
    surfaceVariant = Color(0xFFEDEDF0),
    onSurfaceVariant = Color(0xFF5A5A64),
)

@Composable
fun OneDropTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
