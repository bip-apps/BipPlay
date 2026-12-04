package app.bipplay.sources

import android.content.Context
import android.util.Log
import app.bipplay.data.AStream
import app.bipplay.data.Engine
import app.bipplay.data.Http
import app.bipplay.data.RequestStyle
import app.bipplay.data.Resolved
import app.bipplay.data.StreamHints
import app.bipplay.data.StreamKind
import app.bipplay.data.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The legal sources besides YouTube (docs/SOURCES.md), on the phone and the TV: search, featured,
 * details and playback, separate from the YouTube engines. Items are played straight from the
 * source's own servers; nothing goes through the home server (it only checks a kid's results).
 */
object Sources {
    private const val TAG = "Sources"
    private lateinit var appContext: Context
    @Volatile private var all: List<Source> = emptyList()

    fun init(context: Context) {
        appContext = context.applicationContext
        val version = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }.getOrNull() ?: "0"
        SourceHttp.userAgent = "BipPlay/$version (https://github.com/bip-apps/BipPlay; Android)"
        PodcastFeeds.init(appContext)
        all = buildSources({ name -> appContext.assets.open(name).bufferedReader().use { it.readText() } }) { suggested ->
            PodcastSource(suggested, PodcastFeeds::urls, PodcastFeeds::cached, PodcastFeeds::keep)
        } + OurVideosSource(
            fetch = app.bipplay.data.ServerClient::ours,
            origin = app.bipplay.data.ServerClient::origin,
            who = { app.bipplay.data.Profiles.currentId },
        )
    }

    val sources: List<Source> get() = all
    fun get(id: SourceId): Source? = all.firstOrNull { it.id == id }
    val podcasts: PodcastSource? get() = get(SourceId.PODCAST) as? PodcastSource
    /** "Our videos" (the family's own, through the home server); null before [init]. */
    val ours: OurVideosSource? get() = get(SourceId.OURS) as? OurVideosSource
    val peertubeInstances: List<PeerTubeInstance> get() = (get(SourceId.PEERTUBE) as? PeerTubeSource)?.instances.orEmpty()

    /** The source that plays [url], if it isn't a YouTube link. */
    fun owner(url: String): Source? = all.firstOrNull { runCatching { it.owns(url) }.getOrDefault(false) }
    fun owns(url: String): Boolean = owner(url) != null

    /** Search the chosen sources at once (each with its own time limit); a failing source is skipped. */
    suspend fun search(query: String, ids: List<SourceId>, kids: Boolean): List<SourceItem> = coroutineScope {
        all.filter { it.id in ids }.map { s ->
            async(Dispatchers.IO) {
                withTimeoutOrNull(12_000) {
                    runCatching { runInterruptible { s.search(query, kids) } }
                        .onFailure { Log.w(TAG, "${s.id} search failed: ${it.message}") }
                        .getOrDefault(emptyList())
                } ?: emptyList()
            }
        }.awaitAll().let(::interleave)
    }

    suspend fun featured(ids: List<SourceId>, kids: Boolean): List<SourceItem> = coroutineScope {
        all.filter { it.id in ids }.map { s ->
            async(Dispatchers.IO) {
                withTimeoutOrNull(12_000) {
                    runCatching { runInterruptible { s.featured(kids) } }.getOrDefault(emptyList())
                } ?: emptyList()
            }
        }.awaitAll().let(::interleave)
    }

    /** One from each source in turn, so no source fills the whole page. */
    fun <T> interleave(lists: List<List<T>>): List<T> =
        lists.flatMap { it.withIndex() }.sortedBy { it.index }.map { it.value }

    /** Full details (streams included) of one item, or an error the user can read. */
    suspend fun details(url: String): SourceItem = withContext(Dispatchers.IO) {
        val source = owner(url) ?: throw IOException("Unknown source")
        runInterruptible { source.details(url) }
            ?: throw IOException("This ${source.id.label} item is no longer available or no longer has a clear licence")
    }

    /** What the player and the downloads need, built from a source item. */
    fun resolved(item: SourceItem): Resolved {
        val hls = item.streams.firstOrNull { it.hls }?.url
        val streams = item.streams.filter { !it.hls }.map { s ->
            // Plain HTTPS files: fetched with a normal Range request and our User-Agent.
            Http.registerHints(s.url, StreamHints(mapOf("User-Agent" to SourceHttp.userAgent), s.size, RequestStyle.RANGE_HEADER))
            AStream(
                url = s.url, kind = s.kind, height = s.height, codec = s.codec,
                container = containerOf(s), bitrate = s.bitrate, contentLength = s.size,
                engine = Engine.NEWPIPE, // placeholder: no NewPipe data, so the player plays the file as it is
                mimeType = s.mime, width = s.width,
            )
        }
        return Resolved(
            url = item.url, title = item.title, uploader = item.author, uploaderUrl = item.authorUrl,
            uploaderAvatar = null, uploaderSubscribers = -1, thumbnail = item.thumbnail,
            durationSec = item.durationSec, views = -1, likes = -1, uploadDate = item.publishedText,
            description = item.description, isLive = item.isLive, hlsUrl = hls, dashUrl = null,
            hlsHeaders = mapOf("User-Agent" to SourceHttp.userAgent), streams = streams, related = emptyList(),
            engine = Engine.NEWPIPE, origin = item.credit,
        )
    }

    private fun containerOf(s: SourceStream): String = when {
        s.mime.contains("webm") -> "webm"
        s.mime.contains("quicktime") -> "mov"
        s.mime.contains("mpeg") && s.kind == StreamKind.AUDIO -> "mp3"
        s.mime.contains("mp4") && s.kind == StreamKind.AUDIO -> "m4a"
        s.mime.contains("mp4") -> "mp4"
        else -> s.url.substringAfterLast('.', "").substringBefore('?').lowercase().take(4)
    }

    /** A result row. */
    fun toVideo(item: SourceItem, note: String? = null) = VideoItem(
        url = item.url, title = item.title, uploader = item.author, uploaderUrl = item.authorUrl,
        thumbnail = item.thumbnail, durationSec = item.durationSec, views = -1,
        uploadedText = item.publishedText, uploadedEpochMs = item.publishedMs, source = item.source.name, note = note,
    )

    fun label(source: String?): String? = SourceId.of(source)?.label

    /**
     * "Our videos" as rows, newest first: the family's own videos this profile may see (a kid: what the
     * kids rules show, the home server deciding). Empty when there are none (no home server, no BipPic).
     * Blocking: call off the main thread.
     */
    fun ourVideos(limit: Int = 60): List<VideoItem> = runCatching {
        val all = ours?.all().orEmpty().take(limit)
        if (all.isEmpty()) return emptyList()
        if (app.bipplay.data.Profiles.isKid) {
            app.bipplay.data.KidsSearch.judge(null, all, "browse").verdicts.filter { it.second.shown }.map { toVideo(it.first) }
        } else all.map { toVideo(it) }
    }.getOrDefault(emptyList())

    /** True for an "Our videos" item page (the family's own video on the home server). */
    fun isOurs(url: String): Boolean = ours?.owns(url) == true
}

/**
 * The podcast feeds added on this device (any HTTPS RSS feed, or a suggested one), and the saved
 * copy of each feed for conditional GET. Episodes are never changed or re-hosted.
 */
object PodcastFeeds {
    private const val PREFS = "podcasts"
    private lateinit var appContext: Context
    private val _list = MutableStateFlow<List<String>>(emptyList())
    val list: StateFlow<List<String>> = _list

    fun init(context: Context) {
        appContext = context.applicationContext
        _list.value = runCatching {
            val a = JSONArray(prefs().getString("feeds", "[]"))
            (0 until a.length()).map { a.getString(it) }
        }.getOrDefault(emptyList())
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun urls(): List<String> = _list.value

    /** Adds a feed (HTTPS only; http:// is tried as https://). Returns the URL kept, or null. */
    fun add(raw: String): String? {
        val url = SourceText.https(raw.trim()) ?: return null
        if (_list.value.any { PodcastSuggestions.key(it) == PodcastSuggestions.key(url) }) return url
        _list.value = _list.value + url
        save()
        return url
    }

    fun remove(url: String) {
        _list.value = _list.value.filterNot { it == url }
        save()
        file(url).delete()
    }

    private fun save() = prefs().edit().putString("feeds", JSONArray(_list.value).toString()).apply()

    private fun file(url: String): File {
        val h = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        return File(File(appContext.cacheDir, "podcasts").apply { mkdirs() }, "$h.json")
    }

    fun cached(url: String): Triple<String?, String?, String>? = runCatching {
        val o = JSONObject(file(url).readText())
        Triple(o.optString("etag").ifBlank { null }, o.optString("lastModified").ifBlank { null }, o.getString("body"))
    }.getOrNull()

    fun keep(url: String, copy: Triple<String?, String?, String>) {
        runCatching {
            file(url).writeText(JSONObject().put("etag", copy.first ?: "").put("lastModified", copy.second ?: "")
                .put("body", copy.third).toString())
        }
    }
}
