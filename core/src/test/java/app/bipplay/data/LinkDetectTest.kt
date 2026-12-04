package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A pasted link we can play is opened directly ("Open this video?"); anything else is searched. */
class LinkDetectTest {
    private val peertube = listOf("tube.example.org")

    private fun video(url: String) = LinkDetect.detect(url, peertube)

    @Test fun youtubeVideoLinksInEveryShape() {
        val want = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://m.youtube.com/watch?feature=share&v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?si=abc",
            "youtu.be/dQw4w9WgXcQ",
            "http://youtube.com/shorts/dQw4w9WgXcQ",
            "https://www.youtube.com/live/dQw4w9WgXcQ",
            "  https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD  ",
        ).forEach { assertEquals(LinkDetect.Link(want, LinkDetect.Kind.VIDEO, LinkDetect.Site.YOUTUBE), video(it), it) }
    }

    @Test fun youtubeChannelsAndPlaylists() {
        assertEquals(LinkDetect.Kind.CHANNEL, video("https://www.youtube.com/@NASA")?.kind)
        assertEquals("https://www.youtube.com/channel/UCLA_DiR1FfKNvjuUpBHmylQ",
            video("https://www.youtube.com/channel/UCLA_DiR1FfKNvjuUpBHmylQ/videos")?.url)
        assertEquals(LinkDetect.Link("https://www.youtube.com/playlist?list=PL123abc", LinkDetect.Kind.PLAYLIST, LinkDetect.Site.YOUTUBE),
            video("https://www.youtube.com/playlist?list=PL123abc"))
    }

    @Test fun theLegalSources() {
        assertEquals(LinkDetect.Site.NASA, video("https://images.nasa.gov/details/KSC-20230101-MH-001")?.site)
        assertEquals(LinkDetect.Link("https://archive.org/details/Popeye_forPresident", LinkDetect.Kind.VIDEO, LinkDetect.Site.ARCHIVE),
            video("https://archive.org/details/Popeye_forPresident/Popeye.mp4"))
        assertEquals(LinkDetect.Site.COMMONS, video("https://commons.wikimedia.org/wiki/File:Big_Buck_Bunny.webm")?.site)
        assertEquals(LinkDetect.Site.PEERTUBE, video("https://tube.example.org/w/9c9de5e8-0a1e-484a-b099-e80766180a6d")?.site)
    }

    @Test fun peerTubeOnlyOnTheAllowlist() {
        assertNull(video("https://unknown.example/w/9c9de5e8"))
    }

    @Test fun ordinaryTextAndOtherSitesAreSearched() {
        assertNull(video("lofi hip hop"))
        assertNull(video("youtube"))
        assertNull(video("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(video("https://www.youtube.com/watch?v=short"))
        assertNull(video("https://www.youtube.com/watch?v=dQw4w9WgXcQ and more"))
    }
}
