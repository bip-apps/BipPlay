package app.bipplay.data

import app.bipplay.player.QueuedItem

/**
 * The "Up next" card near the end of a video (owner, 2026-12-04: "clean and useful, not too much"). It names
 * the video that really comes next, in the order the player itself uses (PlaybackService):
 *  1. the next video in your queue;
 *  2. with autoplay on: the next episode of a series (home server, looked up separately), else the first
 *     related video not already played;
 *  3. autoplay off: nothing plays by itself, so the card offers the first related video to tap.
 * Never after one of the family's own videos (nothing plays by itself after those).
 * Plain Kotlin, unit-tested.
 */
object UpNext {
    /** Shown in the last [SHOW_MS] of a video longer than [MIN_VIDEO_MS] (and once it has ended). */
    const val SHOW_MS = 12_000L
    const val MIN_VIDEO_MS = 60_000L

    data class Pick(val video: VideoItem, val playsByItself: Boolean, val reviewSource: Boolean = false)

    fun showNow(positionMs: Long, durationMs: Long): Boolean =
        durationMs >= MIN_VIDEO_MS && positionMs >= durationMs - SHOW_MS

    /** [episode]: the series' next episode, when the home server found one (only asked with autoplay on). */
    fun pick(
        queue: List<QueuedItem>,
        related: List<VideoItem>,
        autoplay: Boolean,
        ours: Boolean,
        episode: VideoItem? = null,
        possibleEpisode: VideoItem? = null,
        recognizedSeries: Boolean = false,
    ): Pick? {
        if (ours) return null
        queue.dropWhile { !it.current }.drop(1).firstOrNull()?.let { q ->
            return Pick(VideoItem(q.url, q.title, q.uploader, null, q.artwork, 0, -1, null, null), playsByItself = true)
        }
        val played = queue.map { it.url }.toSet()
        if (autoplay && episode != null && episode.url !in played) return Pick(episode, playsByItself = true)
        if (recognizedSeries) {
            if (episode != null && episode.url !in played) return Pick(episode, playsByItself = false)
            if (possibleEpisode != null && possibleEpisode.url !in played) return Pick(possibleEpisode, false, reviewSource = true)
            // Explicit suggestion only; playback service will not autoplay a generic related video for this series.
            return related.firstOrNull { it.url !in played && it.durationSec != 0L }?.let { Pick(it, false) }
        }
        val firstRelated = related.firstOrNull { it.url !in played && it.durationSec != 0L } ?: return null
        return Pick(firstRelated, playsByItself = autoplay)
    }
}
