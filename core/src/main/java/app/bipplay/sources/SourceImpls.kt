package app.bipplay.sources

import app.bipplay.engine.TtlCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

// The sources' networking: each one asks its API through SourceHttp (polite, HTTPS only),
// caches answers, and hands the text to its parser (Parsers.kt).

private const val SEARCH_TTL = 10 * 60_000L
private const val DETAILS_TTL = 30 * 60_000L

/** NASA Image and Video Library: https://images.nasa.gov (no key needed). */
class NasaSource : Source {
    override val id = SourceId.NASA
    private val api = "https://images-api.nasa.gov"
    private val searches = TtlCache<String, List<SourceItem>>(SEARCH_TTL, 50)
    private val details = TtlCache<String, SourceItem>(DETAILS_TTL, 100)

    override fun owns(url: String) = NasaParser.idOf(url) != null

    override fun search(query: String, kids: Boolean): List<SourceItem> = searches.get(query) ?: NasaParser.search(
        SourceHttp.get("$api/search?q=${SourceHttp.q(query)}&media_type=video,audio&page_size=20", SourceHttp.nasa).body,
    ).also { searches.put(query, it) }

    /** A different everyday topic each day ("featured" has no API of its own). */
    override fun featured(kids: Boolean): List<SourceItem> {
        val topics = listOf("earth from space", "mars rover", "moon", "rocket launch", "space station", "hubble", "astronaut")
        return search(topics[(LocalDate.now().toEpochDay() % topics.size).toInt()], kids)
    }

    override fun details(url: String): SourceItem? {
        details.get(url)?.let { return it }
        val id = NasaParser.idOf(url) ?: return null
        val meta = NasaParser.search(SourceHttp.get("$api/search?nasa_id=${SourceHttp.q(id)}", SourceHttp.nasa).body).firstOrNull()
            ?: return null
        val streams = NasaParser.assets(SourceHttp.get("$api/asset/${SourceHttp.q(id).replace("+", "%20")}", SourceHttp.nasa).body)
        if (streams.isEmpty()) return null
        return meta.copy(streams = streams).also { details.put(url, it) }
    }
}

/** Blender Foundation's open movies: a fixed list (assets/sources/blender_films.json). */
class BlenderSource(private val films: List<SourceItem>) : Source {
    override val id = SourceId.BLENDER

    override fun owns(url: String) = films.any { it.url == url }

    /** Films with a query word in their title; all of them for "blender" / "open movie". */
    override fun search(query: String, kids: Boolean): List<SourceItem> {
        val q = query.lowercase()
        if ("blender" in q || "open movie" in q) return films
        val words = q.split(Regex("\\s+")).filter { it.length >= 3 }
        return films.filter { f -> words.any { it in f.title.lowercase() } }
    }

    override fun featured(kids: Boolean) = films
    override fun details(url: String) = films.firstOrNull { it.url == url }
}

/** The Internet Archive: only items with a CC / public domain licence or from an allowlisted collection. */
class ArchiveSource(private val rules: ArchiveRules) : Source {
    override val id = SourceId.ARCHIVE
    private val searches = TtlCache<String, List<SourceItem>>(SEARCH_TTL, 50)
    private val details = TtlCache<String, SourceItem>(DETAILS_TTL, 100)
    private val fields = listOf("identifier", "title", "creator", "licenseurl", "collection", "mediatype", "date", "description", "subject")
        .joinToString("") { "&fl%5B%5D=$it" }

    override fun owns(url: String) = ArchiveParser.idOf(url) != null

    private fun advanced(q: String, extra: String = ""): List<SourceItem> =
        ArchiveParser.search(SourceHttp.get("https://archive.org/advancedsearch.php?q=${SourceHttp.q(q)}$fields&rows=20&output=json$extra",
            SourceHttp.archive).body, rules)

    override fun search(query: String, kids: Boolean): List<SourceItem> =
        searches.get(query) ?: advanced(ArchiveParser.query(query, rules)).also { searches.put(query, it) }

    override fun featured(kids: Boolean): List<SourceItem> {
        val ids = rules.collections.filter { !kids || it.kids }.joinToString(" OR ") { it.id }
        if (ids.isEmpty()) return emptyList()
        val q = "collection:($ids) AND mediatype:(movies) AND licenseurl:*creativecommons.org*"
        return searches.get("featured:$kids") ?: advanced(q, "&sort%5B%5D=downloads+desc").also { searches.put("featured:$kids", it) }
    }

    override fun details(url: String): SourceItem? {
        details.get(url)?.let { return it }
        val id = ArchiveParser.idOf(url) ?: return null
        return ArchiveParser.details(SourceHttp.get("https://archive.org/metadata/${SourceHttp.q(id)}", SourceHttp.archive,
            maxBytes = 8L * 1024 * 1024).body, rules)?.also { details.put(url, it) }
    }
}

/** Wikimedia Commons videos (MediaWiki API, one request at a time). */
class CommonsSource(private val kids: CommonsKids) : Source {
    override val id = SourceId.COMMONS
    private val api = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2"
    private val props = "&prop=videoinfo&viprop=url%7Cmime%7Csize%7Cmediatype%7Cextmetadata%7Cderivatives&viurlwidth=640" +
        "&viextmetadatafilter=LicenseShortName%7CLicenseUrl%7CArtist%7CCredit%7CImageDescription%7CDateTimeOriginal%7C" +
        "AttributionRequired%7CUsageTerms%7CCategories%7CObjectName%7CRestrictions%7CNonFree"
    private val searches = TtlCache<String, List<SourceItem>>(SEARCH_TTL, 50)
    private val details = TtlCache<String, SourceItem>(DETAILS_TTL, 100)

    override fun owns(url: String) = CommonsParser.titleOf(url) != null

    override fun search(query: String, kids: Boolean): List<SourceItem> = searches.get(query) ?: CommonsParser.search(
        SourceHttp.get("$api&generator=search&gsrnamespace=6&gsrlimit=20&gsrsearch=${SourceHttp.q("$query filetype:video")}$props",
            SourceHttp.wikimedia).body, this.kids,
    ).also { searches.put(query, it) }

    override fun featured(kids: Boolean): List<SourceItem> = searches.get("featured") ?: CommonsParser.search(
        SourceHttp.get("$api&generator=categorymembers&gcmtitle=${SourceHttp.q("Category:Featured videos")}&gcmtype=file&gcmlimit=20$props",
            SourceHttp.wikimedia).body, this.kids,
    ).also { searches.put("featured", it) }

    override fun details(url: String): SourceItem? {
        details.get(url)?.let { return it }
        val title = CommonsParser.titleOf(url) ?: return null
        return CommonsParser.search(SourceHttp.get("$api&titles=${SourceHttp.q(title)}$props", SourceHttp.wikimedia).body, kids)
            .firstOrNull()?.also { details.put(url, it) }
    }
}

/** PeerTube: the allowlisted instances only, sensitive videos never asked for nor shown. */
class PeerTubeSource(val instances: List<PeerTubeInstance>) : Source {
    override val id = SourceId.PEERTUBE
    private val hosts = instances.map { it.host }.toSet()
    private val searches = TtlCache<String, List<SourceItem>>(SEARCH_TTL, 50)
    private val details = TtlCache<String, SourceItem>(DETAILS_TTL, 100)

    override fun owns(url: String) = PeerTubeParser.idOf(url, hosts) != null

    private fun across(kids: Boolean, path: (PeerTubeInstance) -> String): List<SourceItem> = runBlocking(Dispatchers.IO) {
        instances.filter { !kids || it.kids }.map { inst ->
            async {
                withTimeoutOrNull(8_000) {
                    runCatching {
                        PeerTubeParser.search(SourceHttp.get("https://${inst.host}${path(inst)}", SourceHttp.peertube(inst.host)).body, inst, kids)
                    }.getOrDefault(emptyList())
                } ?: emptyList()
            }
        }.awaitAll()
    }.let { lists -> lists.flatMap { it.withIndex() }.sortedBy { it.index }.map { it.value } } // one from each instance in turn

    override fun search(query: String, kids: Boolean): List<SourceItem> = searches.get("$kids:$query") ?: across(kids) {
        "/api/v1/search/videos?search=${SourceHttp.q(query)}&count=8&nsfw=false" + if (kids) "&isLocal=true" else ""
    }.also { searches.put("$kids:$query", it) }

    override fun featured(kids: Boolean): List<SourceItem> = searches.get("featured:$kids") ?: across(kids) {
        "/api/v1/videos?sort=-trending&count=6&nsfw=false&isLocal=true"
    }.also { searches.put("featured:$kids", it) }

    override fun details(url: String): SourceItem? {
        details.get(url)?.let { return it }
        val (host, vid) = PeerTubeParser.idOf(url, hosts) ?: return null
        val inst = instances.first { it.host == host }
        return PeerTubeParser.details(SourceHttp.get("https://$host/api/v1/videos/${SourceHttp.q(vid)}", SourceHttp.peertube(host)).body,
            inst, kids = false)?.also { details.put(url, it) }
    }
}

/**
 * Podcasts: feeds the user added (and the suggested ones they picked). Feeds are fetched with
 * conditional GET (ETag / Last-Modified) and kept a while; episodes are played as published.
 */
class PodcastSource(
    private val suggestions: List<PodcastSuggestion>,
    /** The feed URLs to search (the user's list). */
    private val feeds: () -> List<String>,
    /** A saved copy of a feed: (etag, lastModified, body), and where to save a fresh one. */
    private val load: (String) -> Triple<String?, String?, String>?,
    private val save: (String, Triple<String?, String?, String>) -> Unit,
) : Source {
    override val id = SourceId.PODCAST
    private val fresh = TtlCache<String, PodcastFeed>(30 * 60_000L, 50)

    override fun owns(url: String) = PodcastParser.isEpisode(url)

    fun suggestionFor(feedUrl: String) = suggestions.firstOrNull { it.matches(feedUrl) }

    /** One feed (from the cache if checked in the last 30 minutes, else a conditional GET). */
    fun feed(feedUrl: String): PodcastFeed {
        fresh.get(feedUrl)?.let { return it }
        val host = feedUrl.removePrefix("https://").substringBefore('/')
        val saved = load(feedUrl)
        val answer = SourceHttp.get(feedUrl, SourceHttp.podcast(host), accept = "application/rss+xml, application/xml, text/xml",
            conditional = saved?.let { it.first to it.second }, maxBytes = 16L * 1024 * 1024)
        val body = if (answer.code == 304 && saved != null) saved.third else answer.body
        if (answer.code != 304) save(feedUrl, Triple(answer.etag, answer.lastModified, body))
        return PodcastParser.parse(body, feedUrl, suggestionFor(feedUrl)).also { fresh.put(feedUrl, it) }
    }

    private fun all(kids: Boolean): List<PodcastFeed> = runBlocking(Dispatchers.IO) {
        feeds().map { url -> async { withTimeoutOrNull(10_000) { runCatching { feed(url) }.getOrNull() } } }.awaitAll().filterNotNull()
    }

    override fun search(query: String, kids: Boolean): List<SourceItem> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptyList()
        return all(kids).flatMap { f ->
            f.episodes.filter { e -> val t = (e.title + " " + f.title + " " + e.description).lowercase(); words.all { it in t } }.take(10)
        }
    }

    override fun featured(kids: Boolean): List<SourceItem> =
        all(kids).flatMap { it.episodes.take(3) }.sortedByDescending { it.publishedMs ?: 0 }

    override fun details(url: String): SourceItem? {
        val (enclosure, feedUrl) = PodcastParser.split(url) ?: return null
        return feed(feedUrl).episodes.firstOrNull { it.streams.firstOrNull()?.url == enclosure || it.url == url }
    }
}

/** The source rules from the app's assets (JSON text by file name). */
fun buildSources(asset: (String) -> String, podcastFactory: (List<PodcastSuggestion>) -> PodcastSource): List<Source> {
    fun <T> safely(block: () -> T): T? = runCatching(block).getOrNull()
    return listOfNotNull(
        NasaSource(),
        safely { BlenderSource(BlenderFilms.parse(asset("sources/blender_films.json"))) },
        safely { ArchiveSource(ArchiveRules.parse(asset("sources/archive_collections.json"))) },
        safely { CommonsSource(CommonsKids.parse(asset("sources/commons_kids.json"))) },
        safely { PeerTubeSource(PeerTubeInstances.parse(asset("sources/peertube_instances.json"))) },
        safely { podcastFactory(PodcastSuggestions.parse(asset("sources/podcasts.json"))) },
    )
}
