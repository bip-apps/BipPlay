package app.bipplay.data

import app.bipplay.ui.HomeShelf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HomeShelfTest {
    private fun h(url: String, pos: Long, dur: Long, at: Long) = HistoryEntry(url, "T $url", "U", null, dur, pos, at)
    private fun v(url: String) = VideoItem(url, "S $url", "U", null, null, 0, -1, null, null)

    @Test fun startedHereComesFirstThenNextEpisodesWithoutDuplicates() {
        val history = listOf(h("a", 60_000, 600_000, 1), h("b", 120_000, 600_000, 2), h("done", 599_000, 600_000, 3))
        val cards = HomeShelf.continueCards(history, listOf(v("a") to "Resume", v("next") to "Next episode"))
        assertEquals(listOf("b", "a", "next"), cards.map { it.url })
        assertEquals(0.2f, cards[0].progress!!, 0.001f)
        assertEquals("From 2:00", cards[0].label)
        assertNull(cards[2].progress)
        assertEquals("Next episode", cards[2].label)
    }

    @Test fun greetingIsWarmAndSkipsTheSharedHomeName() {
        assertEquals("Good morning, Sam", HomeShelf.greeting(8, "Sam"))
        assertEquals("Good evening", HomeShelf.greeting(20, "Home"))
        assertEquals("Hello", HomeShelf.greeting(2, ""))
        assertEquals("Welcome", HomeShelf.greeting(14, "Guest", guest = true))
    }
}
