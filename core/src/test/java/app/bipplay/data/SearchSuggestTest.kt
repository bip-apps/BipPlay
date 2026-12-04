package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Suggestions while typing come from this device only, in a clear order, with the typed part marked. */
class SearchSuggestTest {
    private fun texts(l: List<SearchSuggest.Suggestion>) = l.map { it.text }

    @Test fun historyFirstStartingWithThenWordThenContains() {
        val history = listOf("best of lofi", "lofi hip hop", "chillofi", "jazz")
        val s = SearchSuggest.suggest("lofi", history)
        assertEquals(listOf("lofi hip hop", "best of lofi", "chillofi"), texts(s))
    }

    @Test fun thenPlaylistsChannelsSources() {
        val s = SearchSuggest.suggest(
            "na", history = listOf("nature sounds"),
            playlists = listOf(SearchSuggest.Named("Naps", "p1")),
            channels = listOf(SearchSuggest.Named("National Geographic", "https://yt/ng")),
            sources = listOf(SearchSuggest.Named("NASA", "NASA")),
        )
        assertEquals(listOf("nature sounds", "Naps", "National Geographic", "NASA"), texts(s))
        assertEquals(listOf(SearchSuggest.Kind.HISTORY, SearchSuggest.Kind.PLAYLIST, SearchSuggest.Kind.CHANNEL, SearchSuggest.Kind.SOURCE),
            s.map { it.kind })
        assertEquals("p1", s[1].target)
    }

    @Test fun matchIsMarkedForHighlighting() {
        val s = SearchSuggest.suggest("hip", listOf("lofi hip hop")).single()
        assertEquals(5..7, s.match)
        assertEquals("hip", s.text.substring(s.match!!.first, s.match!!.last + 1))
    }

    @Test fun accentsAndCaseDontMatter() {
        val s = SearchSuggest.suggest("ete", listOf("Été en France")).single()
        assertEquals(0..2, s.match)
    }

    @Test fun noDoublesAndNotTheTypedTextItself() {
        val s = SearchSuggest.suggest("orcas", listOf("orcas", "Orcas hunting"),
            playlists = listOf(SearchSuggest.Named("orcas hunting", "p")))
        assertEquals(listOf("Orcas hunting"), texts(s))
    }

    @Test fun emptyShowsRecentSearches() {
        assertEquals(listOf("a", "b"), texts(SearchSuggest.suggest(" ", listOf("a", "b", "c"), limit = 2)))
    }

    @Test fun limitIsKept() {
        assertEquals(3, SearchSuggest.suggest("a", (1..10).map { "a$it" }, limit = 3).size)
    }

    @Test fun didYouMeanFromKnownWords() {
        val known = listOf("dinosaurs for kids", "Dinosaurs: the movie", "volcanoes")
        assertEquals("dinosaurs", SearchSuggest.didYouMean("dinosuars", known))
        assertEquals("volcanoes kids", SearchSuggest.didYouMean("volcanos kids", known))
    }

    @Test fun didYouMeanStaysQuietWhenNothingIsClose() {
        assertNull(SearchSuggest.didYouMean("trains", listOf("dinosaurs", "volcanoes")))
        assertNull(SearchSuggest.didYouMean("dinosaurs", listOf("dinosaurs")))
        assertNull(SearchSuggest.didYouMean("abc", listOf("abd")))
        assertNull(SearchSuggest.didYouMean("anything", emptyList()))
    }

    @Test fun distanceCountsASwapOnce() {
        assertEquals(1, SearchSuggest.distance("ab", "ba"))
        assertEquals(3, SearchSuggest.distance("kitten", "sitting"))
    }
}
