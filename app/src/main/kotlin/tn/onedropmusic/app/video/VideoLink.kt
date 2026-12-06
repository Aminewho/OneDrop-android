package tn.onedropmusic.app.video

/**
 * An Instagram or YouTube video's link, found in what was shared or pasted (the link decides the
 * site, not the button tapped). [url] is the link made plain (no username, no share parameters):
 * the same video shared twice is the same [id].
 */
data class VideoLink(val site: Site, val code: String, val url: String) {
    enum class Site { INSTAGRAM, YOUTUBE }

    /** Its folder in the library (videos/<id>/). */
    val id: String get() = (if (site == Site.INSTAGRAM) "ig-" else "yt-") + code

    companion object {
        // /reel/, /reels/, /p/ (a post with a video), /tv/; also /<username>/reel/ (seen on the web).
        private val INSTAGRAM = Regex("""(?:https?://)?(?:www\.|m\.)?instagram\.com/(?:[A-Za-z0-9._]+/)?(reels?|p|tv)/([A-Za-z0-9_-]+)""")
        private val YOUTUBE = Regex(
            """(?:https?://)?(?:www\.|m\.|music\.)?(?:youtube\.com/(?:watch\?(?:[^\s#]*&)?v=|shorts/|embed/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})""",
        )
        private val ANY_LINK = Regex("""https?://\S+""")

        /** The first Instagram or YouTube video link in [text], or null. */
        fun find(text: String?): VideoLink? {
            if (text.isNullOrBlank()) return null
            val instagram = INSTAGRAM.find(text)
            val youtube = YOUTUBE.find(text)
            val first = listOfNotNull(instagram, youtube).minByOrNull { it.range.first } ?: return null
            return if (first === instagram) {
                val kind = if (first.groupValues[1].startsWith("reel")) "reel" else first.groupValues[1]
                val code = first.groupValues[2]
                VideoLink(Site.INSTAGRAM, code, "https://www.instagram.com/$kind/$code/")
            } else {
                val code = first.groupValues[1]
                VideoLink(Site.YOUTUBE, code, "https://www.youtube.com/watch?v=$code")
            }
        }

        /** Whether [text] has a link at all (to tell "not a link" from "not one of ours"). */
        fun hasLink(text: String?): Boolean = text != null && ANY_LINK.containsMatchIn(text)
    }
}
