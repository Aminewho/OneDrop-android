package tn.onedropmusic.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import tn.onedropmusic.app.audio.PcmCache
import tn.onedropmusic.app.library.Library
import tn.onedropmusic.app.library.LibraryScreen
import tn.onedropmusic.app.player.PlayerScreen
import tn.onedropmusic.app.player.PlayerViewModel
import tn.onedropmusic.app.ui.OneDropTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark: light icons on the system bars, even when the phone is in light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent { OneDropTheme { App() } }
    }
}

@Composable
private fun App() {
    val context = LocalContext.current
    val library = remember { Library(context) }
    val cache = remember { PcmCache(context) }
    var tracks by remember { mutableStateOf(library.tracks()) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val player: PlayerViewModel = viewModel()

    val open = tracks.firstOrNull { it.id == openId }
    if (open == null) {
        LibraryScreen(
            tracks = tracks,
            onOpen = { track ->
                openId = track.id
                player.open(track)
            },
            onDelete = { track ->
                library.delete(track)
                cache.remove(track.id)
                tracks = library.tracks()
            },
        )
    } else {
        player.open(open)  // no-op if it's already the one open (e.g. after a rotation)
        PlayerScreen(player, onBack = { openId = null })
        BackHandler { openId = null }
    }
}
