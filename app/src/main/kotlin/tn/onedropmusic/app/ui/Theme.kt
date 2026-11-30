package tn.onedropmusic.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// The desktop's "default" theme (index.css): primary hsl(357 82% 50%).
val OneDropRed = Color(0xFFE81722)

// One look only, dark, whatever the phone's setting (the user's choice, 2026-11-25; the desktop
// starts in dark too). MainActivity tells the system bars the background is dark. Neutral greys
// (Material's defaults are tinted purple), red for what's on or chosen.
private val Dark = darkColorScheme(
    primary = OneDropRed,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF4A1014),
    onPrimaryContainer = Color(0xFFFFDAD8),
    secondary = Color(0xFFB8B8C0),
    onSecondary = Color(0xFF1A1A1F),
    secondaryContainer = Color(0xFF3A1A1D),
    onSecondaryContainer = Color(0xFFFFE3E1),
    tertiary = Color(0xFF60A5FA),
    background = Color(0xFF0E0E11),
    onBackground = Color(0xFFEDEDF0),
    surface = Color(0xFF0E0E11),
    onSurface = Color(0xFFEDEDF0),
    surfaceVariant = Color(0xFF24242A),
    onSurfaceVariant = Color(0xFFA0A0AA),
    surfaceTint = OneDropRed,
    surfaceContainerLowest = Color(0xFF09090B),
    surfaceContainerLow = Color(0xFF141418),
    surfaceContainer = Color(0xFF18181D),
    surfaceContainerHigh = Color(0xFF202026),
    surfaceContainerHighest = Color(0xFF2A2A31),
    surfaceBright = Color(0xFF2E2E35),
    surfaceDim = Color(0xFF0E0E11),
    outline = Color(0xFF4A4A53),
    outlineVariant = Color(0xFF2C2C33),
    error = Color(0xFFFF6B6B),
)

private val Type = Typography().let { t ->
    t.copy(
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** The stems' colors: the desktop's (Separator.tsx) for its four, violet and pink for the 6-stem model's two. */
fun stemColor(stem: String): Color = when (stem) {
    "vocals" -> Color(0xFFF87171)
    "drums" -> Color(0xFF60A5FA)
    "bass" -> Color(0xFF34D399)
    "guitar" -> Color(0xFFA78BFA)
    "piano" -> Color(0xFFF472B6)
    else -> Color(0xFFFBBF24)
}

@Composable
fun OneDropTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Dark, typography = Type, content = content)
}
