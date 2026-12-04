package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** The public build: automatic copies are opt-in (the family's build keeps them on). */
class DefaultsTest {
    @Test fun publicBuildKeepsAutomaticCopiesOff() {
        assertFalse(Defaults.AUTO_COPIES)
    }

    @Test fun theNoteIsOnePlainLine() {
        assertEquals(
            "Keeps copies for your household only, where your country's law allows private copies.",
            Defaults.AUTO_COPIES_NOTE,
        )
    }
}
