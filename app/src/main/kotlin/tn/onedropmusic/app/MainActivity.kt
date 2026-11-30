package tn.onedropmusic.app

import android.Manifest
import android.content.Intent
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tn.onedropmusic.app.audio.PcmCache
import tn.onedropmusic.app.library.Library
import tn.onedropmusic.app.library.LibraryScreen
import tn.onedropmusic.app.metronome.Metronome
import tn.onedropmusic.app.metronome.MetronomeScreen
import tn.onedropmusic.app.player.MiniPlayer
import tn.onedropmusic.app.player.Playback
import tn.onedropmusic.app.player.PlayerScreen
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.separate.SearchScreen
import tn.onedropmusic.app.ui.AppIcons
import tn.onedropmusic.app.ui.OneDropTheme
import tn.onedropmusic.app.youtube.Listen
import tn.onedropmusic.app.youtube.ListenBar

class MainActivity : ComponentActivity() {
    /** A tab asked for from outside (the metronome's notification). */
    private val requestedTab = mutableStateOf<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark: light icons on the system bars, even when the phone is in light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        requestedTab.value = intent.tab()
        setContent { OneDropTheme { App(requestedTab) } }
        // Debug builds only: queue a YouTube song from the PC, to test without touching the phone:
        //   adb shell am start -n tn.onedropmusic.app/.MainActivity --es separate <videoId>
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            intent.getStringExtra("separate")?.let { id -> Jobs.add(this, Jobs.Job(id, id, Jobs.Source.YouTube(id))) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.tab()?.let { requestedTab.value = it }
    }

    private fun Intent.tab(): Int? = getIntExtra(EXTRA_TAB, -1).takeIf { it >= 0 }

    companion object {
        const val EXTRA_TAB = "tab"
        const val TAB_LIBRARY = 0
        const val TAB_METRONOME = 2
        const val TAB_PLAYER = 100  // the song's notification: the player, over the tab that was open
    }
}

private enum class Tab(val label: Int, val icon: ImageVector) {
    LIBRARY(R.string.library, AppIcons.Library),
    SEARCH(R.string.search, AppIcons.Search),
    METRONOME(R.string.metronome, AppIcons.Metronome),
}

@Composable
private fun App(requestedTab: androidx.compose.runtime.MutableState<Int?>) {
    val context = LocalContext.current
    val library = remember { Library(context) }
    val cache = remember { PcmCache(context) }
    val libraryChanged by Jobs.libraryChanged.collectAsStateWithLifecycle()
    var tracks by remember { mutableStateOf(library.tracks()) }
    LaunchedEffect(libraryChanged) { tracks = library.tracks() }  // a separation finished
    val jobs by Jobs.jobs.collectAsStateWithLifecycle()
    val player = remember {
        Metronome.init(context)
        Playback.apply { init(context) }
    }
    val playing by player.state.collectAsStateWithLifecycle()
    val listen by Listen.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.LIBRARY) }
    var playerOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(requestedTab.value) {
        requestedTab.value?.let {
            if (it == MainActivity.TAB_PLAYER) {
                playerOpen = player.state.value.track != null
            } else {
                tab = Tab.entries.getOrElse(it) { Tab.LIBRARY }
                playerOpen = false
            }
            requestedTab.value = null
        }
    }

    // The separation's progress is shown in a notification, the metronome has one: asked once a
    // launch at most, when Search or the metronome is first opened.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tab) {
        if (tab != Tab.LIBRARY && !askedNotifications && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                Column {
                    // One bar: the song while it plays, else what's being listened to, else the song (paused).
                    when {
                        playing.playing -> MiniPlayer(playing, onOpen = { playerOpen = true })
                        listen.video != null -> ListenBar(listen)
                        playing.track != null -> MiniPlayer(playing, onOpen = { playerOpen = true })
                    }
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        val active = jobs.count { it.active }
                        Tab.entries.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t,
                                onClick = { tab = t },
                                icon = {
                                    if (t == Tab.LIBRARY && active > 0) {
                                        BadgedBox(badge = { Badge { Text(active.toString()) } }) { Icon(t.icon, contentDescription = null) }
                                    } else {
                                        Icon(t.icon, contentDescription = null)
                                    }
                                },
                                label = { Text(stringResource(t.label)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            val modifier = Modifier.padding(bottom = padding.calculateBottomPadding())
            when (tab) {
                Tab.LIBRARY -> LibraryScreen(
                    tracks = tracks,
                    jobs = jobs,
                    playingId = playing.track?.id,
                    onOpen = { track ->
                        player.open(track)
                        playerOpen = true
                    },
                    onDelete = { track ->
                        if (player.state.value.track?.id == track.id) {  // it may be playing
                            player.close()
                            playerOpen = false
                        }
                        library.delete(track)
                        cache.remove(track.id)
                        tracks = library.tracks()
                    },
                    onSearch = { tab = Tab.SEARCH },
                    onCancelJob = { Jobs.cancel(context, it) },
                    onDismissJob = { Jobs.dismiss(it) },
                    modifier = modifier,
                )
                Tab.SEARCH -> SearchScreen(
                    inLibrary = { id -> tracks.any { it.id == id } },
                    onQueued = { tab = Tab.LIBRARY },
                    modifier = modifier,
                )
                Tab.METRONOME -> MetronomeScreen(songBpm = playing.bpm.takeIf { playing.track != null }, modifier = modifier)
            }
        }
        AnimatedVisibility(
            visible = playerOpen && playing.track != null,
            enter = slideInVertically(tween(280)) { it / 3 } + fadeIn(tween(220)),
            exit = slideOutVertically(tween(240)) { it / 3 } + fadeOut(tween(200)),
        ) {
            PlayerScreen(player, onClose = { playerOpen = false })
        }
    }
    BackHandler(enabled = playerOpen) { playerOpen = false }
    BackHandler(enabled = !playerOpen && tab != Tab.LIBRARY) { tab = Tab.LIBRARY }
}
