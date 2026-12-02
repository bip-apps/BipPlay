package app.bipplay.sources

import app.bipplay.data.StreamKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Each source's parser on recorded answers (core/src/test/resources/sources), no network. */
class SourceParsersTest {
    private fun fixture(name: String) = javaClass.getResource("/sources/$name")!!.readText()
    private fun asset(name: String) = File("src/main/assets/sources/$name").readText()

    private val archiveRules = ArchiveRules.parse(asset("archive_collections.json"))
    private val commonsKids = CommonsKids.parse(asset("commons_kids.json"))
    private val tilvids = PeerTubeInstances.parse(asset("peertube_instances.json")).first { it.host == "tilvids.com" }

    // ---------------------------------------------------------------- NASA

    @Test fun nasaSearchGivesPublicDomainItemsCreditedToNasa() {
        val items = NasaParser.search(fixture("nasa_search.json"))
        assertEquals(3, items.size)
        val first = items.first()
        assertTrue(first.url.startsWith(NasaParser.PAGE))
        assertEquals("Mars 2020 Perserverance Rover Post Landing Briefing", NasaParser.idOf(first.url))
        assertEquals(LicenceKind.PUBLIC_DOMAIN, first.credit.licence.kind)
        assertTrue(first.credit.attribution.contains("Credit: NASA"))
        assertTrue(first.credit.attribution.contains("no endorsement"))
        assertTrue(first.credit.downloadAllowed)
        assertTrue(first.thumbnail!!.startsWith("https://"))
        assertEquals(95, first.kids.trust)
        // A centre other than headquarters is named.
        assertTrue(items.any { it.author == "NASA / JPL" })
    }

    @Test fun nasaAssetsAreHttpsMp4sBestFirst() {
        val streams = NasaParser.assets(fixture("nasa_asset.json"))
        assertEquals(listOf(1080, 540, 360, 360, 240), streams.map { it.height })
        assertTrue(streams.all { it.url.startsWith("https://") && it.kind == StreamKind.MUXED })
        assertTrue(streams.none { it.url.endsWith(".vtt") })
    }

    @Test fun nasaFileNamesWithSpacesAreEscaped() {
        // Seen live (2026-12-02): NASA's asset links carry raw spaces and plain http.
        val json = """{"collection":{"items":[{"href":"http://images-assets.nasa.gov/video/A B/A B~mobile.mp4"}]}}"""
        assertEquals("https://images-assets.nasa.gov/video/A%20B/A%20B~mobile.mp4", NasaParser.assets(json).single().url)
    }

    // ---------------------------------------------------------------- Internet Archive

    @Test fun archiveShowsOnlyLicensedOrAllowlistedItems() {
        val items = ArchiveParser.search(fixture("archive_search.json"), archiveRules)
        val ids = items.map { ArchiveParser.idOf(it.url) }
        assertEquals(listOf("FWStH20190117", "BirthArtsInternationalPosteriorbackLabor", "prelinger_without_licence"), ids)
        // No licence (and not from an allowlisted collection), or not a CC / public domain licence: hidden.
        assertFalse("no_licence_item" in ids)
        assertFalse("arr_licence" in ids)
    }

    @Test fun archiveDownloadsOnlyWithAFreeLicence() {
        val items = ArchiveParser.search(fixture("archive_search.json"), archiveRules).associateBy { ArchiveParser.idOf(it.url) }
        val licensed = items.getValue("FWStH20190117")
        assertEquals(LicenceKind.CC_BY_NC_ND, licensed.credit.licence.kind)
        assertTrue(licensed.credit.downloadAllowed)
        val prelinger = items.getValue("prelinger_without_licence")
        assertEquals(LicenceKind.COLLECTION_PERMISSION, prelinger.credit.licence.kind)
        assertFalse(prelinger.credit.downloadAllowed)
        assertEquals(70, prelinger.kids.trust)
        assertEquals("https://archive.org/details/prelinger", prelinger.authorUrl)
    }

    @Test fun archiveMetadataGivesMp4sAndDuration() {
        val item = ArchiveParser.details(fixture("archive_metadata.json"), archiveRules)!!
        assertEquals("basic_typing_1", ArchiveParser.idOf(item.url))
        assertTrue(item.streams.isNotEmpty())
        assertTrue(item.streams.all { it.url.startsWith("https://archive.org/download/basic_typing_1/") && it.url.endsWith(".mp4") })
        assertEquals(480, item.streams.first().height)
        assertEquals(962, item.durationSec)
        assertTrue(item.credit.downloadAllowed)
    }

    @Test fun archiveQueryAsksOnlyForFreeOrAllowlisted() {
        val q = ArchiveParser.query("trains \"fast\"", archiveRules)
        assertTrue(q.contains("licenseurl:*creativecommons.org*"))
        assertTrue(q.contains("collection:(prelinger)"))
        assertFalse(q.contains("\""))
    }

    // ---------------------------------------------------------------- Wikimedia Commons

    @Test fun commonsHidesUnlicensedAndTheoraOnly() {
        val items = CommonsParser.search(fixture("commons_search.json"), commonsKids)
        val titles = items.map { CommonsParser.titleOf(it.url) }
        assertEquals(3, items.size, titles.toString())
        assertFalse(titles.any { it!!.contains("No licence") })
        assertFalse(titles.any { it!!.contains("theora") })
    }

    @Test fun commonsPrefersWebmVp9AndCreditsTheAuthor() {
        val items = CommonsParser.search(fixture("commons_search.json"), commonsKids)
        val merapi = items.first { it.title == "Mount Merapi Landscape" }
        assertEquals("CC BY 4.0", merapi.credit.licence.name)
        assertEquals(LicenceKind.CC_BY, merapi.credit.licence.kind)
        assertEquals("Joaquim Baeta", merapi.author) // the Artist field, HTML removed
        assertTrue(merapi.credit.attribution.contains("via Wikimedia Commons"))
        assertTrue(merapi.streams.all { it.mime == "video/webm" && it.codec == "vp9" })
        assertEquals(1080, merapi.streams.first().height)
        assertTrue(merapi.credit.downloadAllowed)
        // Kids: a volcano category is in the kids allowlist.
        assertTrue(merapi.kids.kidsPool)
    }

    @Test fun commonsKidsCategories() {
        assertTrue(commonsKids.allowed(listOf("Videos of animals in Kenya")))
        assertFalse(commonsKids.allowed(listOf("Videos of animals", "Predation")))   // deny wins
        assertFalse(commonsKids.allowed(listOf("Self-published work")))             // nothing allowlisted
        assertFalse(commonsKids.allowed(emptyList()))
    }

    // ---------------------------------------------------------------- PeerTube

    @Test fun peertubeNeverShowsSensitiveVideos() {
        val items = PeerTubeParser.search(fixture("peertube_search.json"), tilvids, kids = false)
        val ids = items.map { it.url.substringAfterLast('/') }
        assertFalse("nsfwflagged1" in ids)        // nsfw = true
        assertFalse("violentflag2" in ids)        // nsfwFlags = 1 (violent)
        assertTrue("remoteclip03" in ids)         // grown-ups: remote videos too
        assertEquals(4, items.size)
        assertTrue(items.all { it.url.startsWith("https://tilvids.com/w/") })
    }

    @Test fun peertubeKidsSeeOnlyLocalVideos() {
        val items = PeerTubeParser.search(fixture("peertube_search.json"), tilvids, kids = true)
        assertEquals(3, items.size)
        assertTrue(items.all { it.kids.kidsPool })
        val adults = PeerTubeParser.search(fixture("peertube_search.json"), tilvids, kids = false)
        assertFalse(adults.first { it.url.endsWith("remoteclip03") }.kids.kidsPool)
    }

    @Test fun peertubeDownloadsOnlyWhenTheVideoAllowsIt() {
        val item = PeerTubeParser.details(fixture("peertube_video.json"), tilvids, kids = false)!!
        assertFalse(item.credit.downloadAllowed) // downloadEnabled = false in the recorded answer
        assertTrue(item.streams.isNotEmpty() && item.streams.all { it.url.startsWith("https://tilvids.com/") })
        assertEquals(1080, item.streams.first().height)
        assertEquals(LicenceKind.CC_BY_NC_SA, item.credit.licence.kind)
        val enabled = fixture("peertube_video.json").replace("\"downloadEnabled\": false", "\"downloadEnabled\": true")
        assertTrue(PeerTubeParser.details(enabled, tilvids, kids = false)!!.credit.downloadAllowed)
    }

    @Test fun peertubeUrlsOnlyForAllowlistedHosts() {
        val hosts = setOf("tilvids.com")
        assertEquals("tilvids.com" to "abc", PeerTubeParser.idOf("https://tilvids.com/w/abc", hosts))
        assertEquals("tilvids.com" to "abc", PeerTubeParser.idOf("https://tilvids.com/videos/watch/abc?x=1", hosts))
        assertNull(PeerTubeParser.idOf("https://other.example/w/abc", hosts))
        assertNull(PeerTubeParser.idOf("http://tilvids.com/w/abc", hosts))
    }

    // ---------------------------------------------------------------- Podcasts

    @Test fun podcastFeedEpisodesArePlayedAsPublished() {
        val feed = PodcastParser.parse(fixture("podcast.xml"), "https://podcast.example.org/feed.xml", null)
        assertEquals("Curious Science Hour", feed.title)
        assertEquals(3, feed.episodes.size) // the item without an enclosure is skipped
        val first = feed.episodes.first()
        assertEquals("https://media.example.org/ep3.mp3", first.streams.single().url)
        assertEquals(StreamKind.AUDIO, first.streams.single().kind)
        assertEquals(754, first.durationSec)
        assertEquals("Light, air & colours.", first.description)
        assertTrue(PodcastParser.isEpisode(first.url))
        assertEquals("https://media.example.org/ep3.mp3" to "https://podcast.example.org/feed.xml", PodcastParser.split(first.url))
        assertTrue(first.credit.downloadAllowed)
        // HTTPS only: an http:// enclosure is upgraded.
        assertEquals("https://media.example.org/ep2.mp3", feed.episodes[1].streams.single().url)
        // Video podcasts too.
        assertEquals(StreamKind.MUXED, feed.episodes[2].streams.single().kind)
    }

    @Test fun podcastKidsRules() {
        val xml = fixture("podcast.xml")
        // A feed nobody checked: may carry sponsor messages, never for kids.
        val unknown = PodcastParser.parse(xml, "https://podcast.example.org/feed.xml", null)
        assertTrue(unknown.episodes.none { it.kids.kidsPool })
        assertTrue(unknown.episodes.all { it.kids.hasAds })
        // An allowlisted, ad-free kids feed: in the kids pool, except the explicit episode.
        val ok = PodcastSuggestion("https://podcast.example.org/feed.xml", emptyList(), "Curious", "Example", ads = false, kids = true)
        val allowed = PodcastParser.parse(xml, ok.url, ok)
        assertEquals(listOf(true, false, true), allowed.episodes.map { it.kids.kidsPool })
        assertTrue(allowed.episodes[1].kids.adult)
        // An allowlisted feed with ads: grown-ups only.
        val ads = ok.copy(ads = true)
        assertTrue(PodcastParser.parse(xml, ads.url, ads).episodes.none { it.kids.kidsPool })
    }

    @Test fun podcastParserRefusesDoctypes() {
        val evil = """<?xml version="1.0"?><!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><title>&x;</title></channel></rss>"""
        assertTrue(runCatching { PodcastParser.parse(evil, "https://e.example/f", null) }.isFailure)
    }

    // ---------------------------------------------------------------- licences

    @Test fun licencesFromUrls() {
        assertEquals(LicenceKind.PUBLIC_DOMAIN, Licence.fromUrl("http://creativecommons.org/publicdomain/mark/1.0/")!!.kind)
        assertEquals(LicenceKind.CC0, Licence.fromUrl("https://creativecommons.org/publicdomain/zero/1.0/")!!.kind)
        assertEquals(LicenceKind.CC_BY_SA, Licence.fromUrl("https://www.creativecommons.org/licenses/by-sa/4.0")!!.kind)
        assertEquals("CC BY-NC-ND 3.0", Licence.fromUrl("http://creativecommons.org/licenses/by-nc-nd/3.0/us/")!!.name)
        assertNull(Licence.fromUrl("https://example.org/all-rights-reserved"))
        assertNull(Licence.fromUrl(""))
        assertNull(Licence.fromUrl("https://creativecommons.org/licenses/unknown/1.0/"))
        assertEquals(LicenceKind.CC_BY_SA, Licence.fromShortName("CC BY-SA 4.0", null)!!.kind)
        assertEquals(LicenceKind.PUBLIC_DOMAIN, Licence.fromShortName("Public domain", null)!!.kind)
        assertNull(Licence.fromShortName("", null))
        assertNull(Licence.fromShortName("All rights reserved", null))
    }

    // ---------------------------------------------------------------- data files

    @Test fun blenderFilmsAllHaveAFreeLicenceAndHttpsStreams() {
        val films = BlenderFilms.parse(asset("blender_films.json"))
        assertEquals(listOf("Big Buck Bunny", "Elephants Dream", "Sintel", "Tears of Steel"), films.map { it.title })
        films.forEach { f ->
            assertTrue(f.credit.licence.free, f.title)
            assertTrue(f.credit.downloadAllowed)
            assertTrue(f.streams.isNotEmpty() && f.streams.all { it.url.startsWith("https://") }, f.title)
            assertTrue(f.credit.attribution.contains("Blender Foundation"), f.title)
            assertNotNull(f.kids.minLevel)
        }
        val blender = BlenderSource(films)
        assertEquals(listOf("Sintel"), blender.search("sintel dragon", kids = false).map { it.title })
        assertEquals(4, blender.search("blender open movie", kids = false).size)
        assertTrue(blender.owns("https://durian.blender.org/"))
    }

    @Test fun peertubeAndPodcastDataFiles() {
        val instances = PeerTubeInstances.parse(asset("peertube_instances.json"))
        assertTrue(instances.size >= 3)
        assertTrue(instances.all { it.host == it.host.lowercase() && '/' !in it.host && it.trust in 1..100 })
        val feeds = PodcastSuggestions.parse(asset("podcasts.json"))
        assertTrue(feeds.all { it.url.startsWith("https://") })
        assertTrue(feeds.filter { it.ads }.none { it.kids }) // feeds with ads are never kids feeds
        assertTrue(feeds.first { it.name == "TED Talks Daily" }.matches("https://feeds.feedburner.com/TEDTalks_audio/"))
    }
}
