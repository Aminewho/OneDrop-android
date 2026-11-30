package tn.onedropmusic.app.music.recs

import tn.onedropmusic.app.music.Song

/** A list made for the user (a mix of their artists, Discover): its songs are already chosen. */
data class Mix(
    val id: String,
    val title: String,
    val subtitle: String,
    val songs: List<Song>,
    val covers: List<String>,
)
