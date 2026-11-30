package tn.onedropmusic.app.separate

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * The songs to separate, one after the other, by [SeparationService]. The screens watch [jobs]
 * (progress, errors) and [libraryChanged] (a song was added).
 */
object Jobs {
    enum class Stage { QUEUED, MODELS, DOWNLOADING, PREPARING, SEPARATING, CHORDS, DONE, FAILED, CANCELLED }

    sealed class Source {
        data class YouTube(val videoId: String) : Source()
        /**
         * A file on the phone: an imported copy in the app's cache (deleted once separated), or a
         * downloaded song ([keep]: left where it is).
         */
        data class LocalFile(val path: String, val keep: Boolean = false) : Source()
    }

    data class Job(
        val id: String,  // the track's id: the YouTube video's, or "import-<uuid>"
        val title: String,
        val source: Source,
        /** The song's cover (YouTube Music's square one), saved with the stems; else YouTube's thumbnail. */
        val thumbnail: String? = null,
        val stage: Stage = Stage.QUEUED,
        val progress: Float = 0f,  // of the current stage, 0..1
        val message: String? = null,
    ) {
        val active: Boolean get() = stage != Stage.DONE && stage != Stage.FAILED && stage != Stage.CANCELLED
    }

    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs

    private val _libraryChanged = MutableStateFlow(0)
    val libraryChanged: StateFlow<Int> = _libraryChanged

    /** Queues [job] (unless the same song is already queued or running) and starts the service. */
    fun add(context: Context, job: Job) {
        var added = false
        _jobs.update { list ->
            if (list.any { it.id == job.id && it.active }) list
            else (list.filter { it.id != job.id } + job).also { added = true }
        }
        if (added) ContextCompat.startForegroundService(context, Intent(context, SeparationService::class.java))
    }

    fun cancel(context: Context, id: String) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.stage == Stage.QUEUED) {
            update(id) { it.copy(stage = Stage.CANCELLED) }
        } else if (job.active) {
            context.startService(Intent(context, SeparationService::class.java).setAction(SeparationService.ACTION_CANCEL).putExtra("id", id))
        }
    }

    /** Removes a finished, failed or cancelled job from the list. */
    fun dismiss(id: String) {
        _jobs.update { list -> list.filter { it.id != id || it.active } }
    }

    internal fun next(): Job? = _jobs.value.firstOrNull { it.stage == Stage.QUEUED }

    internal fun get(id: String): Job? = _jobs.value.firstOrNull { it.id == id }

    internal fun update(id: String, change: (Job) -> Job) {
        _jobs.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    internal fun trackAdded() {
        _libraryChanged.update { it + 1 }
    }
}
