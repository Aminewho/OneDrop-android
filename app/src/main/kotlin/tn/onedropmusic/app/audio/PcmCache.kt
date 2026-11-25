package tn.onedropmusic.app.audio

import android.content.Context
import tn.onedropmusic.app.library.Track
import java.io.File

/**
 * Where the player keeps the stems decoded (16-bit, 48 kHz, stereo: 11 MB a minute per stem), so a
 * song opened again starts at once. In the app's cache folder (Android may empty it when space is
 * short); the songs opened least recently go first beyond [MAX_BYTES].
 */
class PcmCache(context: Context) {
    private val root = File(context.cacheDir, "pcm").apply { mkdirs() }

    /** The cache file for a stem; its name changes when the Opus file does, so a new one is decoded. */
    fun fileFor(track: Track, stem: String): File {
        val opus = track.stemFile(stem)
        return File(File(root, track.id), "$stem-${opus.length()}-${opus.lastModified()}.pcm")
    }

    /** Before opening [track]: drop its outdated files, mark it as used, keep the cache under the limit. */
    fun prepare(track: Track) {
        val dir = File(root, track.id).apply { mkdirs() }
        val current = track.stems.map { fileFor(track, it).name }.toSet()
        dir.listFiles().orEmpty().filter { it.name !in current }.forEach { it.delete() }
        dir.setLastModified(System.currentTimeMillis())

        val others = root.listFiles { f -> f.isDirectory && f != dir }.orEmpty().sortedBy { it.lastModified() }
        var total = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        for (old in others) {
            if (total <= MAX_BYTES) break
            total -= old.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            old.deleteRecursively()
        }
    }

    fun remove(trackId: String) {
        File(root, trackId).deleteRecursively()
    }

    companion object {
        const val MAX_BYTES = 1_500_000_000L  // ~ 5 songs of 5 minutes
    }
}
