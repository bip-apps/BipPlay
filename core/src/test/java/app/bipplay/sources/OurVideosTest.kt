package app.bipplay.sources

import app.bipplay.data.StreamKind
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/** "Our videos": the home server's answers mapped to source items (no network). */
class OurVideosTest {
    private val origin = "https://home.example.ts.net:8474"
    private val a = "00000001-0000-4000-8000-000000000000"
    private val b = "00000002-0000-4000-8000-000000000000"

    private fun card(id: String, taken: Long, title: String, caption: String, by: String? = null) = JSONObject()
        .put("id", id).put("url", "/ours/v/$id").put("title", title).put("caption", caption).put("takenMs", taken)
        .put("durationSec", 42).put("ratio", 1.78).put("by", by ?: JSONObject.NULL)
        .put("thumbnail", "/ours/picture/$id?a=family&exp=1&sig=x")

    private val list = JSONObject().put("available", true).put("items", org.json.JSONArray()
        .put(card(a, 1000, "Algiers · 14 July 2026", "Tuesday 14 July 2026 · Algiers, Algeria"))
        .put(card(b, 2000, "Video · 2 December 2026", "Wednesday 2 December 2026", by = "Amina")))

    @Test fun mapsToAFamilySourceItemNewestFirst() {
        val (ok, items) = OurVideosParser.list(list, origin)
        assertTrue(ok)
        assertEquals(listOf("$origin/ours/v/$b", "$origin/ours/v/$a"), items.map { it.url })
        val v = items[1]
        assertEquals(SourceId.OURS, v.source)
        assertEquals("Your family", v.author)
        assertEquals("Amina", items[0].author)
        assertEquals("$origin/ours/picture/$a?a=family&exp=1&sig=x", v.thumbnail)
        assertEquals(42L, v.durationSec)
        assertEquals(1000L, v.publishedMs)
        // Credits: "From your family's photos", no licence to show, stream only.
        assertEquals("From your family's photos", v.credit.attribution)
        assertEquals(LicenceKind.FAMILY_OWN, v.credit.licence.kind)
        assertFalse(v.credit.downloadAllowed)
        assertEquals(100, v.kids.trust)
        assertTrue(v.kids.kidsPool)
        assertTrue(v.streams.isEmpty())                       // the list has no stream: details give one
    }

    @Test fun detailsCarryTheSignedStream() {
        val one = card(a, 1000, "Algiers", "x").put("stream", "/ours/media/$a?a=kid&exp=1&sig=y")
        val item = OurVideosParser.item(one, origin)!!
        assertEquals(1, item.streams.size)
        assertEquals("$origin/ours/media/$a?a=kid&exp=1&sig=y", item.streams[0].url)
        assertEquals(StreamKind.MUXED, item.streams[0].kind)
    }

    @Test fun linksElsewhereAreRefused() {
        assertNull(OurVideosParser.absolute(origin, "https://evil.example/x"))
        assertNull(OurVideosParser.absolute(origin, "//evil.example/x"))
        assertNull(OurVideosParser.item(card(a, 1, "t", "c").put("url", "https://evil.example/ours/v/$a"), origin))
        assertNull(OurVideosParser.item(card("not-an-id", 1, "t", "c"), origin))
        val noStream = OurVideosParser.item(card(a, 1, "t", "c").put("stream", "https://evil.example/v.mp4"), origin)!!
        assertTrue(noStream.streams.isEmpty())
    }

    @Test fun notAvailableMeansNothing() {
        assertEquals(false to emptyList<SourceItem>(), OurVideosParser.list(JSONObject().put("available", false), origin))
    }

    @Test fun searchByPlaceDateOrPerson() {
        val (_, items) = OurVideosParser.list(list, origin)
        fun hits(q: String) = items.filter { OurVideosParser.matches(it, q) }.map { it.title }
        assertEquals(listOf("Algiers · 14 July 2026"), hits("algiers"))
        assertEquals(listOf("Algiers · 14 July 2026"), hits("July 2026"))
        assertEquals(listOf("Algiers · 14 July 2026"), hits("ALGIERS 14"))
        val accents = OurVideosParser.item(card(a, 1, "Béjaïa · 1 May 2025", "Thursday 1 May 2025 · Béjaïa, Algeria"), origin)!!
        assertTrue(OurVideosParser.matches(accents, "bejaia"))
        assertEquals(listOf("Video · 2 December 2026"), hits("amina"))
        assertEquals(2, hits("2026").size)
        assertTrue(hits("paris").isEmpty())
        assertTrue(hits("   ").isEmpty())
    }

    @Test fun ownsOnlyThisServersPages() {
        assertEquals(a, OurVideosParser.idOf("$origin/ours/v/$a", origin))
        assertNull(OurVideosParser.idOf("https://other.example/ours/v/$a", origin))
        assertNull(OurVideosParser.idOf("$origin/ours/v/$a", null))
        assertNull(OurVideosParser.idOf("https://www.youtube.com/watch?v=x", origin))
    }

    @Test fun sourceIsQuietWhenTheServerIsAwayOrNotSetUp() {
        var down = false
        var calls = 0
        val src = OurVideosSource(
            fetch = { path -> calls++; if (down) throw IOException("away") else if (path == "/ours") list else card(a, 1, "t", "c") },
            origin = { origin }, who = { "home" }, clock = { 0L },
        )
        assertEquals(2, src.all().size)
        assertTrue(src.available.value)
        assertEquals(1, src.search("algiers", kids = false).size)
        src.all(); assertEquals(1, calls)                        // kept for a minute
        down = true
        assertTrue(src.all(fresh = true).isEmpty())
        assertFalse(src.available.value)
        assertTrue(src.owns("$origin/ours/v/$a"))
        val none = OurVideosSource(fetch = { throw IOException("no server") }, origin = { null }, who = { "home" })
        assertTrue(none.featured(kids = true).isEmpty())
        assertFalse(none.owns("$origin/ours/v/$a"))
        assertNull(none.details("$origin/ours/v/$a"))
    }
}
