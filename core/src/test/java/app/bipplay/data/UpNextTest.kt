package app.bipplay.data

import app.bipplay.player.QueuedItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpNextTest {
    private fun v(url: String, dur: Long = 300) = VideoItem(url, "T $url", "U", null, null, dur, -1, null, null)
    private fun q(url: String, current: Boolean) = QueuedItem(url, "Q $url", "U", null, current)

    @Test fun theQueueComesFirst() {
        val p = UpNext.pick(listOf(q("a", true), q("b", false)), listOf(v("r")), autoplay = false, ours = false)!!
        assertEquals("b", p.video.url)
        assertTrue(p.playsByItself)
    }

    @Test fun withAutoplayTheNextEpisodeBeatsRelated() {
        val p = UpNext.pick(listOf(q("a", true)), listOf(v("r")), autoplay = true, ours = false, episode = v("ep2"))!!
        assertEquals("ep2", p.video.url)
    }

    @Test fun relatedSkipsWhatWasPlayedAndLives() {
        val p = UpNext.pick(listOf(q("r1", false), q("a", true)), listOf(v("r1"), v("live", 0), v("r2")),
            autoplay = true, ours = false)!!
        assertEquals("r2", p.video.url)
    }

    @Test fun autoplayOffOffersButDoesNotPlayByItself() {
        val p = UpNext.pick(listOf(q("a", true)), listOf(v("r")), autoplay = false, ours = false, episode = v("ep2"))!!
        assertEquals("r", p.video.url)
        assertFalse(p.playsByItself)
    }

    @Test fun neverAfterTheFamilysOwnVideos() {
        assertNull(UpNext.pick(listOf(q("a", true), q("b", false)), listOf(v("r")), autoplay = true, ours = true))
    }

    @Test fun onlyNearTheEndOfARealVideo() {
        assertFalse(UpNext.showNow(100_000, 300_000))
        assertTrue(UpNext.showNow(290_000, 300_000))
        assertFalse(UpNext.showNow(25_000, 30_000)) // a 30 s clip: no card
    }
    @Test fun uncertainEpisodeNeverAutoplays() {
        val p = UpNext.pick(listOf(q("a", true)), listOf(v("related")), autoplay = true, ours = false,
            possibleEpisode = v("other"), recognizedSeries = true)!!
        assertEquals("other", p.video.url)
        assertFalse(p.playsByItself)
        assertTrue(p.reviewSource)
    }

    @Test fun recognizedSeriesWithNoMatchOffersRelatedManually() {
        val p = UpNext.pick(listOf(q("a", true)), listOf(v("r")), autoplay = true, ours = false,
            recognizedSeries = true)!!
        assertFalse(p.playsByItself)
    }

    @Test fun confirmedEpisodeAvailableWhenAutoplayDisabled() {
        val p = UpNext.pick(listOf(q("a", true)), listOf(v("r")), autoplay = false, ours = false,
            episode = v("ep2"), recognizedSeries = true)!!
        assertEquals("ep2", p.video.url)
        assertFalse(p.playsByItself)
    }
}
