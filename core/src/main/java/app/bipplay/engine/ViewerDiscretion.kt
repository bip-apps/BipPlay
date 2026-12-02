package app.bipplay.engine

/**
 * YouTube marks some videos for "viewer discretion" (InnerTube answers `CONTENT_CHECK_REQUIRED` until the
 * app confirms with `contentCheckOk` / `racyCheckOk`, as YouTube's own apps do after a tap).
 *
 * Owner decision 2026-12-02: grown-ups are asked first ("YouTube marks this video for viewer discretion.
 * Play it?"), unless they turned that off (Settings → Playback); only after Play does the engine send the
 * confirmation, for that video only. Kids: never confirmed; such a video is refused (Restricted Mode on).
 * Plain Kotlin, unit-tested.
 */
class ViewerDiscretionRequired(val videoId: String) :
    BipPlayEngine.EngineException("YouTube marks this video for viewer discretion. Open it to choose whether to play it.")

class DiscretionGate(clock: () -> Long = System::currentTimeMillis) {
    /** Videos a grown-up chose to play (in memory, 12 hours: the links are looked up again later). */
    private val confirmed = TtlCache<String, Boolean>(ttlMs = 12 * 60 * 60 * 1000L, maxEntries = 200, clock = clock)

    fun confirm(videoId: String) = confirmed.put(videoId, true)

    fun isConfirmed(videoId: String): Boolean = confirmed.get(videoId) == true

    /** Does the player request for [videoId] carry YouTube's content-check confirmation? */
    fun sendsConfirmation(videoId: String, isKid: Boolean, askFirst: Boolean): Boolean =
        !isKid && (!askFirst || isConfirmed(videoId))

    /** What a "needs viewer discretion" answer means, given whether the confirmation was sent. */
    fun onCheckRequired(videoId: String, isKid: Boolean, sentConfirmation: Boolean, reason: String): BipPlayEngine.EngineException =
        when {
            isKid -> BipPlayEngine.NotFound(reason) // refused for a kid: the video, not the engine
            !sentConfirmation -> ViewerDiscretionRequired(videoId)
            else -> BipPlayEngine.EngineException(reason) // confirmed, still refused: let another engine try
        }
}

/** The app's gate (the video screen confirms through it). */
object ViewerDiscretion {
    val gate = DiscretionGate()

    fun confirm(videoId: String) = gate.confirm(videoId)
}
