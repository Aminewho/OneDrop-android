@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tn.onedropmusic.app.music.player

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import org.json.JSONObject
import tn.onedropmusic.app.music.ItemJson
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.Song
import tn.onedropmusic.app.music.sized
import tn.onedropmusic.app.youtube.YouTube
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/*
 * How a song reaches the player: a downloaded song is its file; any other is "ytm:<id>", turned
 * into YouTube's audio address by yt-dlp (YouTube.stream) only when the player loads it, through
 * a cache (512 MB, the songs heard last), so a song heard again plays at once, even offline.
 */

private const val SCHEME = "ytm"
private const val SONG = "song"
/** Set on the songs "Add to queue" put in: the next ones go after them. */
internal const val QUEUED = "queued"

/** The player's item for [this] song. */
internal fun Song.toMediaItem(queued: Boolean = false): MediaItem {
    val file = MusicDb.downloaded.value[id]?.let(::File)?.takeIf { it.isFile }
    val cover = file?.let { coverFile(it) }?.takeIf { it.isFile }
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(if (file != null) Uri.fromFile(file) else Uri.parse("$SCHEME:$id"))
        .setCustomCacheKey(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artistLine)
                .setAlbumTitle(album?.name)
                .setArtworkUri(cover?.let { Uri.fromFile(it) } ?: sized(thumbnail, 544)?.let(Uri::parse))
                .setDurationMs(duration?.let { it * 1000L })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(Bundle().apply {
                    putString(SONG, ItemJson.toJson(this@toMediaItem).toString())
                    putBoolean(QUEUED, queued)
                })
                .build(),
        )
        .build()
}

/** The song a player's item is (null for an item that isn't one of ours). */
internal fun MediaItem.song(): Song? {
    mediaMetadata.extras?.getString(SONG)?.let { json -> runCatching { ItemJson.song(JSONObject(json)) }.getOrNull()?.let { return it } }
    if (mediaId.isEmpty()) return null
    return Song(mediaId, mediaMetadata.title?.toString() ?: mediaId, emptyList())
}

internal val MediaItem.queued: Boolean get() = mediaMetadata.extras?.getBoolean(QUEUED) == true

/** A downloaded song's cover: next to its file, same name, ".jpg". */
internal fun coverFile(audio: File) = File(audio.parentFile, audio.nameWithoutExtension + ".jpg")

/** YouTube's audio addresses, kept until they expire (YouTube gives about 6 hours). */
internal object Streams {
    private class Entry(val stream: YouTube.Stream, val expires: Long)

    private val entries = ConcurrentHashMap<String, Entry>()
    private const val MARGIN_MS = 30 * 60_000L

    /** Blocks (yt-dlp, 1–4 s) unless known: call off the main thread. */
    fun resolve(context: Context, id: String): YouTube.Stream {
        val now = System.currentTimeMillis()
        entries[id]?.takeIf { it.expires - now > MARGIN_MS }?.let { return it.stream }
        val stream = YouTube.stream(context, id)
        val expire = Uri.parse(stream.url).getQueryParameter("expire")?.toLongOrNull()?.times(1000) ?: (now + 5 * 3_600_000L)
        entries[id] = Entry(stream, expire)
        Loudness.put(context, id, stream.loudnessDb)
        return stream
    }

    /** The address was refused (expired, or another network): yt-dlp is asked again next time. */
    fun forget(id: String) {
        entries.remove(id)
    }
}

/** The player's audio cache: one for the app (a folder can have only one). */
internal object SongCache {
    @Volatile
    private var cache: SimpleCache? = null

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(context.cacheDir, "media"),
            LeastRecentlyUsedCacheEvictor(512L * 1024 * 1024),
            StandaloneDatabaseProvider(context),
        ).also { cache = it }
    }
}

/** Reads files directly, and "ytm:" songs through the cache, resolving their address on a miss. */
internal class SongDataSourceFactory(private val context: Context) : DataSource.Factory {
    private val files = DefaultDataSource.Factory(context)
    private val http = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(15_000)
        .setAllowCrossProtocolRedirects(false)
    private val streams = CacheDataSource.Factory()
        .setCache(SongCache.get(context))
        .setUpstreamDataSourceFactory(
            ResolvingDataSource.Factory(http) { spec ->
                if (spec.uri.scheme != SCHEME) return@Factory spec
                val id = spec.key ?: spec.uri.schemeSpecificPart
                // yt-dlp's failures (no connection, a video gone) as the player's source errors.
                val stream = try {
                    Streams.resolve(context, id)
                } catch (e: Exception) {
                    throw IOException("no audio address for $id", e)
                }
                spec.withUri(Uri.parse(stream.url)).withAdditionalHeaders(stream.headers)
            },
        )
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    override fun createDataSource(): DataSource = Switching(files.createDataSource(), streams.createDataSource())

    private class Switching(private val file: DataSource, private val stream: DataSource) : DataSource {
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            file.addTransferListener(transferListener)
            stream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val source = if (dataSpec.uri.scheme == SCHEME) stream else file
            current = source
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            try {
                current?.close()
            } finally {
                current = null
            }
        }
    }
}
