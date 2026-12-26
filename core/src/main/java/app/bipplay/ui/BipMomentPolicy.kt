package app.bipplay.ui

import app.bipplay.data.VideoItem

/** A small, explainable pick from existing results; never fetches or queues anything. */
data class MomentPick(val video: VideoItem, val reason: String, val nextEpisode: Boolean = false)

object BipMomentPolicy {
    val minutes = listOf(5, 15, 30, 60)

    fun picks(recommendations: List<MomentPick>, episodes: List<Pair<VideoItem, String>>,
              minutesAvailable: Int, watchedUrls: Set<String> = emptySet()): List<MomentPick> {
        if (minutesAvailable !in minutes) return emptyList()
        val maxSeconds = minutesAvailable * 60L
        val verified = episodes.filter { it.second.startsWith("Next episode available") }
            .map { (v, _) -> MomentPick(v, "Next episode from your series", nextEpisode = true) }
        return (verified + recommendations)
            .filter { it.video.durationSec in 1L..maxSeconds && !it.video.held &&
                it.video.url.isNotBlank() && it.video.url !in watchedUrls }
            .distinctBy { it.video.url }
            .take(8)
    }
}
