package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FriendlyTest {
    @Test fun offlineIsSaidPlainly() {
        val p = Friendly.problem("No internet connection")
        assertEquals("No connection right now", p.title)
        assertTrue(p.canCheck)
    }

    @Test fun youtubeBlockingIsABreakNotAnError() {
        assertEquals("YouTube needs a short break", Friendly.problem("YouTube is asking for a captcha (too many requests). Try again later.").title)
        assertEquals("YouTube needs a short break", Friendly.problem("Sign in to confirm you're not a bot").title)
    }

    @Test fun aMissingVideoDoesNotOfferCheckEverything() {
        val p = Friendly.problem("This content is not available.")
        assertEquals("This video isn't available", p.title)
        assertFalse(p.canCheck)
    }

    @Test fun technicalTextHidesBehindDetails() {
        val raw = "java.lang.IllegalStateException: HTTP 500 for https://example"
        val p = Friendly.problem(raw)
        assertEquals("That didn't work", p.title)
        assertFalse(p.detail.contains("java.lang"))
        assertEquals(raw, p.tech)
    }

    @Test fun aPlainSentenceFromTheServerIsKept() {
        // Kids rules and parent messages come as sentences already: say them as they are.
        val p = Friendly.problem("This channel isn't on your list yet.")
        assertEquals("This channel isn't on your list yet.", p.detail)
        assertNull(p.tech)
    }

    @Test fun serverAwayIsNotScary() {
        assertEquals("The home server didn't answer", Friendly.problem("Server error 502").title)
        assertEquals("The home server doesn't know this device", Friendly.problem("Server rejected the token").title)
    }

    @Test fun emptyScreensSplitTitleAndHint() {
        val e = Friendly.empty("No playlists yet.\n\nMake one here, or long-press a video.")
        assertEquals("No playlists yet.", e.title)
        assertEquals("Make one here, or long-press a video.", e.hint)
        assertEquals("🎵", e.emoji)
        val one = Friendly.empty("No results")
        assertEquals("No results", one.title)
        assertNull(one.hint)
        assertEquals("Nothing found yet.", Friendly.empty("Nothing found yet. Pull down to refresh.").title)
    }
}
