package app.bipplay.player

import androidx.media3.common.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The play queue owned by [PlaybackService], shared with the UI.
 *
 * ExoPlayer only ever holds the current (resolved) video, so the MediaController's timeline
 * cannot show what is queued. The service publishes its real queue here and registers
 * [Controls] to change it. Service and UI run in the same process (see the manifest).
 * All calls happen on the main thread.
 */
object PlayQueue {
    private val _items = MutableStateFlow<List<QueuedItem>>(emptyList())
    val items: StateFlow<List<QueuedItem>> = _items

    /** Number of videos after the current one. */
    val upcoming: Int
        get() = _items.value.let { list -> list.size - 1 - list.indexOfFirst { it.current } }
            .coerceAtLeast(0)

    interface Controls {
        /** Next video in the queue; returns false when there is none. */
        fun next(): Boolean
        /** Restarts the video, or goes to the previous one when near the start. */
        fun previous()
        fun playAt(index: Int)
        fun remove(index: Int)
        fun move(from: Int, to: Int)
        fun playNext(item: MediaItem)
        fun clearUpcoming()
        /** Sleep timer "end of video": pause when the current video ends instead of advancing. */
        fun stopAfterCurrent(enabled: Boolean)
    }

    @Volatile internal var controls: Controls? = null

    internal fun publish(queue: List<MediaItem>, index: Int) {
        _items.value = queue.mapIndexed { i, media ->
            QueuedItem(
                url = media.mediaId,
                title = media.mediaMetadata.title?.toString() ?: "Untitled video",
                uploader = media.mediaMetadata.artist?.toString() ?: "",
                artwork = media.mediaMetadata.artworkUri?.toString(),
                current = i == index,
            )
        }
    }
}
