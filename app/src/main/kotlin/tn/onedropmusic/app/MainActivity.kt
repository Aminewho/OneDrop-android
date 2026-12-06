package tn.onedropmusic.app

import android.Manifest
import android.content.Context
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.audio.PcmCache
import tn.onedropmusic.app.library.Library
import tn.onedropmusic.app.library.StemsList
import tn.onedropmusic.app.metronome.Metronome
import tn.onedropmusic.app.metronome.MetronomeScreen
import tn.onedropmusic.app.music.player.Music
import tn.onedropmusic.app.music.ui.AddToPlaylistSheet
import tn.onedropmusic.app.music.ui.HomeScreen
import tn.onedropmusic.app.music.ui.LibraryFilter
import tn.onedropmusic.app.music.ui.LibraryScreen
import tn.onedropmusic.app.music.ui.LocalNav
import tn.onedropmusic.app.music.ui.MusicMiniPlayer
import tn.onedropmusic.app.music.ui.Navigator
import tn.onedropmusic.app.music.ui.NowPlaying
import tn.onedropmusic.app.music.ui.Route
import tn.onedropmusic.app.music.ui.RouteScreen
import tn.onedropmusic.app.music.ui.SearchScreen
import tn.onedropmusic.app.music.ui.SongMenu
import tn.onedropmusic.app.music.ui.Tab
import tn.onedropmusic.app.player.MiniPlayer
import tn.onedropmusic.app.player.Playback
import tn.onedropmusic.app.player.PlayerScreen
import tn.onedropmusic.app.separate.Jobs
import tn.onedropmusic.app.ui.OneDropTheme
import tn.onedropmusic.app.video.Peaks
import tn.onedropmusic.app.video.VideoActions
import tn.onedropmusic.app.video.VideoDownloads
import tn.onedropmusic.app.video.VideoLink
import tn.onedropmusic.app.video.VideoPlayer
import tn.onedropmusic.app.video.VideoPlayerScreen
import tn.onedropmusic.app.video.Videos

class MainActivity : ComponentActivity() {
    /** A place asked for from outside (a notification). */
    private val requested = mutableStateOf<Int?>(null)
    /** An Instagram or YouTube link shared to the app ([tn.onedropmusic.app.video.ShareActivity]). */
    private val shared = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark: light icons on the system bars, even when the phone is in light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        requested.value = intent.target()
        // Not again when the screen is made anew, or reopened from the recent apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            shared.value = intent.getStringExtra(EXTRA_VIDEO_LINK)
        }
        setContent { OneDropTheme { App(requested, shared) } }
        // Debug builds only: queue a YouTube song from the PC, to test without touching the phone:
        //   adb shell am start -n tn.onedropmusic.app/.MainActivity --es separate <videoId>
        debugCommands(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.target()?.let { requested.value = it }
        intent.getStringExtra(EXTRA_VIDEO_LINK)?.let { shared.value = it }
        debugCommands(intent)
    }

    /**
     * Debug builds only, to test from the PC without touching the phone (even locked):
     *   adb shell am start -n tn.onedropmusic.app/.MainActivity --es separate <videoId>
     *   adb shell am start -n tn.onedropmusic.app/.MainActivity --es music play|pause
     *   adb shell am start -n tn.onedropmusic.app/.MainActivity --ei video_peaks <blocks per bucket, 0: the app's>
     *     (every video's waveform made again, its time in the log: OneDropPeaks)
     */
    private fun debugCommands(intent: Intent) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        intent.getStringExtra("separate")?.let { id -> Jobs.add(this, Jobs.Job(id, id, Jobs.Source.YouTube(id))) }
        intent.getIntExtra("video_peaks", -1).takeIf { it >= 0 }?.let { units ->
            kotlin.concurrent.thread {
                for (video in Videos.list(this)) {
                    video.peaksFile.delete()
                    if (units > 0) Peaks.of(video, units) else Peaks.of(video)
                }
            }
        }
        when (intent.getStringExtra("music")) {
            "play" -> Music.connect(this).also { Music.resume() }
            "pause" -> Music.pause()
        }
    }

    private fun Intent.target(): Int? = getIntExtra(EXTRA_TAB, -1).takeIf { it >= 0 }

    companion object {
        const val EXTRA_TAB = "tab"
        /** The separation's notification: Library › Stems. */
        const val TAB_LIBRARY = 0
        const val TAB_METRONOME = 2
        /** The stem player's notification: the stem player, over what was open. */
        const val TAB_PLAYER = 100
        /** The music's notification: Now Playing. */
        const val TAB_NOW_PLAYING = 101
        /** The downloads' notification: Library › Downloaded. */
        const val TAB_DOWNLOADS = 102
        /** The video downloads' notification: Library › Videos. */
        const val TAB_VIDEOS = 103
        /** An Instagram or YouTube link shared to the app: downloaded, then opened. */
        const val EXTRA_VIDEO_LINK = "video_link"
    }
}

@Composable
private fun App(requested: MutableState<Int?>, shared: MutableState<String?>) {
    val context = LocalContext.current
    val nav = remember { Navigator() }
    val library = remember { Library(context) }
    val cache = remember { PcmCache(context) }
    val libraryChanged by Jobs.libraryChanged.collectAsStateWithLifecycle()
    var tracks by remember { mutableStateOf(library.tracks()) }
    LaunchedEffect(libraryChanged) { tracks = library.tracks() }  // a separation finished
    val jobs by Jobs.jobs.collectAsStateWithLifecycle()
    val player = remember {
        Metronome.init(context)
        Music.connect(context)
        Playback.apply { init(context) }
    }
    val stems by player.state.collectAsStateWithLifecycle()
    val music by Music.state.collectAsStateWithLifecycle()
    val video by VideoPlayer.state.collectAsStateWithLifecycle()
    val videoJobs by VideoDownloads.jobs.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(requested.value) {
        when (requested.value) {
            null -> return@LaunchedEffect
            MainActivity.TAB_PLAYER -> nav.stemPlayer = player.state.value.track != null
            MainActivity.TAB_NOW_PLAYING -> nav.nowPlaying = Music.state.value.song != null
            MainActivity.TAB_METRONOME -> {
                nav.tab = Tab.METRONOME
                nav.nowPlaying = false
                nav.stemPlayer = false
            }
            MainActivity.TAB_DOWNLOADS -> {
                nav.tab = Tab.LIBRARY
                nav.open(Route.Downloaded)
            }
            MainActivity.TAB_VIDEOS -> nav.showVideos()
            else -> {
                nav.tab = Tab.LIBRARY
                nav.libraryFilter = LibraryFilter.STEMS
                nav.nowPlaying = false
                nav.stemPlayer = false
            }
        }
        requested.value = null
    }

    // A link shared from Instagram or YouTube: downloaded (Library › Videos shows it), or opened if it was.
    LaunchedEffect(shared.value) {
        val link = VideoLink.find(shared.value ?: return@LaunchedEffect)
        shared.value = null
        if (link != null) VideoActions.add(context, link, nav)
    }
    // A video just downloaded: opened, if the app is in front and no other video is open.
    LaunchedEffect(Unit) {
        VideoDownloads.ready.collect { id ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || nav.videoPlayer) return@collect
            val ready = withContext(Dispatchers.IO) { Videos.find(context, id) } ?: return@collect
            VideoPlayer.open(context, ready)
            nav.showVideoPlayer()
        }
    }
    // The video player closed: paused at once, let go once it has slid away.
    LaunchedEffect(nav.videoPlayer) {
        if (nav.videoPlayer || VideoPlayer.state.value.video == null) return@LaunchedEffect
        VideoPlayer.pause()
        delay(400)
        VideoPlayer.close()
    }

    // The music, the separation and the downloads show notifications: asked once (Android 13+).
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun isSeparated(id: String) = tracks.any { it.id == id }
    fun openStems(id: String) {
        val track = tracks.firstOrNull { it.id == id } ?: return
        Music.pause()
        if (player.state.value.track?.id != id) player.open(track)
        nav.nowPlaying = false
        nav.stemPlayer = true
    }

    CompositionLocalProvider(LocalNav provides nav) {
        val pages = rememberSaveableStateHolder()
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    Column {
                        // One bar: the stems while they play, else the music, else the stems (paused).
                        when {
                            stems.playing -> MiniPlayer(stems, onOpen = { nav.stemPlayer = true })
                            music.song != null -> MusicMiniPlayer(music)
                            stems.track != null -> MiniPlayer(stems, onOpen = { nav.stemPlayer = true })
                        }
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                            val active = jobs.count { it.active } + videoJobs.count { it.active }
                            Tab.entries.forEach { t ->
                                NavigationBarItem(
                                    selected = nav.tab == t,
                                    onClick = { nav.select(t) },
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
                val stack = nav.stack(nav.tab)
                val top = stack.lastOrNull()
                // Each page keeps its scroll and state while pages are opened over it.
                pages.SaveableStateProvider("${nav.tab}/${stack.size}/${top?.hashCode() ?: 0}") {
                    if (top != null) {
                        RouteScreen(top, modifier)
                    } else {
                        when (nav.tab) {
                            Tab.HOME -> HomeScreen(modifier)
                            Tab.SEARCH -> SearchScreen(onImported = {
                                nav.tab = Tab.LIBRARY
                                nav.libraryFilter = LibraryFilter.STEMS
                            }, modifier = modifier)
                            Tab.LIBRARY -> LibraryScreen(stems = { m ->
                                StemsList(
                                    tracks = tracks,
                                    jobs = jobs,
                                    playingId = stems.track?.id,
                                    onOpen = { track ->
                                        Music.pause()
                                        player.open(track)
                                        nav.stemPlayer = true
                                    },
                                    onDelete = { track ->
                                        if (player.state.value.track?.id == track.id) {  // it may be playing
                                            player.close()
                                            nav.stemPlayer = false
                                        }
                                        library.delete(track)
                                        cache.remove(track.id)
                                        tracks = library.tracks()
                                    },
                                    onSearch = { nav.select(Tab.SEARCH) },
                                    onCancelJob = { Jobs.cancel(context, it) },
                                    onDismissJob = { Jobs.dismiss(it) },
                                    modifier = m,
                                )
                            }, modifier = modifier)
                            Tab.METRONOME -> MetronomeScreen(songBpm = stems.bpm.takeIf { stems.track != null }, modifier = modifier)
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = nav.nowPlaying && music.song != null,
                enter = slideInVertically(tween(280)) { it } + fadeIn(tween(220)),
                exit = slideOutVertically(tween(240)) { it } + fadeOut(tween(200)),
            ) {
                NowPlaying(isSeparated = ::isSeparated, onOpenStems = ::openStems)
            }
            AnimatedVisibility(
                visible = nav.stemPlayer && stems.track != null,
                enter = slideInVertically(tween(280)) { it / 3 } + fadeIn(tween(220)),
                exit = slideOutVertically(tween(240)) { it / 3 } + fadeOut(tween(200)),
            ) {
                PlayerScreen(player, onClose = { nav.stemPlayer = false })
            }
            AnimatedVisibility(
                visible = nav.videoPlayer && video.video != null,
                enter = slideInVertically(tween(280)) { it / 3 } + fadeIn(tween(220)),
                exit = slideOutVertically(tween(240)) { it / 3 } + fadeOut(tween(200)),
            ) {
                VideoPlayerScreen(onClose = { nav.videoPlayer = false })
            }
            nav.menu?.let { SongMenu(it, isSeparated = ::isSeparated, onOpenStems = ::openStems) }
            nav.addToPlaylist?.let { AddToPlaylistSheet(it) }
        }
        val canGoBack = nav.menu != null || nav.addToPlaylist != null || nav.nowPlaying || nav.stemPlayer || nav.videoPlayer ||
            nav.stack(nav.tab).isNotEmpty() || nav.tab != Tab.HOME
        BackHandler(enabled = canGoBack) { nav.back() }
    }
}
