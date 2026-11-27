package tn.onedropmusic.app

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tn.onedropmusic.app.separate.AddScreen
import tn.onedropmusic.app.separate.Jobs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import tn.onedropmusic.app.audio.PcmCache
import tn.onedropmusic.app.library.Library
import tn.onedropmusic.app.library.LibraryScreen
import tn.onedropmusic.app.player.PlayerScreen
import tn.onedropmusic.app.player.Playback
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
        // Debug builds only: queue a YouTube song from the PC, to test without touching the phone:
        //   adb shell am start -n tn.onedropmusic.app/.MainActivity --es separate <videoId>
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            intent.getStringExtra("separate")?.let { id -> Jobs.add(this, Jobs.Job(id, id, Jobs.Source.YouTube(id))) }
        }
    }
}

@Composable
private fun App() {
    val context = LocalContext.current
    val library = remember { Library(context) }
    val cache = remember { PcmCache(context) }
    val libraryChanged by Jobs.libraryChanged.collectAsStateWithLifecycle()
    var tracks by remember { mutableStateOf(library.tracks()) }
    LaunchedEffect(libraryChanged) { tracks = library.tracks() }  // a separation finished
    val jobs by Jobs.jobs.collectAsStateWithLifecycle()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val player = remember { Playback.apply { init(context) } }

    // The separation's progress is shown in a notification: ask once, when the first song is added.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun openAdd() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        adding = true
    }

    val open = tracks.firstOrNull { it.id == openId }
    when {
        adding -> {
            AddScreen(inLibrary = { id -> tracks.any { it.id == id } }, onBack = { adding = false }, onQueued = { adding = false })
            BackHandler { adding = false }
        }
        open == null -> LibraryScreen(
            tracks = tracks,
            jobs = jobs,
            onOpen = { track ->
                openId = track.id
                player.open(track)
            },
            onDelete = { track ->
                if (player.state.value.track?.id == track.id) player.close()  // it may be playing
                library.delete(track)
                cache.remove(track.id)
                tracks = library.tracks()
            },
            onAdd = ::openAdd,
            onCancelJob = { Jobs.cancel(context, it) },
            onDismissJob = { Jobs.dismiss(it) },
        )
        else -> {
            player.open(open)  // no-op if it's already the one open (e.g. after a rotation)
            PlayerScreen(player, onBack = { openId = null })
            BackHandler { openId = null }
        }
    }
}
