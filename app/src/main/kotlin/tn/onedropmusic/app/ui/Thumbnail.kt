package tn.onedropmusic.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.library.Track
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * A picture from a file or the web (video thumbnails): a few lines instead of an image library
 * (APK size). While it loads, or if it can't, a gradient with a note.
 */
@Composable
fun Thumbnail(source: String?, modifier: Modifier = Modifier, seed: String = source ?: "") {
    val bitmap by produceState(source?.let { cache.get(it) }, source) {
        if (value == null && source != null) value = withContext(Dispatchers.IO) { load(source) }?.also { cache.put(source, it) }
    }
    val image = bitmap
    if (image != null) {
        Image(image.asImageBitmap(), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Placeholder(seed, modifier)
    }
}

/** A song's picture: the one saved with it, else YouTube's (songs separated before it was saved), else none. */
@Composable
fun Artwork(track: Track, modifier: Modifier = Modifier) {
    val saved = track.thumbnailFile
    Thumbnail(if (saved.isFile) saved.absolutePath else youTubeThumbnail(track.id), modifier, seed = track.title)
}

@Composable
private fun Placeholder(seed: String, modifier: Modifier) {
    val hue = ((seed.hashCode() % 360) + 360) % 360
    val color = Color.hsv(hue.toFloat(), 0.45f, 0.45f)
    Box(
        modifier.background(Brush.linearGradient(listOf(color, Color(0xFF1A1A20)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(AppIcons.Note, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(22.dp))
    }
}

/** YouTube's thumbnail for a video id (11 characters), else null (an imported file). */
fun youTubeThumbnail(id: String): String? =
    if (Regex("[A-Za-z0-9_-]{11}").matches(id)) "https://i.ytimg.com/vi/$id/mqdefault.jpg" else null

/** Saves YouTube's thumbnail of [videoId] into [file], to show the song offline; false if it can't. */
fun saveThumbnail(videoId: String, file: File): Boolean = runCatching {
    val url = youTubeThumbnail(videoId) ?: return false
    val part = File(file.path + ".part")
    open(url).use { input -> part.outputStream().use { input.copyTo(it) } }
    part.renameTo(file)
}.getOrDefault(false)

/** The picture at [source] if it was shown already (a notification's artwork), else null. */
fun cachedThumbnail(source: String): Bitmap? = cache.get(source)

private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

private fun open(url: String): java.io.InputStream {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 10_000
    return object : java.io.FilterInputStream(connection.inputStream) {
        override fun close() {
            super.close()
            connection.disconnect()
        }
    }
}

private fun load(source: String): Bitmap? = runCatching {
    if (source.startsWith("/")) BitmapFactory.decodeFile(source) else open(source).use { BitmapFactory.decodeStream(it) }
}.getOrNull()
