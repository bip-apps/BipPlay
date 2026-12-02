package app.bipplay.sources

import app.bipplay.data.StreamKind
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import java.net.URLDecoder
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory

// Pure parsers, one per source: the API's answer (JSON / XML text) to [SourceItem]s, with the
// licence and kids rules applied. Unit-tested with recorded answers (core/src/test/resources/sources).

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
private fun dec(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

/** One value or a list of values (the Internet Archive answers both ways). */
private fun JSONObject.list(name: String): List<String> = when (val v = opt(name)) {
    is JSONArray -> (0 until v.length()).map { v.optString(it) }.filter { it.isNotBlank() }
    null, JSONObject.NULL -> emptyList()
    else -> listOf(v.toString()).filter { it.isNotBlank() }
}

// ---------------------------------------------------------------------------------------- NASA

/** NASA Image and Video Library (images-api.nasa.gov). Public domain; credit "NASA". */
object NasaParser {
    const val PAGE = "https://images.nasa.gov/details/"

    fun pageUrl(nasaId: String) = PAGE + enc(nasaId)
    fun idOf(url: String): String? = url.takeIf { it.startsWith(PAGE) }?.removePrefix(PAGE)?.substringBefore('?')
        ?.takeIf { it.isNotBlank() }?.let(::dec)

    fun search(json: String): List<SourceItem> {
        val items = JSONObject(json).optJSONObject("collection")?.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.getJSONObject(i)
            val d = it.optJSONArray("data")?.optJSONObject(0) ?: return@mapNotNull null
            val type = d.optString("media_type")
            if (type != "video" && type != "audio") return@mapNotNull null
            val links = it.optJSONArray("links")
            val thumb = (0 until (links?.length() ?: 0)).map { k -> links!!.getJSONObject(k) }
                .firstOrNull { l -> l.optString("render") == "image" }?.optString("href")
            item(d, SourceText.httpsEscaped(thumb))
        }
    }

    /** One item from its metadata ("data" object of a search hit). */
    fun item(d: JSONObject, thumbnail: String?): SourceItem? {
        val id = d.optString("nasa_id").ifBlank { return null }
        val center = d.optString("center").takeIf { it.isNotBlank() && it != "HQ" }
        val author = listOfNotNull("NASA", center).joinToString(" / ")
        val people = (d.list("photographer") + d.list("secondary_creator")).filter { !it.equals("NASA", true) }.distinct()
        val credit = "Credit: " + (listOf(author) + people).joinToString(", ")
        val url = pageUrl(id)
        val title = d.optString("title").ifBlank { id }
        return SourceItem(
            url = url, source = SourceId.NASA, title = title, author = author,
            authorUrl = "https://images.nasa.gov/", thumbnail = thumbnail, durationSec = 0,
            description = SourceText.plain(d.optString("description")),
            publishedText = SourceText.year(d.optString("date_created")),
            publishedMs = SourceText.epochMs(d.optString("date_created")),
            credit = Credit(SourceId.NASA, author, Licence.NASA, url,
                "$title · $credit · NASA media, public domain in the US (no endorsement implied)", downloadAllowed = true),
            kids = KidsInfo(trust = 95),
            tags = d.list("keywords"),
        )
    }

    /** The files of one item (/asset/{id}): MP4 renditions (or audio), best first. */
    fun assets(json: String): List<SourceStream> {
        val items = JSONObject(json).optJSONObject("collection")?.optJSONArray("items") ?: return emptyList()
        val hrefs = (0 until items.length()).mapNotNull { SourceText.httpsEscaped(items.getJSONObject(it).optString("href")) }
        val video = hrefs.filter { it.lowercase().endsWith(".mp4") }.mapNotNull { url ->
            val name = url.substringAfterLast('~', "").substringBeforeLast('.')
            val height = when (name) {
                "preview" -> 240; "mobile", "small" -> 360; "medium" -> 540; "large" -> 720; "orig" -> 1080
                else -> return@mapNotNull null
            }
            SourceStream(url, StreamKind.MUXED, "video/mp4", height, codec = "avc1",
                label = name.replaceFirstChar { it.uppercase() } + " MP4")
        }
        val audio = hrefs.filter { it.lowercase().endsWith(".mp3") || it.lowercase().endsWith(".m4a") }.map { url ->
            val m4a = url.lowercase().endsWith(".m4a")
            SourceStream(url, StreamKind.AUDIO, if (m4a) "audio/mp4" else "audio/mpeg", label = if (m4a) "M4A" else "MP3")
        }
        return video.sortedByDescending { it.height } + audio
    }
}

// --------------------------------------------------------------------------- Internet Archive

/** The Internet Archive (advancedsearch + metadata). Only licensed or allowlisted items. */
object ArchiveParser {
    const val PAGE = "https://archive.org/details/"

    fun idOf(url: String): String? = url.takeIf { it.startsWith(PAGE) }?.removePrefix(PAGE)?.substringBefore('/')
        ?.substringBefore('?')?.takeIf { it.isNotBlank() }

    /** Why an item may be shown, or null (hidden): its licence, or a collection that lets anyone watch. */
    private class Rights(val licence: Licence, val download: Boolean, val collection: ArchiveCollection?, val trust: Int)

    private fun rights(licenseUrl: String?, collections: List<String>, rules: ArchiveRules): Rights? {
        val coll = rules.collection(collections)
        Licence.fromUrl(licenseUrl)?.let { return Rights(it, true, coll, coll?.trust ?: rules.licensedTrust) }
        if (coll != null && coll.watchWithoutLicence) {
            return Rights(Licence(LicenceKind.COLLECTION_PERMISSION, "Shared for free viewing by ${coll.name}", null),
                coll.downloadWithoutLicence, coll, coll.trust)
        }
        return null
    }

    private fun item(o: JSONObject, rules: ArchiveRules): SourceItem? {
        val id = o.optString("identifier").ifBlank { return null }
        val type = o.optString("mediatype")
        if (type != "movies" && type != "audio") return null
        val collections = o.list("collection")
        val r = rights(o.optString("licenseurl").ifBlank { null }, collections, rules) ?: return null
        val title = o.list("title").firstOrNull() ?: id
        val creator = o.list("creator").firstOrNull()
        val author = creator ?: r.collection?.name ?: "Internet Archive"
        val coll = r.collection?.id ?: collections.firstOrNull()
        val url = PAGE + id
        val attribution = listOfNotNull(title, creator, r.collection?.name, r.licence.name, "via the Internet Archive").joinToString(" · ")
        return SourceItem(
            url = url, source = SourceId.ARCHIVE, title = title, author = author,
            authorUrl = coll?.let { PAGE + it }, thumbnail = "https://archive.org/services/img/$id", durationSec = 0,
            description = SourceText.plain(o.list("description").firstOrNull()),
            publishedText = SourceText.year(o.optString("date")),
            publishedMs = SourceText.epochMs(o.optString("date")),
            credit = Credit(SourceId.ARCHIVE, author, r.licence, url, attribution, downloadAllowed = r.download,
                note = if (!r.download) "Plays here; not offered for download (no free licence on this item)" else null),
            kids = KidsInfo(trust = r.trust, kidsPool = r.collection?.kids ?: true),
            tags = o.list("subject"),
        )
    }

    /** advancedsearch.php?output=json: items that pass the licence rules. */
    fun search(json: String, rules: ArchiveRules): List<SourceItem> {
        val docs = JSONObject(json).optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        return (0 until docs.length()).mapNotNull { item(docs.getJSONObject(it), rules) }
    }

    /** The query that only asks for what may be shown (the parser checks again). */
    fun query(userQuery: String, rules: ArchiveRules): String {
        val open = rules.collections.filter { it.watchWithoutLicence }.joinToString(" OR ") { it.id }
        val rights = if (open.isEmpty()) "licenseurl:*creativecommons.org*" else "(licenseurl:*creativecommons.org* OR collection:($open))"
        val q = userQuery.replace(Regex("[\\\\\"():\\[\\]{}^~*?]"), " ").trim()
        return "($q) AND mediatype:(movies OR audio) AND $rights"
    }

    /** /metadata/{id}: the item again (rules re-checked) with its playable files. */
    fun details(json: String, rules: ArchiveRules): SourceItem? {
        val o = JSONObject(json)
        val meta = o.optJSONObject("metadata") ?: return null
        val base = item(meta, rules) ?: return null
        val id = meta.optString("identifier")
        val files = o.optJSONArray("files") ?: JSONArray()
        val all = (0 until files.length()).map { files.getJSONObject(it) }
        fun url(f: JSONObject) = "https://archive.org/download/$id/" + f.optString("name").split('/').joinToString("/") { enc(it) }
        fun seconds(f: JSONObject): Long {
            val l = f.optString("length")
            return if (':' in l) l.split(':').fold(0L) { acc, p -> acc * 60 + (p.toDoubleOrNull()?.toLong() ?: 0) }
            else l.toDoubleOrNull()?.toLong() ?: 0
        }
        val video = all.filter { f ->
            val n = f.optString("name").lowercase(); val fmt = f.optString("format").lowercase()
            n.endsWith(".mp4") && ("h.264" in fmt || "mpeg4" in fmt)
        }.map { f ->
            SourceStream(url(f), StreamKind.MUXED, "video/mp4", f.optString("height").toIntOrNull() ?: 0, codec = "avc1",
                size = f.optString("size").toLongOrNull() ?: -1,
                label = (f.optString("height").toIntOrNull()?.let { "${it}p " } ?: "") + "MP4")
        }.sortedByDescending { it.height }
        val audio = all.filter { f ->
            val n = f.optString("name").lowercase()
            n.endsWith(".mp3") || n.endsWith(".m4a")
        }.sortedBy { it.optString("name") }.take(1).map { f ->
            val m4a = f.optString("name").lowercase().endsWith(".m4a")
            SourceStream(url(f), StreamKind.AUDIO, if (m4a) "audio/mp4" else "audio/mpeg",
                size = f.optString("size").toLongOrNull() ?: -1, label = if (m4a) "M4A" else "MP3")
        }
        val streams = video + if (video.isEmpty()) audio else emptyList()
        if (streams.isEmpty()) return null
        val duration = all.filter { url(it) in streams.map { s -> s.url } }.maxOfOrNull { seconds(it) } ?: 0
        return base.copy(streams = streams, durationSec = duration)
    }
}

// --------------------------------------------------------------------------- Wikimedia Commons

/** Wikimedia Commons videos (MediaWiki API). Licence and author from extmetadata. */
object CommonsParser {
    const val PAGE = "https://commons.wikimedia.org/wiki/File:"

    fun titleOf(url: String): String? = url.takeIf { it.startsWith(PAGE) }?.removePrefix(PAGE)?.substringBefore('?')
        ?.takeIf { it.isNotBlank() }?.let { "File:" + dec(it).replace('_', ' ') }

    fun pageUrl(title: String) = PAGE + enc(title.removePrefix("File:").replace(' ', '_')).replace("%2C", ",")

    private fun JSONObject.meta(name: String): String? =
        optJSONObject("extmetadata")?.optJSONObject(name)?.opt("value")?.toString()?.takeIf { it.isNotBlank() }

    private fun codecOf(type: String): String {
        val t = type.lowercase()
        return when {
            "av01" in t || "av1" in t -> "av01"
            "vp9" in t -> "vp9"
            "vp8" in t -> "vp8"
            "theora" in t -> "theora"
            "avc" in t || "h264" in t -> "avc1"
            else -> ""
        }
    }

    /** WebM (VP9 / AV1, VP8 last) transcodes, best first. Theora, MPEG-4 Part 2 and manifests are skipped. */
    fun streams(info: JSONObject): List<SourceStream> {
        val ders = info.optJSONArray("derivatives") ?: JSONArray()
        val out = (0 until ders.length()).map { ders.getJSONObject(it) }.mapNotNull { d ->
            val type = d.optString("type")
            val codec = codecOf(type)
            if (!type.startsWith("video/webm") || codec !in setOf("vp9", "av01", "vp8")) return@mapNotNull null
            val src = SourceText.https(d.optString("src")) ?: return@mapNotNull null
            SourceStream(src, StreamKind.MUXED, "video/webm", d.optInt("height"), d.optInt("width"), codec,
                bitrate = d.optInt("bandwidth"), label = "${d.optInt("height")}p WebM (${codec.uppercase()})")
        }.toMutableList()
        // The original itself, when it is a WebM (its codec isn't listed; VP8/VP9 are the norm).
        if (out.isEmpty() && info.optString("mime") == "video/webm") {
            SourceText.https(info.optString("url"))?.substringBefore("?utm_")?.let {
                out += SourceStream(it, StreamKind.MUXED, "video/webm", info.optInt("height"), info.optInt("width"), "vp9",
                    size = info.optLong("size", -1), label = "${info.optInt("height")}p WebM (original)")
            }
        }
        val rank = mapOf("vp9" to 0, "av01" to 1, "vp8" to 2)
        return out.sortedWith(compareByDescending<SourceStream> { it.height }.thenBy { rank[it.codec] ?: 3 })
            .distinctBy { it.height to it.codec }
    }

    fun item(page: JSONObject, kids: CommonsKids): SourceItem? {
        val info = page.optJSONArray("videoinfo")?.optJSONObject(0) ?: page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return null
        if (!info.optString("mime").startsWith("video/") && !info.optString("mediatype").equals("VIDEO", true)) return null
        if (info.meta("NonFree")?.equals("true", true) == true) return null
        val licence = Licence.fromShortName(info.meta("LicenseShortName"), info.meta("LicenseUrl")) ?: return null
        val streams = streams(info)
        if (streams.isEmpty()) return null // e.g. Theora-only
        val title = page.optString("title").ifBlank { return null }
        val name = info.meta("ObjectName") ?: title.removePrefix("File:").substringBeforeLast('.')
        val author = SourceText.plain(info.meta("Artist")).ifBlank { SourceText.plain(info.meta("Credit")).ifBlank { "Unknown author" } }
        val url = SourceText.https(info.optString("descriptionurl"))?.takeIf { it.startsWith(PAGE) } ?: pageUrl(title)
        val categories = (info.meta("Categories")?.split('|').orEmpty() +
            (page.optJSONArray("categories")?.let { c -> (0 until c.length()).map { c.getJSONObject(it).optString("title") } }.orEmpty()))
            .map { it.removePrefix("Category:").trim() }.filter { it.isNotEmpty() }.distinct()
        val thumb = SourceText.https(info.optString("thumburl").ifBlank { null })?.substringBefore("?utm_")
            ?: ("https://commons.wikimedia.org/wiki/Special:FilePath/" + enc(title.removePrefix("File:").replace(' ', '_')) + "?width=640")
        return SourceItem(
            url = url, source = SourceId.COMMONS, title = name, author = author,
            authorUrl = null, thumbnail = thumb, durationSec = info.optDouble("duration", 0.0).toLong(),
            description = SourceText.plain(info.meta("ImageDescription")),
            publishedText = SourceText.year(info.meta("DateTimeOriginal")),
            publishedMs = SourceText.epochMs(info.meta("DateTimeOriginal")),
            credit = Credit(SourceId.COMMONS, author, licence, url,
                "$name · $author · ${licence.name} · via Wikimedia Commons", downloadAllowed = true),
            kids = KidsInfo(trust = 60, kidsPool = kids.allowed(categories)),
            streams = streams,
            tags = categories,
        )
    }

    /** generator=search / titles=… answers: videos with a clear free licence and a playable WebM. */
    fun search(json: String, kids: CommonsKids): List<SourceItem> {
        val pages = JSONObject(json).optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
        return (0 until pages.length()).map { pages.getJSONObject(it) }
            .sortedBy { it.optInt("index", Int.MAX_VALUE) }
            .mapNotNull { item(it, kids) }
    }
}

// ----------------------------------------------------------------------------------- PeerTube

/** PeerTube instances from the allowlist ([PeerTubeInstances]). */
object PeerTubeParser {
    /** https://host/w/{id} or /videos/watch/{id} on an allowlisted host: (host, id). */
    fun idOf(url: String, hosts: Collection<String>): Pair<String, String>? {
        if (!url.startsWith("https://")) return null
        val rest = url.removePrefix("https://")
        val host = rest.substringBefore('/').lowercase()
        if (host !in hosts) return null
        val path = "/" + rest.substringAfter('/', "")
        val id = when {
            path.startsWith("/w/") -> path.removePrefix("/w/")
            path.startsWith("/videos/watch/") -> path.removePrefix("/videos/watch/")
            else -> return null
        }.substringBefore('?').substringBefore('/')
        return if (id.isBlank()) null else host to id
    }

    /** PeerTube's licence ids (see /api/v1/videos/licences); anything else: shared by its creator. */
    fun licence(o: JSONObject?, host: String): Licence {
        val id = o?.optInt("id", 0) ?: 0
        fun cc(kind: LicenceKind, name: String, path: String) = Licence(kind, name, "https://creativecommons.org/licenses/$path/4.0/")
        return when (id) {
            1 -> cc(LicenceKind.CC_BY, "CC BY", "by")
            2 -> cc(LicenceKind.CC_BY_SA, "CC BY-SA", "by-sa")
            3 -> cc(LicenceKind.CC_BY_ND, "CC BY-ND", "by-nd")
            4 -> cc(LicenceKind.CC_BY_NC, "CC BY-NC", "by-nc")
            5 -> cc(LicenceKind.CC_BY_NC_SA, "CC BY-NC-SA", "by-nc-sa")
            6 -> cc(LicenceKind.CC_BY_NC_ND, "CC BY-NC-ND", "by-nc-nd")
            7 -> Licence(LicenceKind.CC0, "Public domain dedication", "https://creativecommons.org/publicdomain/zero/1.0/")
            else -> Licence(LicenceKind.CREATOR_PUBLISHED, "Published by its creator on $host", null)
        }
    }

    /** Sensitive content as the instance marks it: nsfw, or any nsfwFlags (violent, shocking, sex). */
    fun flagged(v: JSONObject): String? = when {
        v.optBoolean("nsfw") -> "marked sensitive (nsfw)"
        v.optInt("nsfwFlags", 0) != 0 -> "sensitive content flags " + v.optInt("nsfwFlags")
        else -> null
    }

    private fun thumb(v: JSONObject, host: String): String? {
        val list = v.optJSONArray("thumbnails")
        val best = (0 until (list?.length() ?: 0)).map { list!!.getJSONObject(it) }
            .filter { it.optString("aspectRatio") != "1:1" }.maxByOrNull { it.optInt("width") }?.optString("fileUrl")
        return SourceText.https(best) ?: (v.optString("previewPath").ifBlank { v.optString("thumbnailPath") }
            .takeIf { it.startsWith("/") }?.let { "https://$host$it" })
    }

    /** One video, or null when it must not be shown (sensitive, or a remote video for kids). */
    fun item(v: JSONObject, instance: PeerTubeInstance, kids: Boolean): SourceItem? {
        if (flagged(v) != null) return null
        val local = v.optBoolean("isLocal", true)
        if (kids && !local) return null
        val id = v.optString("shortUUID").ifBlank { v.optString("uuid") }.ifBlank { return null }
        val host = instance.host
        val url = "https://$host/w/$id"
        val channel = v.optJSONObject("channel")
        val author = channel?.optString("displayName")?.ifBlank { null } ?: v.optJSONObject("account")?.optString("displayName") ?: host
        val channelUrl = SourceText.https(channel?.optString("url"))
        val licence = licence(v.optJSONObject("licence"), host)
        val title = v.optString("name")
        val download = v.optBoolean("downloadEnabled", false)
        return SourceItem(
            url = url, source = SourceId.PEERTUBE, title = title, author = author,
            authorUrl = channelUrl, thumbnail = thumb(v, host), durationSec = v.optLong("duration"),
            description = SourceText.plain(v.optString("description").ifBlank { v.optString("truncatedDescription") }),
            publishedText = SourceText.year(v.optString("publishedAt")),
            publishedMs = SourceText.epochMs(v.optString("publishedAt")),
            credit = Credit(SourceId.PEERTUBE, author, licence, url,
                "$title · $author · ${licence.name} · via ${instance.name}", downloadAllowed = download,
                note = if (!download) "Downloads are turned off for this video" else null),
            kids = KidsInfo(trust = if (local) instance.trust else instance.trust - 15, kidsPool = instance.kids && local),
            tags = strings(v.optJSONArray("tags")),
            isLive = v.optBoolean("isLive"),
        )
    }

    fun search(json: String, instance: PeerTubeInstance, kids: Boolean): List<SourceItem> {
        val data = JSONObject(json).optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { item(data.getJSONObject(it), instance, kids) }
    }

    /** /api/v1/videos/{id}: playable files (web videos, else the HLS playlist), download only if enabled. */
    fun details(json: String, instance: PeerTubeInstance, kids: Boolean): SourceItem? {
        val v = JSONObject(json)
        val base = item(v, instance, kids) ?: return null
        val files = v.optJSONArray("files") ?: JSONArray()
        val plain = (0 until files.length()).map { files.getJSONObject(it) }.mapNotNull { f ->
            val url = SourceText.https(f.optString("fileUrl")) ?: return@mapNotNull null
            val res = f.optJSONObject("resolution")?.optInt("id") ?: 0
            val audioOnly = res == 0 || f.optBoolean("hasVideo", true) == false
            SourceStream(url, if (audioOnly) StreamKind.AUDIO else StreamKind.MUXED, if (audioOnly) "audio/mp4" else "video/mp4",
                res, codec = if (audioOnly) "" else "avc1", size = f.optLong("size", -1),
                label = if (audioOnly) "Audio" else "${res}p MP4")
        }.sortedByDescending { it.height }
        val hls = v.optJSONArray("streamingPlaylists")?.let { p ->
            (0 until p.length()).map { p.getJSONObject(it) }.firstNotNullOfOrNull { SourceText.https(it.optString("playlistUrl").ifBlank { null }) }
        }
        val streams = plain.ifEmpty { listOfNotNull(hls?.let { SourceStream(it, StreamKind.MUXED, "application/x-mpegURL", hls = true, label = "HLS") }) }
        if (streams.isEmpty()) return null
        val download = v.optBoolean("downloadEnabled", false) && plain.isNotEmpty()
        return base.copy(streams = streams, credit = base.credit.copy(downloadAllowed = download,
            note = if (!download) "Downloads are turned off for this video" else null))
    }
}

// ------------------------------------------------------------------------------------ Podcasts

/** A podcast feed as the app shows it. */
data class PodcastFeed(
    val feedUrl: String,
    val title: String,
    val author: String,
    val image: String?,
    val explicit: Boolean,
    val episodes: List<SourceItem>,
)

/** Podcasts via RSS: enclosures are played as published (ads included), never changed. */
object PodcastParser {
    private const val MARK = "#bip-podcast="

    /** An episode's key: its enclosure, plus which feed it came from (to find it again). */
    fun episodeUrl(enclosure: String, feedUrl: String) = enclosure + MARK + enc(feedUrl)
    fun isEpisode(url: String) = MARK in url
    fun split(url: String): Pair<String, String>? {
        val i = url.indexOf(MARK).takeIf { it > 0 } ?: return null
        return url.substring(0, i) to dec(url.substring(i + MARK.length))
    }

    private fun yes(v: String?) = v?.trim()?.lowercase() in setOf("yes", "true", "explicit")

    private fun Element.child(name: String): Element? {
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.tagName == name) return n
        }
        return null
    }

    private fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun durationOf(t: String?): Long {
        val s = t?.trim().orEmpty()
        if (s.isEmpty()) return 0
        return if (':' in s) s.split(':').fold(0L) { acc, p -> acc * 60 + (p.trim().toLongOrNull() ?: 0) } else s.toDoubleOrNull()?.toLong() ?: 0
    }

    private fun date(t: String?): Long? = runCatching {
        java.time.ZonedDateTime.parse(t!!.trim(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()

    /**
     * Parses an RSS feed. [suggestion] is the matching entry of podcasts.json (null = a feed the
     * user added): it says whether the feed carries sponsor messages and may be offered to kids.
     */
    fun parse(xml: String, feedUrl: String, suggestion: PodcastSuggestion?): PodcastFeed {
        val f = DocumentBuilderFactory.newInstance()
        // No external entities or DTDs: a feed is data from the internet.
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        f.isExpandEntityReferences = false
        f.isNamespaceAware = false
        val doc = f.newDocumentBuilder().parse(xml.trimStart('﻿').byteInputStream(Charsets.UTF_8))
        val channel = doc.documentElement.child("channel") ?: throw IllegalArgumentException("not an RSS feed")
        val show = SourceText.plain(channel.text("title")).ifBlank { "Podcast" }
        val author = SourceText.plain(channel.text("itunes:author") ?: channel.text("author")).ifBlank { show }
        val image = SourceText.https(channel.child("itunes:image")?.getAttribute("href")?.ifBlank { null }
            ?: channel.child("image")?.text("url"))
        val explicit = yes(channel.text("itunes:explicit"))
        val ads = suggestion?.ads ?: true // a feed nobody checked may carry sponsor messages
        val kidsPool = suggestion?.kids == true && !ads && !explicit
        val nodes = channel.getElementsByTagName("item")
        val episodes = (0 until nodes.length).mapNotNull { i ->
            val it = nodes.item(i) as? Element ?: return@mapNotNull null
            val enc = it.child("enclosure") ?: return@mapNotNull null
            val type = enc.getAttribute("type").lowercase()
            val media = SourceText.https(enc.getAttribute("url")) ?: return@mapNotNull null
            val kind = when {
                type.startsWith("video/") -> StreamKind.MUXED
                type.startsWith("audio/") || type.isEmpty() -> StreamKind.AUDIO
                else -> return@mapNotNull null
            }
            val epExplicit = explicit || yes(it.text("itunes:explicit"))
            val title = SourceText.plain(it.text("title")).ifBlank { show }
            val url = episodeUrl(media, feedUrl)
            val ms = date(it.text("pubDate"))
            val note = if (ads) "This show may contain sponsor messages" else null
            SourceItem(
                url = url, source = SourceId.PODCAST, title = title, author = show,
                authorUrl = feedUrl,
                thumbnail = SourceText.https(it.child("itunes:image")?.getAttribute("href")?.ifBlank { null }) ?: image,
                durationSec = durationOf(it.text("itunes:duration")),
                description = SourceText.plain(it.text("description") ?: it.text("itunes:summary")).take(1000),
                publishedText = ms?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString() },
                publishedMs = ms,
                credit = Credit(SourceId.PODCAST, author,
                    Licence(LicenceKind.CREATOR_PUBLISHED, "Published by $show in its public feed", null), feedUrl,
                    "$title · $show · played as published in its feed", downloadAllowed = true, note = note),
                kids = KidsInfo(trust = if (kidsPool) 80 else 40, adult = epExplicit,
                    adultReason = if (epExplicit) "marked explicit by the podcast" else null,
                    kidsPool = kidsPool && !epExplicit, hasAds = ads),
                streams = listOf(SourceStream(media, kind, type, size = enc.getAttribute("length").toLongOrNull() ?: -1,
                    label = if (kind == StreamKind.AUDIO) type.substringAfter('/').uppercase().ifBlank { "Audio" } else "Video")),
            )
        }
        return PodcastFeed(feedUrl, show, author, image, explicit, episodes)
    }
}
