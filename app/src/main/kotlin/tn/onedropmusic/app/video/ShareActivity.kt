package tn.onedropmusic.app.video

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import tn.onedropmusic.app.MainActivity
import tn.onedropmusic.app.R

/**
 * "Share → OneDrop" from Instagram or YouTube (they share the link as text). No screen of its own:
 * an Instagram or YouTube link goes to the app, which downloads it at once and opens it when it's
 * ready ([VideoActions.add]); anything else is turned down with a toast, the app left closed.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = VideoLink.find(intent?.getStringExtra(Intent.EXTRA_TEXT))
            ?: VideoLink.find(intent?.getStringExtra(Intent.EXTRA_SUBJECT))
        if (link == null) {
            Toast.makeText(this, R.string.video_only_instagram_youtube, Toast.LENGTH_LONG).show()
        } else {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_VIDEO_LINK, link.url),
            )
        }
        finish()
    }
}
