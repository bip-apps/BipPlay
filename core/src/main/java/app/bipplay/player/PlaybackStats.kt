package app.bipplay.player

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Playback quality telemetry.
 *
 * One `summary` line per played item is always logged (also in release builds) so phone
 * logs can show which engine / source type / quality / decoder stalls. Per-request HTTP
 * timings stay debug-only because they are noisy.
 *
 * Never records video URL, server token or other sensitive request details.
 */
@UnstableApi
object PlaybackStats {
    private const val TAG = "PlaybackStats"
    @Volatile private var verbose = false

    /** How [YtMediaSourceFactory] built the source for each media id. */
    private val sources = ConcurrentHashMap<String, String>()
    private val engines = ConcurrentHashMap<String, String>()

    /** Called by the media source factory: engine + source type, e.g. `engine=BIPPLAY type=adaptive-dash`. */
    fun noteSource(mediaId: String, engine: Any, type: String, detail: String = "") {
        val text = "engine=$engine type=$type" + if (detail.isNotEmpty()) " $detail" else ""
        if (sources.size > 200) { sources.clear(); engines.clear() }
        sources[mediaId] = text
        engines[mediaId] = engine.toString()
        Log.i(TAG, "source $text")
    }

    /** Debug telemetry: never include complete URLs, request headers, or tokens. */
    fun httpRequest(code: Int, millis: Long, requestedBytes: Long) {
        if (verbose) Log.d(TAG, "http-open code=$code time-to-headers-ms=$millis requested-bytes=$requestedBytes")
    }

    fun httpRead(millis: Long, bytes: Long) {
        if (verbose) Log.d(TAG, "http-chunk elapsed-ms=$millis bytes=$bytes")
    }

    /** Per-item counters, reset when the current item changes. */
    private class Session(val mediaId: String) {
        val created = SystemClock.elapsedRealtime()
        var firstFrameMs = -1L
        var rebuffers = 0
        var rebufferMs = 0L
        var seeks = 0
        var seekWaitMs = 0L
        var dropped = 0
        var height = 0
        var codec = ""
        var videoBitrate = 0
        var decoder = ""
        var formatSwitches = 0
        var loadErrors = 0
        var fatal = ""
        var playingSince = 0L
        var playedMs = 0L
        var lastBps = 0L
        var bpsSum = 0L
        var bpsCount = 0
    }

    fun attach(player: ExoPlayer, context: Context) {
        verbose = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        var session: Session? = null
        var bufferingSince = 0L
        var seekingSince = 0L
        var seeking = false
        var everReady = false

        fun finish(reason: String) {
            val s = session ?: return
            session = null
            // Item replaced before it ever loaded (e.g. setMediaItem right after start): no data.
            if (s.firstFrameMs < 0 && s.playedMs == 0L && s.playingSince == 0L &&
                s.loadErrors == 0 && s.fatal.isEmpty()) return
            val now = SystemClock.elapsedRealtime()
            if (s.playingSince > 0L) { s.playedMs += now - s.playingSince; s.playingSince = 0L }
            if (bufferingSince > 0L && !seeking && everReady) {
                s.rebufferMs += now - bufferingSince
            }
            val avgBps = if (s.bpsCount > 0) s.bpsSum / s.bpsCount else 0L
            val source = sources[s.mediaId] ?: "engine=? type=?"
            engines[s.mediaId]?.let {
                app.bipplay.data.EngineReports.session(it, s.playedMs, s.rebuffers, s.rebufferMs, s.firstFrameMs)
            }
            // Stall ratio = time spent rebuffering per minute of actual playback.
            val perMin = if (s.playedMs > 0) s.rebufferMs * 60_000L / s.playedMs else 0L
            Log.i(TAG, "summary $source height=${s.height} codec=${s.codec.ifEmpty { "-" }} " +
                "video-bps=${s.videoBitrate} decoder=${s.decoder.ifEmpty { "-" }} " +
                "first-frame-ms=${s.firstFrameMs} played-ms=${s.playedMs} rebuffers=${s.rebuffers} " +
                "rebuffer-ms=${s.rebufferMs} rebuffer-ms-per-min=$perMin seeks=${s.seeks} " +
                "seek-wait-ms=${s.seekWaitMs} dropped=${s.dropped} switches=${s.formatSwitches} " +
                "load-errors=${s.loadErrors} est-bps-avg=$avgBps fatal=${s.fatal.ifEmpty { "-" }} end=$reason")
        }

        fun begin(item: MediaItem?) {
            finish("next-item")
            bufferingSince = 0L
            seekingSince = 0L
            seeking = false
            everReady = false
            session = item?.let { Session(it.mediaId) }
        }

        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, item: MediaItem?, reason: Int) {
                begin(item)
                Log.d(TAG, "item-start reason=$reason")
            }

            override fun onTimelineChanged(eventTime: AnalyticsListener.EventTime, reason: Int) {
                // The same URL replayed after a resolve-refresh keeps its session.
                val id = player.currentMediaItem?.mediaId
                if (session == null && id != null) begin(player.currentMediaItem)
            }

            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                val s = session ?: return
                if (s.firstFrameMs < 0) {
                    s.firstFrameMs = SystemClock.elapsedRealtime() - s.created
                    Log.d(TAG, "first-frame-ms=${s.firstFrameMs}")
                }
            }

            override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
                val s = session ?: return
                val now = SystemClock.elapsedRealtime()
                if (isPlaying) s.playingSince = now
                else if (s.playingSince > 0L) { s.playedMs += now - s.playingSince; s.playingSince = 0L }
            }

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                val now = SystemClock.elapsedRealtime()
                val s = session
                when (state) {
                    Player.STATE_BUFFERING -> {
                        bufferingSince = now
                        // A stall = buffering after playback was ready, not caused by a seek.
                        if (everReady && !seeking && s != null) s.rebuffers++
                        Log.d(TAG, "buffer-start pos-ms=${player.currentPosition} seek=$seeking")
                    }
                    Player.STATE_READY -> {
                        if (bufferingSince > 0L) {
                            val waited = now - bufferingSince
                            Log.d(TAG, "buffer-end duration-ms=$waited")
                            if (s != null) {
                                if (seeking) s.seekWaitMs += waited
                                else if (everReady) s.rebufferMs += waited
                            }
                        }
                        if (seekingSince > 0L) Log.d(TAG, "seek-ready-ms=${now - seekingSince}")
                        bufferingSince = 0L
                        seekingSince = 0L
                        seeking = false
                        everReady = true
                    }
                    Player.STATE_ENDED -> finish("ended")
                }
            }

            override fun onSeekStarted(eventTime: AnalyticsListener.EventTime) {
                seekingSince = SystemClock.elapsedRealtime()
                seeking = true
                session?.let { it.seeks++ }
                Log.d(TAG, "seek-start")
            }

            override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
                session?.let { it.lastBps = bitrateEstimate; it.bpsSum += bitrateEstimate; it.bpsCount++ }
                if (verbose) Log.d(TAG, "estimated-bps=$bitrateEstimate bytes=$totalBytesLoaded load-ms=$totalLoadTimeMs")
            }

            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                session?.let { it.dropped += droppedFrames }
                Log.d(TAG, "dropped-frames=$droppedFrames elapsed-ms=$elapsedMs")
            }

            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                session?.decoder = decoderName
                Log.d(TAG, "video-decoder=$decoderName init-ms=$initializationDurationMs")
            }

            override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                session?.let {
                    if (it.height > 0 && it.height != format.height) it.formatSwitches++
                    it.height = format.height
                    it.codec = format.codecs ?: format.sampleMimeType ?: ""
                    it.videoBitrate = format.bitrate
                }
                Log.d(TAG, "video-codec=${format.codecs} size=${format.width}x${format.height} bps=${format.bitrate}")
            }

            override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) {
                Log.d(TAG, "video-size=${videoSize.width}x${videoSize.height}")
            }

            override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
                session?.let { it.loadErrors++ }
                Log.w(TAG, "load-error type=${mediaLoadData.dataType} track=${mediaLoadData.trackType} " +
                    "error=${error.javaClass.simpleName}: ${error.message?.take(80)}")
            }

            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                session?.fatal = error.errorCodeName
                Log.w(TAG, "player-error ${error.errorCodeName}")
            }

            override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) = finish("released")
        })
    }
}
