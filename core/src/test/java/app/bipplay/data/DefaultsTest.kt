package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The family's build keeps the automatic copies on by default (the public export turns this off). */
class DefaultsTest {
    @Test fun familyBuildKeepsAutomaticCopiesOn() {
        assertTrue(Defaults.AUTO_COPIES)
    }

    @Test fun theNoteIsOnePlainLine() {
        assertEquals(
            "Keeps copies for your household only, where your country's law allows private copies.",
            Defaults.AUTO_COPIES_NOTE,
        )
    }
}
