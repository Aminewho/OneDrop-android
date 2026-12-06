package tn.onedropmusic.app.video

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * The videos being downloaded ([VideoDownloadService] does it, one at a time): Library › Videos shows
 * them above the videos, with their progress.
 */
object VideoDownloads {
    enum class Stage { QUEUED, DOWNLOADING, FINISHING, DONE, FAILED, CANCELLED }

    data class Job(
        val link: VideoLink,
        val stage: Stage = Stage.QUEUED,
        val progress: Float = 0f,
        /** Why it failed, for the user. */
        val message: String? = null,
        /** Opened in the player when it's ready (if the app is in front then). */
        val open: Boolean = true,
        /** This download: the same link added again after a Cancel is another one (the first may still be stopping). */
        val serial: Long = serials.incrementAndGet(),
    ) {
        val id: String get() = link.id
        val active: Boolean get() = stage == Stage.QUEUED || stage == Stage.DOWNLOADING || stage == Stage.FINISHING
        /** Cancel stops it: not once it's being saved. */
        val cancellable: Boolean get() = stage == Stage.QUEUED || stage == Stage.DOWNLOADING
    }

    private val serials = AtomicLong()

    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs

    /** Bumped when a video is added to the library (or removed). */
    private val _changed = MutableStateFlow(0)
    val changed: StateFlow<Int> = _changed

    /** The id of each video just downloaded, whose job asked to open it. */
    private val _ready = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val ready: SharedFlow<String> = _ready

    /**
     * Queues [link] (unless it's being downloaded already) and starts the service. On the main
     * thread: the service decides there that its queue has ended.
     */
    fun add(context: Context, link: VideoLink, open: Boolean = true) {
        var added = false
        _jobs.update { list ->
            if (list.any { it.id == link.id && it.active }) list
            else (list.filter { it.id != link.id } + Job(link, open = open)).also { added = true }
        }
        if (added) ContextCompat.startForegroundService(context, Intent(context, VideoDownloadService::class.java))
    }

    /**
     * Cancels [id]'s download: shown cancelled at once. The service stops it as soon as yt-dlp hands
     * back (seconds: it doesn't wait for a server that refuses, nor for its own pause before trying again).
     */
    fun cancel(context: Context, id: String) {
        val job = _jobs.value.firstOrNull { it.id == id && it.cancellable } ?: return
        if (stop(job.serial) == Stage.DOWNLOADING) {
            // Its notification says so at once too.
            context.startService(Intent(context, VideoDownloadService::class.java).setAction(VideoDownloadService.ACTION_CANCEL))
        }
    }

    /** Marks the job [serial] cancelled if Cancel can still stop it; its stage before, null if it couldn't. */
    internal fun stop(serial: Long): Stage? {
        var before: Stage? = null
        _jobs.update { list ->
            before = null
            list.map { job ->
                if (job.serial == serial && job.cancellable) {
                    before = job.stage
                    job.copy(stage = Stage.CANCELLED)
                } else job
            }
        }
        return before
    }

    fun dismiss(id: String) = _jobs.update { list -> list.filter { it.id != id || it.active } }

    internal fun next(): Job? = _jobs.value.firstOrNull { it.stage == Stage.QUEUED }

    /** True when the job [serial] was cancelled (or is gone). */
    internal fun cancelled(serial: Long) = _jobs.value.none { it.serial == serial && it.stage != Stage.CANCELLED }

    /**
     * Changes the job [serial], unless it was cancelled meanwhile: a cancelled job stays cancelled
     * (not back to downloading, nor on to saving). False then.
     */
    internal fun update(serial: Long, change: (Job) -> Job): Boolean {
        var changed = false
        _jobs.update { list ->
            changed = false
            list.map { job ->
                if (job.serial == serial && job.stage != Stage.CANCELLED) {
                    changed = true
                    change(job)
                } else job
            }
        }
        return changed
    }

    internal fun finished(serial: Long) {
        val job = _jobs.value.firstOrNull { it.serial == serial }
        // Done: off the list (the video is in the library now).
        _jobs.update { list -> list.filter { it.serial != serial } }
        _changed.value++
        if (job?.open == true) _ready.tryEmit(job.id)
    }

    fun libraryChanged() {
        _changed.value++
    }
}
