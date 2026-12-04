package app.bipplay.data

import app.bipplay.engine.BipPlayEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.feed.FeedInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** A video row as the UI shows it. */
data class VideoItem(
    val url: String,
    val title: String,
    val uploader: String,
    val uploaderUrl: String?,
    val thumbnail: String?,
    val durationSec: Long,
    val views: Long,
    val uploadedText: String?,
    val uploadedEpochMs: Long?,
    /** Kids: the home server held it back (a reason to doubt it); a parent can allow it. */
    val held: Boolean = false,
    /** Not from YouTube: the [app.bipplay.sources.SourceId] name (shown as a label). */
    val source: String? = null,
    /** Older kids: a small note on a borderline result ("May include: fight"). */
    val note: String? = null,
)

/** YouTube Shorts: a /shorts/ link, or a clip of 60 seconds or less. */
val VideoItem.isShort: Boolean
    // The family's own clips ("Our videos") are often short: never treated as Shorts.
    get() = source != "OURS" && ("/shorts/" in url || durationSec in 1..60)

/** Applies the "Hide Shorts" setting. */
fun List<VideoItem>.withoutShortsIfHidden(): List<VideoItem> =
    if (Settings.hideShorts) filterNot { it.isShort } else this

/** A channel row as the UI shows it. */
data class ChannelItem(
    val url: String,
    val name: String,
    val avatar: String?,
    val subscribers: Long,
)

sealed interface ResultItem {
    data class Video(val item: VideoItem) : ResultItem
    data class Channel(val item: ChannelItem) : ResultItem
    data class Playlist(val item: PlaylistItem) : ResultItem
}

/** A playlist row as the UI shows it. */
data class PlaylistItem(
    val url: String,
    val name: String,
    val uploader: String,
    val thumbnail: String?,
    val count: Long,
)

data class PlaylistDetails(
    val url: String,
    val name: String,
    val uploader: String,
    val videos: List<VideoItem>,
)

data class ResultPage(val items: List<ResultItem>, val nextPage: Page?)

data class ChannelDetails(
    val url: String,
    val name: String,
    val avatar: String?,
    val banner: String?,
    val subscribers: Long,
    val description: String?,
    val videos: List<VideoItem>,
)

/**
 * Lists and search, with fallbacks across the three engines, through the engine router
 * ([EngineStats.lists]): each list keeps its natural engine order (e.g. NewPipe first for search,
 * it can page), an engine resting after repeated failures is asked last, one engine at a time.
 */
object YouTube {
    private val service get() = ServiceList.YouTube

    private fun on(engine: Engine) = EngineStats.enabled(engine)

    /** One way to get a list from one engine. */
    private class Way<T>(val engine: Engine, val enabled: Boolean, val block: () -> T)

    private infix fun <T> Engine.via(block: () -> T) = Way(this, on(this), block)
    private fun <T> Way<T>.onlyIf(condition: Boolean) = Way(engine, enabled && condition, block)

    /** The first engine that answers (resting engines last); rethrows the first error if all fail. */
    private fun <T> firstOf(vararg ways: Way<T>): T {
        val usable = ways.filter { it.enabled }
        if (usable.isEmpty()) throw java.io.IOException("No engine available (Settings → Video engines)")
        val byEngine = usable.associateBy { it.engine }
        return EngineStats.lists.firstBlocking(usable.map { it.engine }, EngineStats::verdictOf) { e ->
            byEngine.getValue(e).block()
        }
    }

    suspend fun search(query: String): ResultPage = withContext(Dispatchers.IO) {
        if (Profiles.isKid && Settings.serverConfigured) {
            // Kids search through the home server: kids content only, refused searches tell a parent.
            try {
                return@withContext ResultPage(ServerClient.search(query), null)
            } catch (refused: ServerClient.ServerException) {
                throw refused                           // e.g. "Let's search for something else!"
            } catch (_: java.io.IOException) {
                // Server away: the phone's engines, with the phone's kids rules (below).
            }
        }
        val q = KidsGuard.awayQuery(query)
        val page = firstOf(
            Engine.NEWPIPE via {
                val handler = service.searchQHFactory.fromQuery(q)
                val info = SearchInfo.getInfo(service, handler)
                ResultPage(info.relatedItems.mapNotNull { it.toResult() }, info.nextPage)
            },
            Engine.BIPPLAY via { ResultPage(BipPlayEngine.search(q).ifEmpty { throw java.io.IOException("no results") }, null) },
            Engine.SERVER via { ResultPage(ServerClient.search(query), null) },
        )
        page.copy(items = KidsGuard.results(page.items, query)) // kids: their channels, and videos that pass the phone's rules
    }

    /** More results; only the NewPipe engine supports paging. */
    suspend fun searchMore(query: String, page: Page): ResultPage = withContext(Dispatchers.IO) {
        val handler = service.searchQHFactory.fromQuery(KidsGuard.awayQuery(query))
        val more = SearchInfo.getMoreItems(service, handler, page)
        ResultPage(KidsGuard.results(more.items.mapNotNull { it.toResult() }, query), more.nextPage)
    }

    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        // Kids: no YouTube autocomplete (the home server suggests from their own channels).
        if (!on(Engine.NEWPIPE) || Profiles.isKid) return@withContext emptyList()
        runCatching { service.suggestionExtractor.suggestionList(query) }.getOrDefault(emptyList())
    }

    suspend fun channel(url: String): ChannelDetails = withContext(Dispatchers.IO) {
        if (Profiles.isKid && !KidsGuard.channelAllowed(url)) {
            throw KidsGuard.NotForKids("This channel isn't on your list. Ask a parent to add it.")
        }
        firstOf(
            Engine.NEWPIPE via { newPipeChannel(url) },
            Engine.SERVER via {
                val l = ServerClient.listing(url)
                ChannelDetails(l.url, l.title, l.thumbnail, null, l.subscribers, null, l.videos)
            },
            Engine.BIPPLAY via {
                val videos = BipPlayEngine.channelFeed(url)
                ChannelDetails(url, videos.firstOrNull()?.uploader ?: "", null, null, -1, null, videos)
            },
        )
    }

    private fun newPipeChannel(url: String): ChannelDetails {
        val info = ChannelInfo.getInfo(service, url)
        val videosTab = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
        val videos = if (videosTab != null) {
            runCatching {
                ChannelTabInfo.getInfo(service, videosTab).relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .map { it.toVideo() }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return ChannelDetails(
            url = info.url,
            name = info.name,
            avatar = info.avatars.best(),
            banner = info.banners.best(),
            subscribers = info.subscriberCount,
            description = info.description,
            videos = videos,
        )
    }

    /** A playlist with up to [maxItems] videos. */
    suspend fun playlist(url: String, maxItems: Int = 500): PlaylistDetails = withContext(Dispatchers.IO) {
        firstOf(
            Engine.NEWPIPE via {
                val info = PlaylistInfo.getInfo(service, url)
                val videos = info.relatedItems.map { it.toVideo() }.toMutableList()
                var next = info.nextPage
                while (next != null && videos.size < maxItems) {
                    val page = PlaylistInfo.getMoreItems(service, url, next)
                    videos += page.items.map { it.toVideo() }
                    next = page.nextPage
                }
                PlaylistDetails(info.url, info.name, info.uploaderName ?: "", videos)
            },
            Engine.SERVER via {
                val l = ServerClient.listing(url)
                PlaylistDetails(l.url, l.title, l.uploader, l.videos)
            },
        ).let { it.copy(videos = KidsGuard.videos(it.videos)) }
    }

    /** Latest videos of one channel: RSS (BipPlay engine) → NewPipe → home server. */
    private fun channelLatest(url: String): List<VideoItem> = firstOf(
        (Engine.BIPPLAY via { BipPlayEngine.channelFeed(url) }).onlyIf("/channel/" in url),
        Engine.NEWPIPE via { FeedInfo.getInfo(service, url).relatedItems.map { it.toVideo() } },
        Engine.SERVER via { ServerClient.listing(url).videos.take(15) },
    )

    /** The subscription feed, newest first. */
    suspend fun feed(channelUrls: List<String>): List<VideoItem> = coroutineScope {
        val limit = Semaphore(4) // polite: a few channels at a time, not all at once
        // Kids: only the channels they may watch.
        channelUrls.filter(KidsGuard::channelAllowed).map { url ->
            async(Dispatchers.IO) {
                limit.withPermit { runCatching { channelLatest(url) }.getOrDefault(emptyList()) }
            }
        }.awaitAll()
            .flatten()
            .distinctBy { it.url }
            .sortedByDescending { it.uploadedEpochMs ?: 0L }
    }

    // ---- mapping helpers ----

    private fun InfoItem.toResult(): ResultItem? = when (this) {
        is StreamInfoItem -> ResultItem.Video(toVideo())
        is ChannelInfoItem -> ResultItem.Channel(
            ChannelItem(url, name, thumbnails.best(), subscriberCount),
        )
        is PlaylistInfoItem -> ResultItem.Playlist(
            PlaylistItem(url, name, uploaderName ?: "", thumbnails.best(), streamCount),
        )
        else -> null
    }

    fun StreamInfoItem.toVideo() = VideoItem(
        url = url,
        title = name,
        uploader = uploaderName ?: "",
        uploaderUrl = uploaderUrl,
        thumbnail = thumbnails.best(),
        durationSec = duration,
        views = viewCount,
        uploadedText = textualUploadDate,
        uploadedEpochMs = runCatching { uploadDate?.instant?.toEpochMilli() }.getOrNull(),
    )

    fun List<Image>.best(): String? = maxByOrNull { it.height }?.url ?: firstOrNull()?.url
}
