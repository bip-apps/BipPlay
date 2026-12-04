package app.bipplay.sources

import app.bipplay.data.UnifiedSearch
import app.bipplay.data.WordRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The hybrid kids search score (owner, 2026-12-02), with the real word lists (assets/kids_words.json). */
class KidsScoreTest {
    private val words = WordRules.parse(File("src/main/assets/kids_words.json").readText())

    private fun c(
        title: String = "Volcano eruption up close",
        source: String = "COMMONS",
        trust: Int = 60,
        channel: String = "Some author",
        channelUrl: String? = null,
        url: String = "https://example.org/v/1",
        kidsPool: Boolean = true,
        adult: Boolean = false,
        minLevel: String? = null,
        madeForKids: Boolean = false,
        description: String = "",
    ) = KidCandidate(url, title, channel, channelUrl, source, trust, description, adult = adult, kidsPool = kidsPool,
        minLevel = minLevel, madeForKids = madeForKids)

    private fun d(c: KidCandidate, level: KidLevel, family: FamilySignals = FamilySignals()) = KidsScore.assess(c, level, words, family).decision

    @Test fun trustedSourcesShowForEveryLevel() {
        val nasa = c(title = "Mars rover landing", source = "NASA", trust = 95)
        KidLevel.entries.forEach { assertEquals(KidDecision.SHOW, d(nasa, it), it.id) }
    }

    @Test fun ourVideosAreATrustedFamilySource() {
        val ours = c(title = "Algiers · 14 July 2026", source = "OURS", trust = 100, channel = "Your family")
        KidLevel.entries.forEach { assertEquals(KidDecision.SHOW, d(ours, it), it.id) }
        // A parent's block still hides one.
        assertEquals(KidDecision.HIDE, d(ours, KidLevel.OLDER, FamilySignals(blocked = setOf(ours.url))))
    }

    @Test fun thresholdsPerLevel() {
        // An unknown channel with a decent source trust and no reason to doubt it.
        val unknown = c(trust = 60)
        assertEquals(KidDecision.HOLD, d(unknown, KidLevel.LITTLE))   // little: approved first, very high score only
        assertEquals(KidDecision.SHOW, d(unknown, KidLevel.KID))      // kid: a good score is enough
        assertEquals(KidDecision.SHOW, d(unknown, KidLevel.OLDER))
        // Low trust (unknown YouTube channel, no kid signal): the kid waits, older sees it with a note.
        val low = c(trust = 30, source = "youtube", title = "Garden tour")
        assertEquals(KidDecision.HIDE, d(low, KidLevel.KID))
        assertEquals(KidDecision.NOTE, d(low, KidLevel.OLDER))
        // A kid signal lifts a YouTube video from an unknown channel over the kid threshold.
        val signal = c(trust = 50, source = "youtube", title = "Volcanoes for kids")
        assertEquals(KidDecision.SHOW, d(signal, KidLevel.KID))
        assertEquals(KidDecision.HOLD, d(signal, KidLevel.LITTLE))
        // Made for kids (by the source) + kid signal + high trust: even the youngest.
        assertEquals(KidDecision.SHOW, d(c(trust = 60, title = "Counting song for kids", madeForKids = true), KidLevel.LITTLE))
    }

    @Test fun clearRisksAreHiddenForEveryoneSoftOnesNotedForOlderKids() {
        KidLevel.entries.forEach { level ->
            val v = KidsScore.assess(c(title = "Five nights at freddy jumpscare"), level, words, FamilySignals())
            assertEquals(KidDecision.HIDE, v.decision)
            assertTrue(v.strong && !v.nearLine)
            assertEquals(KidDecision.HIDE, d(c(adult = true), level))
            assertEquals(KidDecision.HIDE, d(c(source = "vimeo"), level)) // excluded sources never
        }
        val scary = c(title = "Scary ghost stories", trust = 72)
        assertEquals(KidDecision.HOLD, d(scary, KidLevel.KID))
        val older = KidsScore.assess(scary, KidLevel.OLDER, words, FamilySignals())
        assertEquals(KidDecision.NOTE, older.decision)
        assertTrue(older.note!!.startsWith("May include"))
        assertTrue(older.nearLine)
    }

    @Test fun sourcePoolsAndFilmLevels() {
        // Commons outside the kids categories, a podcast with ads, a remote PeerTube video: never for kids.
        KidLevel.entries.forEach { assertEquals(KidDecision.HIDE, d(c(kidsPool = false), it)) }
        val sintel = c(title = "Sintel", source = "BLENDER", trust = 95, minLevel = "older")
        assertEquals(KidDecision.HIDE, d(sintel, KidLevel.KID))
        assertEquals(KidDecision.SHOW, d(sintel, KidLevel.OLDER))
    }

    @Test fun parentApprovalsExtendThePoolAndBlocksHide() {
        val feed = "https://podcast.example.org/feed.xml"
        val ep = c(title = "Episode 4", source = "PODCAST", trust = 40, channel = "A show", channelUrl = feed, kidsPool = false)
        assertEquals(KidDecision.HIDE, d(ep, KidLevel.KID))
        val approved = FamilySignals(approved = listOf(feed to "A show"))
        assertEquals(KidDecision.SHOW, d(ep, KidLevel.KID, approved))
        assertEquals(KidDecision.SHOW, d(ep, KidLevel.LITTLE, approved))
        // One video allowed by a parent.
        assertEquals(KidDecision.SHOW, d(c(trust = 20), KidLevel.LITTLE, FamilySignals(approvedItems = setOf("https://example.org/v/1"))))
        // Never a clear risk, even from an approved channel; a parent's block hides.
        assertEquals(KidDecision.HIDE, d(ep.copy(title = "Horror night"), KidLevel.OLDER, approved))
        assertEquals(KidDecision.HIDE, d(c(channel = "Bad channel"), KidLevel.OLDER, FamilySignals(blocked = setOf("Bad channel"))))
        // Close to what the family likes: a small lift (topics).
        val plain = KidsScore.assess(c(trust = 50, title = "Dinosaurs walking"), KidLevel.KID, words, FamilySignals())
        val lifted = KidsScore.assess(c(trust = 50, title = "Dinosaurs walking"), KidLevel.KID, words, FamilySignals(topics = listOf("dinosaurs")))
        assertEquals(plain.score + 10, lifted.score)
    }

    @Test fun harmfulQueriesAndDoubtfulOnes() {
        assertNotNull(KidsScore.harmfulQuery("porn", words))
        assertNotNull(KidsScore.harmfulQuery("s3xy", words))
        assertNull(KidsScore.harmfulQuery("killer whale", words))
        assertNull(KidsScore.harmfulQuery("volcanoes", words))
        // A doubtful search runs one level stricter.
        assertEquals(KidLevel.KID, KidsScore.searchLevel("scary stories", KidLevel.OLDER, words))
        assertEquals(KidLevel.LITTLE, KidsScore.searchLevel("war", KidLevel.KID, words))
        assertEquals(KidLevel.OLDER, KidsScore.searchLevel("trains", KidLevel.OLDER, words))
    }

    @Test fun askAParentOnlyWhenNothingSafeWasFound() {
        val v = listOf(c(url = "a", trust = 95), c(url = "b", title = "Scary ghost", trust = 72))
        val some = KidsScore.sort(v) { KidsScore.assess(it, KidLevel.KID, words, FamilySignals()) }
        assertEquals(listOf("a"), some.shown.map { it.first.url })
        assertTrue(some.held.isEmpty())            // something safe was found: no "Ask a parent"
        assertEquals(listOf("b"), some.nearLine.map { it.first.url })
        val none = KidsScore.sort(listOf(v[1])) { KidsScore.assess(it, KidLevel.KID, words, FamilySignals()) }
        assertTrue(none.shown.isEmpty())
        assertEquals(listOf("b"), none.held.map { it.first.url })
    }

    @Test fun strictWhenWordListsAreMissing() {
        val strict = WordRules.STRICT
        assertEquals(KidDecision.HOLD, KidsScore.assess(c(trust = 95), KidLevel.KID, strict).decision)
        assertEquals(KidDecision.SHOW, KidsScore.assess(c(trust = 95, channelUrl = "u"), KidLevel.KID, strict,
            FamilySignals(approved = listOf("u" to "x"))).decision)
    }

    @Test fun sourceItemsBecomeCandidates() {
        val films = BlenderFilms.parse(File("src/main/assets/sources/blender_films.json").readText())
        val bunny = KidsScore.candidate(films.first())
        assertEquals("BLENDER", bunny.source)
        assertTrue(bunny.madeForKids)
        assertEquals(KidDecision.SHOW, KidsScore.assess(bunny, KidLevel.LITTLE, words).decision)
        assertFalse(KidsScore.assess(KidsScore.candidate(films.first { it.title == "Sintel" }), KidLevel.KID, words).shown)
    }

    @Test fun resultsAreMergedYouTubeFirst() {
        assertEquals(listOf("y1", "y2", "s1", "y3", "y4", "s2", "s3"),
            UnifiedSearch.merge(listOf("y1", "y2", "y3", "y4"), listOf("s1", "s2", "s3")))
        assertEquals(listOf("s1"), UnifiedSearch.merge(emptyList(), listOf("s1")))
        assertEquals(listOf(1, 3, 2), Sources.interleave(listOf(listOf(1, 2), listOf(3))))
    }

    @Test fun aDoubtfulSearchShowsAtMostThree() {
        val v = (0 until 5).map { KidVerdict(KidDecision.SHOW, 60 + it, emptyList()) } +
            KidVerdict(KidDecision.SHOW, 100, listOf("a parent approved it"))
        val out = KidsScore.capDoubtful("zombie", v, words) { it == 5 }
        assertEquals(listOf(2, 3, 4, 5), out.indices.filter { out[it].decision == KidDecision.SHOW })
        assertEquals(v, KidsScore.capDoubtful("volcanoes", v, words))
    }
}
