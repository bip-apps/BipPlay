package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Continue watching (where a video starts again) and the crash-loop guard. */
class ContinueTest {
    @Test fun resumesInTheMiddle() {
        assertEquals(754_000, ResumeRules.position(754_000, 1_800_000))
    }

    @Test fun notAtTheVeryStartNorNearTheEnd() {
        assertEquals(0, ResumeRules.position(9_000, 1_800_000))
        assertEquals(0, ResumeRules.position(1_790_000, 1_800_000))
        assertEquals(0, ResumeRules.position(1_800_000, 1_800_000))
    }

    @Test fun unknownLengthStillResumes() {
        assertEquals(60_000, ResumeRules.position(60_000, 0))
    }

    @Test fun clockText() {
        assertEquals("12:34", ResumeRules.clock(754_000))
        assertEquals("1:02:03", ResumeRules.clock(3_723_000))
        assertEquals("0:00", ResumeRules.clock(-5))
    }

    @Test fun shelfHasStartedUnfinishedNewestFirst() {
        fun h(url: String, pos: Long, dur: Long, at: Long) = HistoryEntry(url, url, "", null, dur, pos, at)
        val shelf = ResumeRules.shelf(listOf(
            h("done", 600_000, 600_000, 5), h("old", 120_000, 600_000, 1), h("new", 300_000, 600_000, 9), h("barely", 2_000, 600_000, 10),
        ))
        assertEquals(listOf("new", "old"), shelf.map { it.url })
    }

    @Test fun oneCrashReopensWhereYouWere() {
        assertFalse(CrashGuard.startFresh(listOf(1_000_000), 1_010_000))
    }

    @Test fun twoCrashesWithinAMinuteStartFresh() {
        assertTrue(CrashGuard.startFresh(listOf(1_000_000, 1_040_000), 1_045_000))
    }

    @Test fun twoCrashesFarApartDont() {
        assertFalse(CrashGuard.startFresh(listOf(1_000_000, 1_000_000 + 61_000), 1_000_000 + 62_000))
    }

    @Test fun anOldLoopIsForgotten() {
        // Crashed twice quickly yesterday, opened normally since: no reason to start fresh today.
        assertFalse(CrashGuard.startFresh(listOf(1_000_000, 1_010_000), 1_010_000 + 86_400_000))
    }

    @Test fun keepsOnlyTheLastFewCrashes() {
        assertEquals(listOf(2L, 3L, 4L), CrashGuard.add(listOf(1L, 2L, 3L), 4L))
    }
}
