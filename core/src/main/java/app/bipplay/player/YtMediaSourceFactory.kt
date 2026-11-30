package app.bipplay.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.bipplay.data.AStream
import app.bipplay.data.Engine
import app.bipplay.data.Http
import app.bipplay.data.Resolved
import app.bipplay.data.Resolver
import app.bipplay.data.Settings
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.ByteArrayInputStream

/**
 * Turns a MediaItem (whose mediaId is a YouTube watch URL already resolved by
 * [PlaybackService]) into something ExoPlayer can play: the best video-only stream
 * merged with the best audio stream.
 */
@UnstableApi
class YtMediaSourceFactory : MediaSource.Factory {

    private val ytFactory = YtDataSource.Factory()
    private val httpFactory = DefaultHttpDataSource.Factory().setUserAgent(Http.DESKTOP_USER_AGENT)
    private var drmProvider: DrmSessionManagerProvider? = null
    private var errorPolicy: LoadErrorHandlingPolicy? = DefaultLoadErrorHandlingPolicy(6)

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory {
        drmProvider = provider
        return this
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory {
        errorPolicy = policy
        return this
    }

    override fun getSupportedTypes(): IntArray =
        intArrayOf(C.CONTENT_TYPE_DASH, C.CONTENT_TYPE_HLS, C.CONTENT_TYPE_OTHER)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val r = Resolver.cached(mediaItem.mediaId)
            ?: throw IllegalStateException("Stream was not resolved: ${mediaItem.mediaId}")

        if (r.isLive || r.streams.isEmpty()) return liveSource(r, mediaItem)
        DashManifestBuilder.build(r, Settings.maxHeight)?.let { mpd ->
            try {
                val parsed = DashManifestParser().parse(
                    Uri.parse(r.url), ByteArrayInputStream(mpd.toByteArray(Charsets.UTF_8))
                )
                PlaybackStats.noteSource(mediaItem.mediaId, r.engine, "adaptive-dash",
                    "cap=${Settings.maxHeight} tracks=${r.streams.size}")
                return dashFactory(ytFactory).createMediaSource(parsed, mediaItem)
            } catch (e: Exception) {
                Log.w(TAG, "Adaptive MPD failed; preserving single-stream fallback", e)
            }
        }

        val maxHeight = Settings.maxHeight
        val audio = StreamPicker.bestAudio(r)?.let { build(it, r, mediaItem) }
        val video = StreamPicker.bestVideoOnly(r, maxHeight)?.let { build(it, r, mediaItem) }

        val pickedVideo = StreamPicker.bestVideoOnly(r, maxHeight)
        return when {
            video != null && audio != null -> {
                PlaybackStats.noteSource(mediaItem.mediaId, r.engine, "merged-" + lastKind,
                    "cap=$maxHeight picked=${pickedVideo?.height}p/${pickedVideo?.codec}")
                MergingMediaSource(true, video, audio)
            }
            else -> {
                val muxed = StreamPicker.bestMuxed(r, maxHeight)
                when {
                    muxed != null -> build(muxed, r, mediaItem).also {
                        PlaybackStats.noteSource(mediaItem.mediaId, r.engine, "muxed-" + lastKind,
                            "cap=$maxHeight picked=${muxed.height}p")
                    }
                    audio != null -> audio.also {
                        PlaybackStats.noteSource(mediaItem.mediaId, r.engine, "audio-only-" + lastKind)
                    }
                    else -> throw IllegalStateException("No playable stream found")
                }
            }
        }
    }

    /** Delivery used by the most recent [build] call, for [PlaybackStats]. */
    private var lastKind = "progressive"

    private fun build(stream: AStream, r: Resolved, mediaItem: MediaItem): MediaSource {
        lastKind = "progressive"
        if (stream.engine != Engine.NEWPIPE) {
            stream.registerHints()
            return progressive(stream.url, mediaItem)
        }
        val np = stream.newPipe
        val itag = np?.itagItem
        if (np != null && itag != null) {
            try {
                val manifest = when (np.deliveryMethod) {
                    DeliveryMethod.PROGRESSIVE_HTTP ->
                        YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(np.content, itag, r.durationSec)
                    DeliveryMethod.DASH ->
                        YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(np.content, itag, r.durationSec)
                    else -> null
                }
                if (manifest != null) {
                    val parsed = DashManifestParser().parse(
                        Uri.parse(np.content),
                        ByteArrayInputStream(manifest.toByteArray(Charsets.UTF_8)),
                    )
                    lastKind = if (np.deliveryMethod == DeliveryMethod.DASH) "otf" else "single-dash"
                    return dashFactory(ytFactory).createMediaSource(parsed, mediaItem)
                }
            } catch (e: Exception) {
                Log.w(TAG, "DASH manifest generation failed, using progressive", e)
            }
        }
        return progressive(stream.url, mediaItem)
    }

    private fun progressive(url: String, mediaItem: MediaItem): MediaSource {
        // A copy on this phone (Take it with you) is read straight from the file.
        val source: DataSource.Factory = if (url.startsWith("file:")) androidx.media3.datasource.FileDataSource.Factory() else ytFactory
        val factory = ProgressiveMediaSource.Factory(source)
        errorPolicy?.let { factory.setLoadErrorHandlingPolicy(it) }
        return factory.createMediaSource(mediaItem.buildUpon().setUri(url).build())
    }

    private fun liveSource(r: Resolved, mediaItem: MediaItem): MediaSource {
        val hls = r.hlsUrl
        val dash = r.dashUrl
        return when {
            !hls.isNullOrEmpty() -> {
                PlaybackStats.noteSource(mediaItem.mediaId, r.engine, "live-hls")
                val factory = DefaultHttpDataSource.Factory()
                    .setUserAgent(r.hlsHeaders["User-Agent"] ?: Http.DESKTOP_USER_AGENT)
                    .setDefaultRequestProperties(r.hlsHeaders - "User-Agent")
                HlsMediaSource.Factory(factory).createMediaSource(mediaItem.buildUpon().setUri(hls).build())
            }
            !dash.isNullOrEmpty() -> {
                PlaybackStats.noteSource(mediaItem.mediaId, r.engine, "live-dash")
                dashFactory(httpFactory).createMediaSource(mediaItem.buildUpon().setUri(dash).build())
            }
            else -> throw IllegalStateException("No playable stream found")
        }
    }

    private fun dashFactory(source: DataSource.Factory): DashMediaSource.Factory {
        val factory = DashMediaSource.Factory(DefaultDashChunkSource.Factory(source), source)
        errorPolicy?.let { factory.setLoadErrorHandlingPolicy(it) }
        drmProvider?.let { factory.setDrmSessionManagerProvider(it) }
        return factory
    }

    companion object {
        private const val TAG = "YtMediaSourceFactory"
    }
}
