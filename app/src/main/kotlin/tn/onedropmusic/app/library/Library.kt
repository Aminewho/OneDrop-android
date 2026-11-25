package tn.onedropmusic.app.library

import android.content.Context
import java.io.File

/** The separated songs, in the app's own folder (removed with the app, not visible to other apps). */
class Library(context: Context) {
    val root: File = File(context.getExternalFilesDir(null), "tracks").apply { mkdirs() }

    fun tracks(): List<Track> =
        root.listFiles { f -> f.isDirectory }.orEmpty()
            .mapNotNull { Track.read(it) }
            .sortedBy { it.title.lowercase() }

    fun delete(track: Track) {
        track.dir.deleteRecursively()
    }
}
