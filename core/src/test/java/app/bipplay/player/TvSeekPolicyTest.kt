package app.bipplay.player

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TvSeekPolicyTest {
    @Test fun precisionAccelerationAndClamping() {
        val duration = 7_200_000L
        assertEquals(35_000L, TvSeekPolicy.target(30_000L, duration, 1, 0))
        assertEquals(25_000L, TvSeekPolicy.target(30_000L, duration, -1, 0))
        assertTrue(TvSeekPolicy.target(30_000L, duration, 1, 15) > TvSeekPolicy.target(30_000L, duration, 1, 7))
        assertEquals(0L, TvSeekPolicy.target(1_000L, duration, -1, 20))
        assertEquals(duration, TvSeekPolicy.target(duration - 10L, duration, 1, 20))
        assertEquals(2_000L, TvSeekPolicy.target(2_000L, 0L, 1, 0))
    }
}
