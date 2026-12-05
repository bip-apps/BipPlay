package app.bipplay.data

import app.bipplay.data.Checkup.Facts
import app.bipplay.data.Checkup.Fix
import app.bipplay.data.Checkup.State
import app.bipplay.data.Diagnostics.Check
import app.bipplay.data.Diagnostics.Kind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CheckupTest {
    private val allGood = listOf(
        Check("NewPipe engine", true, "OK"),
        Check("BipPlay engine", true, "OK"),
        Check("Home server (yt-dlp)", true, "OK"),
        Check("Search", true, "20 results", Kind.SEARCH),
        Check("Subscription feed (RSS)", true, "15 videos", Kind.FEED),
    )

    private fun item(items: List<Checkup.Item>, title: String) = items.first { it.title == title }

    @Test fun everythingWorks() {
        val items = Checkup.summarize(Facts(true, Checkup.Server(true, "OK"), allGood))
        assertTrue(items.all { it.state == State.OK })
        assertEquals("Everything works ✓", Checkup.headline(items))
    }

    @Test fun oneEngineDownIsStillOk() {
        // The router uses the others by itself: not a problem for the user.
        val diag = allGood.map { if (it.name == "NewPipe engine") it.copy(ok = false) else it }
        val videos = item(Checkup.summarize(Facts(true, Checkup.Server(true, "OK"), diag)), "Playing videos")
        assertEquals(State.OK, videos.state)
        assertTrue(videos.detail.contains("2 of 3"))
    }

    @Test fun turnedOffEnginesDontCount() {
        val diag = allGood.map { if (it.name == "Home server (yt-dlp)") it.copy(ok = false, skipped = true) else it }
        val videos = item(Checkup.summarize(Facts(true, null, diag)), "Playing videos")
        assertEquals(State.OK, videos.state)
    }

    @Test fun noEngineAnswersIsAProblemWithAFix() {
        val diag = allGood.map { if (it.kind == Kind.VIDEO) it.copy(ok = false) else it }
        val items = Checkup.summarize(Facts(true, Checkup.Server(true, "OK"), diag))
        val videos = item(items, "Playing videos")
        assertEquals(State.PROBLEM, videos.state)
        assertEquals(Fix.ENGINES, videos.fix)
        assertEquals("One thing needs fixing.", Checkup.headline(items))
    }

    @Test fun offlineSaysOnlyThat() {
        val items = Checkup.summarize(Facts(false, null, emptyList()))
        assertEquals(State.PROBLEM, item(items, "Internet").state)
        assertTrue(items.none { it.title == "Playing videos" })
    }

    @Test fun noServerIsFineButOffersSetUp() {
        val server = item(Checkup.summarize(Facts(true, null, allGood)), "Home server")
        assertEquals(State.SKIPPED, server.state)
        assertEquals(Fix.SERVER, server.fix)
    }

    @Test fun kidsWithoutAPinAndUpdatesAreWarnings() {
        val items = Checkup.summarize(Facts(true, Checkup.Server(true, "OK"), allGood,
            updateVersion = "0.24.0", kidsWithoutParentPin = true))
        assertEquals(Fix.UPDATE, item(items, "Updates").fix)
        assertEquals(State.WARN, item(items, "Parent PIN").state)
        assertEquals("Everything works. 2 things to look at.", Checkup.headline(items))
    }
}
