package tn.onedropmusic.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// The desktop's "default" theme (index.css): primary hsl(357 82% 50%).
val OneDropRed = Color(0xFFE81722)

// One look only, dark, whatever the phone's setting (the user's choice, 2026-11-25; the desktop
// starts in dark too). MainActivity tells the system bars the background is dark.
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

@Composable
fun OneDropTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Dark, content = content)
}
