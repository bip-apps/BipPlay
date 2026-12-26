package app.bipplay.ui

import app.bipplay.data.VideoItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BipMomentPolicyTest {
    private fun v(id: String, duration: Long, held: Boolean = false) =
        VideoItem(id, id, "Channel", null, null, duration, -1, null, null, held = held)
    private fun r(id: String, duration: Long, held: Boolean = false) =
        MomentPick(v(id, duration, held), "From recommendations")

    @Test fun timeBudgetIsStrict() {
        val picks = BipMomentPolicy.picks(listOf(r("boundary", 300), r("long", 301), r("unknown", 0),
            r("negative", -1), r("held", 100, true), r("short", 120)), emptyList(), 5)
        assertEquals(listOf("boundary", "short"), picks.map { it.video.url })
    }
    @Test fun confirmedEpisodeFirstAndNoDuplicates() {
        val e = v("next", 600)
        val picks = BipMomentPolicy.picks(listOf(r("new", 500), r("next", 600)),
            listOf(v("uncertain", 200) to "Possible next episode", e to "Next episode available · E2"), 15)
        assertEquals(listOf("next", "new"), picks.map { it.video.url })
        assertTrue(picks.first().nextEpisode)
    }
    @Test fun watchedVideosExcludedAndEmptyOrInvalidBudgetSafe() {
        assertTrue(BipMomentPolicy.picks(listOf(r("watched", 120)), emptyList(), 15, setOf("watched")).isEmpty())
        assertTrue(BipMomentPolicy.picks(listOf(r("new", 60)), emptyList(), 0).isEmpty())
        assertTrue(BipMomentPolicy.picks(emptyList(), emptyList(), 30).isEmpty())
    }
    @Test fun boundedAlternativesPreserveRecommendationOrder() {
        val list = (1..20).map { r("video$it", 60L) }
        val picks = BipMomentPolicy.picks(list, emptyList(), 5)
        assertEquals(list.take(8), picks)
    }
}
