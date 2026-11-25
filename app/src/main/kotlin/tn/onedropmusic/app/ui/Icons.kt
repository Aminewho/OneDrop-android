package tn.onedropmusic.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The few icons the app needs, drawn here rather than pulling in an icon library (APK size). */
object AppIcons {
    val Play = icon("Play", "M8,5L8,19L19,12Z")
    val Pause = icon("Pause", "M6,5h4v14h-4z M14,5h4v14h-4z")
    // Material Design icons (Apache License 2.0): arrow_back, repeat, delete.
    val Back = icon("Back", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z")
    val Loop = icon("Loop", "M7,7h10v3l4,-4 -4,-4v3H5v6h2V7z M17,17H7v-3l-4,4 4,4v-3h12v-6h-2v4z")
    val Delete = icon("Delete", "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12z M19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")

    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black))
            .build()
}
