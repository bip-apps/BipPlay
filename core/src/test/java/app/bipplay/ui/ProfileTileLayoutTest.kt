package app.bipplay.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfileTileLayoutTest {
    @Test fun portraitPhonesUseTwoGenerousTiles() {
        listOf(288f, 328f, 379f).forEach { width ->
            val spec = ProfileTileLayout.calculate(width, false)
            assertEquals(2, spec.columns)
            assertTrue(spec.width >= 138f)
            assertTrue(spec.columns * spec.width + (spec.columns - 1) * spec.gap <= width + .01f)
        }
    }

    @Test fun smallWindowsAndLargeTextAvoidCrampedColumns() {
        assertEquals(1, ProfileTileLayout.calculate(230f, false).columns)
        assertEquals(1, ProfileTileLayout.calculate(328f, false, 1.8f).columns)
    }

    @Test fun televisionGetsLargeTilesButNotAnUnboundedRow() {
        for (width in listOf(640f, 880f, 1200f, 1240f)) {
            val spec = ProfileTileLayout.calculate(width, true)
            assertTrue(spec.columns in 3..5)
            assertTrue(spec.width >= 166f)
            assertTrue(spec.columns * spec.width + (spec.columns - 1) * spec.gap <= width + .01f)
        }
    }
}
