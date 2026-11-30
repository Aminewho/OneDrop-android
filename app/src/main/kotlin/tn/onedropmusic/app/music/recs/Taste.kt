package tn.onedropmusic.app.music.recs

import tn.onedropmusic.app.music.Name
import tn.onedropmusic.app.music.Play
import tn.onedropmusic.app.music.Song
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * What the user likes, from what they do (on the phone only): a score per song and per artist.
 *
 * Song: 3·liked + 2·in a playlist + 1·downloaded + Σ plays × 0.5^(age / 30 days) × the part
 * listened − 0.7 × skips (left within 30 s, also fading with age).
 * Artist: the sum of their songs' scores (when above 0) + 3·followed + 2·an album of theirs saved.
 */
class Taste(
    val songScore: Map<String, Double>,
    val artistScore: Map<String, Double>,
    /** Every song the user played, liked, downloaded or put in a playlist. */
    val songs: Map<String, Song>,
    val artistNames: Map<String, String>,
    /** Played at least once. */
    val played: Set<String>,
    /** Played in the last 2 hours. */
    val recent: Set<String>,
    /** Skipped twice or more: never proposed. */
    val skipped: Set<String>,
    /** Songs and artists hidden ("Not interested"). */
    val hidden: Set<String>,
    val followed: Set<String>,
) {
    val isEmpty: Boolean get() = songScore.values.none { it > 0 } && followed.isEmpty()

    fun topSongs(n: Int): List<Song> =
        songScore.entries.filter { it.value > 0 }.sortedByDescending { it.value }.mapNotNull { songs[it.key] }.take(n)

    fun topArtists(n: Int): List<String> =
        artistScore.entries.filter { it.value > 0 }.sortedByDescending { it.value }.map { it.key }.take(n)

    /** A song that may be proposed: not hidden (nor its artist), not skipped twice. */
    fun allowed(song: Song): Boolean =
        song.id !in hidden && song.id !in skipped && song.artists.none { it.id != null && it.id in hidden }

    companion object {
        const val HALF_LIFE_DAYS = 30.0
        private const val DAY_MS = 86_400_000.0

        fun build(
            now: Long,
            plays: List<Play>,
            playedSongs: List<Song>,
            liked: List<Song>,
            inPlaylists: List<Song>,
            downloaded: List<Song>,
            followed: Set<String>,
            followedNames: Map<String, String> = emptyMap(),
            savedAlbumArtists: List<Name>,
            hidden: Set<String>,
        ): Taste {
            val songs = HashMap<String, Song>()
            (playedSongs + liked + inPlaylists + downloaded).forEach { songs[it.id] = it }
            val score = HashMap<String, Double>()
            fun add(id: String, v: Double) = score.merge(id, v, Double::plus)
            liked.forEach { add(it.id, 3.0) }
            inPlaylists.distinctBy { it.id }.forEach { add(it.id, 2.0) }
            downloaded.forEach { add(it.id, 1.0) }
            val skips = HashMap<String, Int>()
            val recent = HashSet<String>()
            for (p in plays) {
                val age = max(0.0, (now - p.at) / DAY_MS)
                val fade = 0.5.pow(age / HALF_LIFE_DAYS)
                if (p.skipped) {
                    add(p.songId, -0.7 * fade)
                    skips.merge(p.songId, 1, Int::plus)
                } else {
                    val part = if (p.durationMs > 0) min(1.0, p.listenedMs.toDouble() / p.durationMs) else 1.0
                    add(p.songId, fade * part)
                }
                if (now - p.at < 2 * 3_600_000L) recent += p.songId
            }
            val artist = HashMap<String, Double>()
            val names = HashMap<String, String>(followedNames)
            for ((id, s) in score) {
                if (s <= 0) continue
                songs[id]?.artists?.forEach { a ->
                    if (a.id != null) {
                        artist.merge(a.id, s, Double::plus)
                        names[a.id] = a.name
                    }
                }
            }
            followed.forEach { artist.merge(it, 3.0, Double::plus) }
            savedAlbumArtists.forEach { a ->
                if (a.id != null) {
                    artist.merge(a.id, 2.0, Double::plus)
                    names[a.id] = a.name
                }
            }
            return Taste(
                songScore = score,
                artistScore = artist,
                songs = songs,
                artistNames = names,
                played = plays.map { it.songId }.toSet(),
                recent = recent,
                skipped = skips.filterValues { it >= 2 }.keys,
                hidden = hidden,
                followed = followed,
            )
        }
    }
}
