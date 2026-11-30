package tn.onedropmusic.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tn.onedropmusic.app.library.Track
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Pictures from a file or the web (covers, artists, video thumbnails): a few lines instead of an
 * image library (APK size). Kept in memory (24 MB) and on disk (the app's cache, 64 MB), so a
 * page seen before shows its pictures at once, also offline. While it loads, or if it can't, a
 * gradient with an icon.
 */
@Composable
fun Thumbnail(source: String?, modifier: Modifier = Modifier, seed: String = source ?: "", icon: ImageVector = AppIcons.Note) {
    val image = rememberBitmap(source)
    if (image != null) {
        Image(image.asImageBitmap(), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Placeholder(seed, modifier, icon)
    }
}

/** The picture at [source], once loaded (null meanwhile, or if it can't be). */
@Composable
fun rememberBitmap(source: String?): Bitmap? {
    val bitmap by produceState(source?.let { cache.get(it) }, source) {
        // A new source in the same place (the next song): its picture, not the last one's.
        value = source?.let { cache.get(it) }
        if (value == null && source != null) value = withContext(Dispatchers.IO) { load(source) }?.also { cache.put(source, it) }
    }
    return bitmap
}

/** A song's picture: the one saved with it, else YouTube's (songs separated before it was saved), else none. */
@Composable
fun Artwork(track: Track, modifier: Modifier = Modifier) {
    val saved = track.thumbnailFile
    Thumbnail(if (saved.isFile) saved.absolutePath else youTubeThumbnail(track.id), modifier, seed = track.title)
}

@Composable
private fun Placeholder(seed: String, modifier: Modifier, icon: ImageVector) {
    val hue = ((seed.hashCode() % 360) + 360) % 360
    val color = Color.hsv(hue.toFloat(), 0.45f, 0.45f)
    Box(
        modifier.background(Brush.linearGradient(listOf(color, Color(0xFF1A1A20)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(22.dp))
    }
}

/** Four covers in a square (a playlist's), or one if there are fewer. */
@Composable
fun Mosaic(covers: List<String>, modifier: Modifier = Modifier, seed: String = "", icon: ImageVector = AppIcons.Note) {
    if (covers.size < 4) {
        Thumbnail(covers.firstOrNull(), modifier, seed = seed, icon = icon)
        return
    }
    Column(modifier) {
        for (row in 0..1) {
            Row(Modifier.weight(1f)) {
                for (col in 0..1) Thumbnail(covers[row * 2 + col], Modifier.weight(1f).fillMaxSize(), seed = seed)
            }
        }
    }
}

/** A colour of the picture for a background (its average, made deep enough for white text). */
fun deepColor(bitmap: Bitmap): Color {
    val small = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
    var r = 0f
    var g = 0f
    var b = 0f
    for (x in 0 until 8) for (y in 0 until 8) {
        val p = small.getPixel(x, y)
        r += (p shr 16 and 0xFF)
        g += (p shr 8 and 0xFF)
        b += (p and 0xFF)
    }
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((r / 64).toInt(), (g / 64).toInt(), (b / 64).toInt(), hsv)
    return Color.hsv(hsv[0], (hsv[1] * 1.2f).coerceIn(0.25f, 0.85f), hsv[2].coerceIn(0.28f, 0.42f))
}

/** YouTube's thumbnail for a video id (11 characters), else null (an imported file). */
fun youTubeThumbnail(id: String): String? =
    if (Regex("[A-Za-z0-9_-]{11}").matches(id)) "https://i.ytimg.com/vi/$id/mqdefault.jpg" else null

/** Saves the picture at [url] (by default YouTube's thumbnail of [videoId]) into [file], to show it offline; false if it can't. */
fun saveThumbnail(videoId: String, file: File, url: String? = youTubeThumbnail(videoId)): Boolean = runCatching {
    val source = url ?: return false
    val part = File(file.path + ".part")
    open(source).use { input -> part.outputStream().use { input.copyTo(it) } }
    part.renameTo(file)
}.getOrDefault(false)

/** The picture at [source] if it was shown already (a notification's artwork), else null. */
fun cachedThumbnail(source: String): Bitmap? = cache.get(source)

/** Where pictures from the web are kept: the app's cache (set once, by the app). */
fun initThumbnails(context: Context) {
    diskDir = File(context.cacheDir, "thumbs").apply { mkdirs() }
}

private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

@Volatile
private var diskDir: File? = null
private const val DISK_BYTES = 64L * 1024 * 1024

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

private fun diskFile(url: String): File? = diskDir?.let { dir ->
    val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
    File(dir, hash)
}

private fun load(source: String): Bitmap? = runCatching {
    if (source.startsWith("/")) return@runCatching BitmapFactory.decodeFile(source)
    val file = diskFile(source)
    if (file != null && file.isFile) {
        file.setLastModified(System.currentTimeMillis())
        BitmapFactory.decodeFile(file.path)?.let { return@runCatching it }
    }
    val bytes = open(source).use { it.readBytes() }
    if (file != null) {
        runCatching {
            val part = File(file.path + ".part")
            part.writeBytes(bytes)
            part.renameTo(file)
            trimDisk()
        }
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

/** Oldest pictures out when the folder is over its size (checked now and then). */
private var writes = 0

private fun trimDisk() {
    if (++writes % 50 != 0) return
    val files = diskDir?.listFiles()?.sortedBy { it.lastModified() } ?: return
    var total = files.sumOf { it.length() }
    for (f in files) {
        if (total <= DISK_BYTES) break
        total -= f.length()
        f.delete()
    }
}
