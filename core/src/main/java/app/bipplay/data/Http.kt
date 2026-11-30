package app.bipplay.data

import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** How a media request is made. */
enum class RequestStyle {
    /** NewPipe-style: POST + `range=`/`rn=` URL parameters (what YouTube's own apps do). */
    YOUTUBE_POST,

    /** Plain GET + Range header with the headers yt-dlp asked for (backup engine links). */
    RANGE_HEADER,
}

/** How to fetch a media URL produced by the BipPlay engine or the home server. */
data class StreamHints(
    val headers: Map<String, String>,
    val contentLength: Long,
    val style: RequestStyle = RequestStyle.RANGE_HEADER,
)

/**
 * Shared HTTP client plus the request tricks YouTube's video servers expect.
 * TLS only: the client refuses plain-text HTTP connections.
 */
object Http {
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
    private const val YOUTUBE_BASE_URL = "https://www.youtube.com"
    private val POST_BODY = byteArrayOf(0x78, 0)

    // Every client that talks to the home server is built from this one (newBuilder), so they all
    // enforce a pinned certificate when the server is a "Home Wi-Fi only" one ([CertPin]).
    // Hosts without a pin (YouTube, everything else) keep the normal system checks.
    val client: OkHttpClient = CertPin.secure(OkHttpClient.Builder(), Settings::pinFor)
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Request hints for BipPlay-engine / server URLs, keyed by the exact stream URL. */
    private val hints = ConcurrentHashMap<String, StreamHints>()

    fun registerHints(url: String, hint: StreamHints) {
        if (hints.size > 500) hints.clear()
        hints[url] = hint
    }

    fun hintsFor(url: String): StreamHints? = hints[url]

    fun isVideoPlaybackUrl(url: String): Boolean =
        runCatching { java.net.URI(url).path?.startsWith("/videoplayback") == true }
            .getOrDefault(false)

    /** Total size of a stream if known (from hints or YouTube's `clen` parameter), else -1. */
    fun knownLength(url: String): Long =
        hints[url]?.contentLength?.takeIf { it > 0 }
            ?: Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
            ?: -1L

    private fun userAgentFor(url: String): String =
        if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
            YoutubeParsingHelper.getVisionOsUserAgent(null)
        } else {
            DESKTOP_USER_AGENT
        }

    /**
     * Opens [length] bytes starting at [position] (length < 0 = to the end).
     * Caller must close the response.
     */
    fun openStream(url: String, position: Long, length: Long, requestNumber: Int? = null): Response {
        val hint = hints[url]
        val style = hint?.style
            ?: if (isVideoPlaybackUrl(url)) RequestStyle.YOUTUBE_POST else RequestStyle.RANGE_HEADER
        val ranged = !(position == 0L && length < 0)
        val rangeValue = "$position-" + (if (length >= 0) "${position + length - 1}" else "")

        val builder = Request.Builder()
        var finalUrl = url
        when (style) {
            RequestStyle.YOUTUBE_POST -> {
                if (requestNumber != null && !finalUrl.contains("&rn=")) finalUrl += "&rn=$requestNumber"
                if (ranged) finalUrl += "&range=$rangeValue"
                builder.post(POST_BODY.toRequestBody(null))
                builder.header("User-Agent", hint?.headers?.get("User-Agent") ?: userAgentFor(finalUrl))
                if (YoutubeParsingHelper.isWebStreamingUrl(finalUrl)) {
                    builder.header("Origin", YOUTUBE_BASE_URL)
                    builder.header("Referer", YOUTUBE_BASE_URL)
                }
            }
            RequestStyle.RANGE_HEADER -> {
                builder.get()
                if (ranged) builder.header("Range", "bytes=$rangeValue")
                builder.header("User-Agent", DESKTOP_USER_AGENT)
                hint?.headers?.forEach { (k, v) -> builder.header(k, v) }
            }
        }
        builder.header("Accept-Encoding", "identity")
        builder.url(finalUrl)
        // Home copies (instant play) go through the server's client (home Wi-Fi address for TVs).
        val http = if (ServerClient.isServerUrl(finalUrl)) ServerClient.mediaClient else client
        return http.newCall(builder.build()).execute()
    }
}
