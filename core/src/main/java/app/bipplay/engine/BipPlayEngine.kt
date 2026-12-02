package app.bipplay.engine

import android.util.Xml
import app.bipplay.data.AStream
import app.bipplay.data.ChannelItem
import app.bipplay.data.Engine
import app.bipplay.data.EngineStats
import app.bipplay.data.Http
import app.bipplay.data.Profiles
import app.bipplay.data.Resolved
import app.bipplay.data.ResultItem
import app.bipplay.data.Settings
import app.bipplay.data.StreamKind
import app.bipplay.data.VideoItem
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * BipPlay's own YouTube engine. Talks directly to InnerTube (YouTube's internal API, the one
 * the official apps use) and to YouTube's public RSS feeds. It shares no code with NewPipe,
 * so a NewPipe bug or a change that only breaks NewPipe's parsing doesn't affect it.
 *
 * Videos: the "ways in" listed by the engine rules ([EngineRules], signed data; built in: the visionOS
 * app's plain direct links, then the Android VR app's HLS stream), in order ([WaysIn]). Legal boundary (docs/ENGINES.md): this engine never deciphers or
 * descrambles anything. Links that would need YouTube's player JavaScript (signature / "n"
 * parameter), a proof-of-origin token, or DRM are skipped; the router then asks NewPipe or yt-dlp.
 * No account, no cookies; requests are spaced, limited and paused when YouTube asks ([Politeness]).
 */
object BipPlayEngine {
    open class EngineException(message: String) : IOException(message)

    /** The channel or video doesn't exist (any more): nobody's fault, not counted against the engine. */
    class NotFound(message: String) : EngineException(message)

    private val polite = Politeness()
    private val searchCache = TtlCache<String, List<ResultItem>>(ttlMs = 10 * 60_000L, maxEntries = 30)
    private val feedCache = TtlCache<String, List<VideoItem>>(ttlMs = 5 * 60_000L, maxEntries = 300)

    private val JSON = "application/json".toMediaType()
    private val random = SecureRandom()
    private const val NONCE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val visitorCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private const val VISITOR_TTL_MS = 6 * 60 * 60 * 1000L

    private val locale get() = Locale.getDefault()
    private val hl get() = locale.language.ifBlank { "en" }
    private val gl get() = locale.country.ifBlank { "US" }

    private fun nonce(length: Int) =
        (1..length).map { NONCE_ALPHABET[random.nextInt(NONCE_ALPHABET.length)] }.joinToString("")

    // ------------------------------------------------------------------ InnerTube plumbing

    private fun context(p: ClientProfile, visitorData: String?): JSONObject {
        val client = JSONObject()
            .put("clientName", p.clientName)
            .put("clientVersion", p.clientVersion)
            .put("hl", hl)
            .put("gl", gl)
            .put("utcOffsetMinutes", 0)
        if (p.clientName != "WEB") client.put("clientScreen", "WATCH")
        p.platform?.let { client.put("platform", it) }
        visitorData?.let { client.put("visitorData", it) }
        p.deviceMake?.let { client.put("deviceMake", it) }
        p.deviceModel?.let { client.put("deviceModel", it) }
        p.osName?.let { client.put("osName", it) }
        p.osVersion?.let { client.put("osVersion", it) }
        if (p.androidSdkVersion > 0) client.put("androidSdkVersion", p.androidSdkVersion)
        return JSONObject()
            .put("client", client)
            .put("request", JSONObject().put("internalExperimentFlags", JSONArray()).put("useSsl", true))
            // Kids (only when the home server is away): YouTube's Restricted Mode on.
            .put("user", JSONObject().put("lockedSafetyMode", Profiles.isKid))
    }

    private fun post(url: String, p: ClientProfile, body: JSONObject): JSONObject = polite.call {
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON))
            .header("User-Agent", p.userAgent)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Name", p.clientId)
            .header("X-YouTube-Client-Version", p.clientVersion)
            .apply { if (p.clientName == "WEB") header("Origin", "https://www.youtube.com") }
            .build()
        Http.client.newCall(req).execute().use { resp ->
            polite.onStatus(resp.code, resp.header("Retry-After"))
            val text = resp.body.string()
            if (!resp.isSuccessful) throw EngineException("YouTube API error ${resp.code}")
            JSONObject(text)
        }
    }

    private fun visitorData(p: ClientProfile): String {
        visitorCache[p.key]?.let { (t, v) -> if (System.currentTimeMillis() - t < VISITOR_TTL_MS) return v }
        val json = post(
            "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
            p,
            JSONObject().put("context", context(p, null)),
        )
        val v = json.optJSONObject("responseContext")?.optString("visitorData").orEmpty()
        if (v.isBlank()) throw EngineException("Could not get visitor data")
        visitorCache[p.key] = System.currentTimeMillis() to v
        return v
    }

    // ------------------------------------------------------------------ videos

    fun videoId(url: String): String? {
        val patterns = listOf(
            Regex("[?&]v=([A-Za-z0-9_-]{11})"),
            Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
            Regex("/(?:shorts|live|embed|v)/([A-Za-z0-9_-]{11})"),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    /** Engine rules changed (or were loaded): politeness within the app's safe bounds. */
    fun applyRules(pack: RulePack) {
        polite.tune(pack.politeness.minGapMs, pack.politeness.maxParallel)
    }

    /**
     * Resolves a video: the engine rules' ways in, in order (built in: the visionOS app's direct links,
     * then the Android VR app's HLS manifest), skipping ways that keep failing, at most
     * [PackPoliteness.maxWaysPerVideo] per video. Blocking; call off the main thread.
     */
    fun resolve(url: String): Resolved {
        ClientProfiles.refreshIfStale()
        EngineRules.refreshInBackground()
        val id = videoId(url) ?: throw EngineException("Not a YouTube video link")
        val rules = EngineRules.current()
        val book = EngineStats.waysFor(rules)
        return WaysIn.tryInOrder(rules.ways, book, rules.politeness.maxWaysPerVideo) { way ->
            val r = player(id, url, way)
            if (!r.hasPlayableStreams) throw EngineException("no plain links")
            r
        }
    }

    private fun player(id: String, requestedUrl: String, way: WayIn): Resolved {
        val p = ClientProfiles.fresh(way.profile)
        val cpn = nonce(16)
        val kid = Profiles.isKid
        // YouTube's "viewer discretion" confirmation: grown-ups only, and (by default) only after they
        // chose Play for this video. Kids: never (such a video is refused instead).
        val confirm = ViewerDiscretion.gate.sendsConfirmation(id, kid, Settings.askViewerDiscretion)
        val body = JSONObject()
            .put("context", context(p, visitorData(p)))
            .put("videoId", id)
            .put("cpn", cpn)
            .apply { if (confirm) put("contentCheckOk", true).put("racyCheckOk", true) }
        val key = way.apiKey?.let { "&key=$it" }.orEmpty()
        val json = post(
            "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false&t=${nonce(12)}&id=$id$key",
            p,
            body,
        )

        val status = json.optJSONObject("playabilityStatus")
        val state = status?.optString("status")
        if (state != "OK") {
            val reason = status?.optString("reason")?.ifBlank { null } ?: state ?: "unknown"
            if (state == "CONTENT_CHECK_REQUIRED") throw ViewerDiscretion.gate.onCheckRequired(id, kid, confirm, reason)
            // Removed, or behind an age check (needs an account): the video, not the engine.
            if (state in setOf("ERROR", "AGE_CHECK_REQUIRED")) throw NotFound(reason)
            throw EngineException(reason)
        }
        val details = json.optJSONObject("videoDetails") ?: JSONObject()
        if (details.optString("videoId") != id) throw EngineException("Mismatched response")
        val data = json.optJSONObject("streamingData") ?: JSONObject()
        val headers = mapOf("User-Agent" to p.userAgent)

        val streams = if (Accept.DIRECT !in way.accept) emptyList() else buildList {
            data.optJSONArray("adaptiveFormats")?.forEachObject { f -> parseFormat(f, adaptive = true, cpn, headers)?.let { add(it) } }
            data.optJSONArray("formats")?.forEachObject { f -> parseFormat(f, adaptive = false, cpn, headers)?.let { add(it) } }
        }
        val hls = if (Accept.HLS in way.accept) data.optString("hlsManifestUrl").ifBlank { null } else null
        val channelId = details.optString("channelId").ifBlank { null }
        val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")

        return Resolved(
            url = requestedUrl,
            title = details.optString("title"),
            uploader = details.optString("author"),
            uploaderUrl = channelId?.let { "https://www.youtube.com/channel/$it" },
            uploaderAvatar = null,
            uploaderSubscribers = -1,
            thumbnail = thumbs?.let { if (it.length() > 0) it.getJSONObject(it.length() - 1).optString("url") else null },
            durationSec = details.optString("lengthSeconds").toLongOrNull() ?: 0,
            views = details.optString("viewCount").toLongOrNull() ?: -1,
            likes = -1,
            uploadDate = null,
            description = details.optString("shortDescription"),
            isLive = details.optBoolean("isLive"),
            hlsUrl = hls,
            dashUrl = null,
            hlsHeaders = headers,
            streams = streams,
            related = emptyList(),
            engine = Engine.BIPPLAY,
            ageLimit = if (json.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
                    ?.optBoolean("isFamilySafe", true) == false) 18 else 0,
        )
    }

    private fun parseFormat(f: JSONObject, adaptive: Boolean, cpn: String, headers: Map<String, String>): AStream? {
        fun range(key: String): LongRange? {
            val obj = f.optJSONObject(key) ?: return null
            val start = obj.optString("start").toLongOrNull() ?: return null
            val end = obj.optString("end").toLongOrNull() ?: return null
            return if (start >= 0 && end > start) start..end else null
        }
        // Never descrambled here: a format without a plain link (signatureCipher, needs YouTube's
        // player JavaScript) or with DRM is skipped. NewPipe / yt-dlp handle those videos.
        if (f.has("drmFamilies") || f.has("drmTrackType")) return null
        val url = f.optString("url").ifBlank { return null }
        val mime = f.optString("mimeType") // e.g. video/mp4; codecs="avc1.640028"
        val type = mime.substringBefore(";").trim()
        val codec = Regex("codecs=\"([^\"]+)\"").find(mime)?.groupValues?.get(1)?.substringBefore(",")?.trim() ?: ""
        val isAudio = type.startsWith("audio/")
        val kind = when {
            !adaptive -> StreamKind.MUXED
            isAudio -> StreamKind.AUDIO
            else -> StreamKind.VIDEO
        }
        val audioTrack = f.optJSONObject("audioTrack")
        return AStream(
            url = "$url&cpn=$cpn",
            kind = kind,
            height = f.optInt("height"),
            fps = f.optInt("fps"),
            codec = codec,
            container = type.substringAfter("/"),
            bitrate = f.optInt("averageBitrate").takeIf { it > 0 } ?: f.optInt("bitrate"),
            contentLength = f.optString("contentLength").toLongOrNull() ?: -1,
            headers = headers,
            isOriginalAudio = audioTrack == null || audioTrack.optBoolean("audioIsDefault", true),
            engine = Engine.BIPPLAY,
            initRange = range("initRange"),
            indexRange = range("indexRange"),
            mimeType = type,
            width = f.optInt("width"),
        )
    }

    // ------------------------------------------------------------------ search

    /** First page of search results (videos and channels). Blocking. */
    fun search(query: String): List<ResultItem> {
        val cacheKey = "${Profiles.isKid}|$query"
        searchCache.get(cacheKey)?.let { return it }
        val p = ClientProfiles.get("web")
        val json = post(
            "https://www.youtube.com/youtubei/v1/search?prettyPrint=false",
            p,
            JSONObject().put("context", context(p, null)).put("query", query),
        )
        val out = mutableListOf<ResultItem>()
        walk(json) { key, obj ->
            when (key) {
                "videoRenderer" -> videoFromRenderer(obj)?.let { out += ResultItem.Video(it) }
                "channelRenderer" -> {
                    val id = obj.optString("channelId")
                    if (id.isNotBlank()) {
                        out += ResultItem.Channel(
                            ChannelItem(
                                url = "https://www.youtube.com/channel/$id",
                                name = text(obj.optJSONObject("title")),
                                avatar = bestThumb(obj.optJSONObject("thumbnail"))?.let { if (it.startsWith("//")) "https:$it" else it },
                                subscribers = -1,
                            ),
                        )
                    }
                }
            }
        }
        return out.distinctBy {
            when (it) {
                is ResultItem.Video -> it.item.url
                is ResultItem.Channel -> it.item.url
                is ResultItem.Playlist -> it.item.url
            }
        }.also { if (it.isNotEmpty()) searchCache.put(cacheKey, it) }
    }

    private fun videoFromRenderer(r: JSONObject): VideoItem? {
        val id = r.optString("videoId").ifBlank { return null }
        val owner = r.optJSONObject("ownerText") ?: r.optJSONObject("longBylineText")
        val ownerId = owner?.optJSONArray("runs")?.optJSONObject(0)
            ?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
        return VideoItem(
            url = "https://www.youtube.com/watch?v=$id",
            title = text(r.optJSONObject("title")),
            uploader = text(owner),
            uploaderUrl = ownerId?.takeIf { it.startsWith("UC") }?.let { "https://www.youtube.com/channel/$it" },
            thumbnail = bestThumb(r.optJSONObject("thumbnail")),
            durationSec = parseDuration(text(r.optJSONObject("lengthText"))),
            views = text(r.optJSONObject("viewCountText")).filter { it.isDigit() }.toLongOrNull() ?: -1,
            uploadedText = text(r.optJSONObject("publishedTimeText")).ifBlank { null },
            uploadedEpochMs = null,
        )
    }

    // ------------------------------------------------------------------ RSS feed

    /** Latest videos of a channel from its public RSS feed. Needs a /channel/UC… URL. Blocking. */
    fun channelFeed(channelUrl: String): List<VideoItem> {
        val channelId = Regex("/channel/(UC[A-Za-z0-9_-]{22})").find(channelUrl)?.groupValues?.get(1)
            ?: throw EngineException("RSS needs a /channel/ URL")
        feedCache.get(channelId)?.let { return it }
        val req = Request.Builder()
            .url("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
            .header("User-Agent", Http.DESKTOP_USER_AGENT)
            .build()
        return polite.call {
            Http.client.newCall(req).execute().use { resp ->
                polite.onStatus(resp.code, resp.header("Retry-After"))
                if (resp.code == 404) throw NotFound("Channel not found")
                if (!resp.isSuccessful) throw EngineException("RSS error ${resp.code}")
                parseRss(resp.body.string(), channelUrl)
            }
        }.also { feedCache.put(channelId, it) }
    }

    private val rssDate = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun parseRss(xml: String, channelUrl: String): List<VideoItem> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xml.reader())
        val items = mutableListOf<VideoItem>()
        var inEntry = false
        var id = ""; var title = ""; var author = ""; var published = ""; var thumb: String? = null; var views = -1L
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "entry" -> {
                        inEntry = true
                        id = ""; title = ""; author = ""; published = ""; thumb = null; views = -1
                    }
                    "yt:videoId" -> if (inEntry) id = parser.nextText()
                    "title" -> if (inEntry) title = parser.nextText()
                    "name" -> if (inEntry) author = parser.nextText()
                    "published" -> if (inEntry) published = parser.nextText()
                    "media:thumbnail" -> if (inEntry) thumb = parser.getAttributeValue(null, "url")
                    "media:statistics" -> if (inEntry) views = parser.getAttributeValue(null, "views")?.toLongOrNull() ?: -1
                }
                XmlPullParser.END_TAG -> if (parser.name == "entry" && inEntry) {
                    inEntry = false
                    if (id.isNotBlank()) {
                        val epoch = runCatching { synchronized(rssDate) { rssDate.parse(published)?.time } }.getOrNull()
                        items += VideoItem(
                            url = "https://www.youtube.com/watch?v=$id",
                            title = title,
                            uploader = author,
                            uploaderUrl = channelUrl,
                            thumbnail = thumb,
                            durationSec = 0,
                            views = views,
                            uploadedText = published.take(10).ifBlank { null },
                            uploadedEpochMs = epoch,
                        )
                    }
                }
            }
            event = parser.next()
        }
        return items
    }

    // ------------------------------------------------------------------ JSON helpers

    private inline fun JSONArray.forEachObject(block: (JSONObject) -> Unit) {
        for (i in 0 until length()) optJSONObject(i)?.let(block)
    }

    /** Visits every object in the tree; layout changes in YouTube's responses don't break this. */
    private fun walk(node: Any?, visit: (String, JSONObject) -> Unit) {
        when (node) {
            is JSONObject -> node.keys().forEach { k ->
                val child = node.opt(k)
                if (child is JSONObject) visit(k, child)
                walk(child, visit)
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }

    private fun text(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").takeIf { it.isNotEmpty() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    private fun bestThumb(o: JSONObject?): String? {
        val arr = o?.optJSONArray("thumbnails") ?: return null
        if (arr.length() == 0) return null
        return arr.optJSONObject(arr.length() - 1)?.optString("url")
    }

    private fun parseDuration(text: String): Long {
        val parts = text.split(":").mapNotNull { it.trim().toLongOrNull() }
        if (parts.isEmpty()) return 0
        return parts.fold(0L) { acc, v -> acc * 60 + v }
    }
}
