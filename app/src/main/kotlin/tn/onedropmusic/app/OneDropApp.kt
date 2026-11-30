package tn.onedropmusic.app

import android.app.Application
import tn.onedropmusic.app.music.Catalog
import tn.onedropmusic.app.music.MusicDb
import tn.onedropmusic.app.music.download.Downloads
import tn.onedropmusic.app.ui.initThumbnails

/** Readies what the screens and the services share (nothing slow: Python starts on its first call). */
class OneDropApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Catalog.init(this)
        MusicDb.init(this)
        Downloads.init(this)
        initThumbnails(this)
        // The YouTube listening of 0.1 (now the music player, Media3's own channel).
        getSystemService(android.app.NotificationManager::class.java).deleteNotificationChannel("listening")
    }
}
