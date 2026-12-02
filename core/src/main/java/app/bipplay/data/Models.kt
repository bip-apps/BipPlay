package app.bipplay.data

import org.schabi.newpipe.extractor.stream.Stream

/** The three independent engines that can find a video's stream links. */
enum class Engine(val label: String) {
    NEWPIPE("NewPipe engine"),
    BIPPLAY("BipPlay engine"),
    SERVER("Home server (yt-dlp)"),
}

enum class StreamKind { AUDIO, VIDEO, MUXED }

/**
 * One playable/downloadable stream, independent of which engine found it.
 * [newPipe] is kept for NewPipe results so the player can build YouTube DASH manifests.
 */
data class AStream(
    val url: String,
    val kind: StreamKind,
    val height: Int = 0,
    val fps: Int = 0,
    val codec: String = "",
    val container: String = "",
    val bitrate: Int = 0,
    val contentLength: Long = -1,
    val headers: Map<String, String> = emptyMap(),
    val isOriginalAudio: Boolean = true,
    val engine: Engine,
    val newPipe: Stream? = null,
    val initRange: LongRange? = null,
    val indexRange: LongRange? = null,
    val mimeType: String = "",
    val width: Int = 0,
) {
    /** How the downloader/player must request this URL (null = NewPipe defaults). */
    val hints: StreamHints?
        get() = when (engine) {
            Engine.NEWPIPE -> null
            Engine.BIPPLAY -> StreamHints(headers, contentLength, RequestStyle.YOUTUBE_POST)
            Engine.SERVER -> StreamHints(headers, contentLength, RequestStyle.RANGE_HEADER)
        }

    /** Registers [hints] so the shared HTTP code fetches this URL correctly. */
    fun registerHints() {
        hints?.let { Http.registerHints(url, it) }
    }

    val isM4a get() = kind == StreamKind.AUDIO && (container == "m4a" || container == "mp4")
    val isAvc get() = codec.lowercase().startsWith("avc")
}

/** Everything the app knows about one video. */
data class Resolved(
    val url: String,
    val title: String,
    val uploader: String,
    val uploaderUrl: String?,
    val uploaderAvatar: String?,
    val uploaderSubscribers: Long,
    val thumbnail: String?,
    val durationSec: Long,
    val views: Long,
    val likes: Long,
    val uploadDate: String?,
    val description: String,
    val isLive: Boolean,
    val hlsUrl: String?,
    val dashUrl: String?,
    /** Headers needed to load [hlsUrl] (e.g. the client's user agent). */
    val hlsHeaders: Map<String, String> = emptyMap(),
    val streams: List<AStream>,
    val related: List<VideoItem>,
    val engine: Engine,
    /** 18 = age-restricted / not family-safe (refused for kids). */
    val ageLimit: Int = 0,
    val fetchedAt: Long = System.currentTimeMillis(),
    /** Plain words for the user when it helps, e.g. "Playing via the backup engine" (engine router). */
    val note: String? = null,
    /**
     * Not from YouTube: the source, author, licence and whether downloads are allowed (shown under
     * the player). Such items are resolved by [app.bipplay.sources.Sources], never by the
     * engines; their streams are plain HTTPS files ([AStream.engine] is only a placeholder there).
     */
    val origin: app.bipplay.sources.Credit? = null,
) {
    val hasPlayableStreams get() = streams.isNotEmpty() || !hlsUrl.isNullOrEmpty() || !dashUrl.isNullOrEmpty()
}
