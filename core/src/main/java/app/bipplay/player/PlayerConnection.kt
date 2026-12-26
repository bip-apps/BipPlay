package app.bipplay.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import app.bipplay.data.Settings
import app.bipplay.data.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the UI needs to know about playback. */
data class QueuedItem(
    val url: String,
    val title: String,
    val uploader: String,
    val artwork: String?,
    val current: Boolean,
)

/** What the playback queue contains. The queue belongs to Media3, not the navigation screen. */
data class NowPlaying(
    val url: String,
    val title: String,
    val uploader: String,
    val artwork: String?,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val error: String?,
)

/** UI-side connection to [PlaybackService] through a MediaController. */
object PlayerConnection {
    private var future: ListenableFuture<MediaController>? = null

    private val _controller = MutableStateFlow<MediaController?>(null)
    val controller: StateFlow<MediaController?> = _controller

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying
    /** The real play queue, published by [PlaybackService] (not the controller's timeline). */
    val queue: StateFlow<List<QueuedItem>> = PlayQueue.items
    private var appContext: Context? = null

    private var appInForeground = true

    /** A play request sent to the service that hasn't started yet (resolving takes a moment). */
    private var pendingUrl: String? = null
        set(value) {
            field = value
            pendingSince = System.currentTimeMillis()
        }
    private var pendingSince = 0L
    private val hasFreshPending get() = System.currentTimeMillis() - pendingSince < 30_000

    fun connect(context: Context) {
        if (future != null) return
        val appContext = context.applicationContext
        this.appContext = appContext
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val f = MediaController.Builder(appContext, token).buildAsync()
        future = f
        f.addListener({
            val c = runCatching { f.get() }.getOrNull() ?: run { future = null; return@addListener }
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = publish(player)
            })
            _controller.value = c
            c.setPlaybackSpeed(Settings.playbackSpeed)
            applyVideoTrackState()
            publish(c)
        }, ContextCompat.getMainExecutor(appContext))
    }

    private fun publish(player: Player) {
        val item = player.currentMediaItem
        if (item != null && item.mediaId == pendingUrl) pendingUrl = null
        if (_sleep.value?.endOfVideo == true && player.playbackState == Player.STATE_ENDED) _sleep.value = null
        _nowPlaying.value = if (item == null) null else NowPlaying(
            url = item.mediaId,
            title = item.mediaMetadata.title?.toString() ?: "",
            uploader = item.mediaMetadata.artist?.toString() ?: "",
            artwork = item.mediaMetadata.artworkUri?.toString(),
            isPlaying = player.isPlaying,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            error = player.playerError?.let { it.cause?.message ?: it.errorCodeName },
        )
    }

    fun play(url: String, title: String, uploader: String, artwork: String?) {
        val c = _controller.value ?: return
        if ((c.currentMediaItem?.mediaId == url || (pendingUrl == url && hasFreshPending)) && c.playerError == null) {
            c.play()
            return
        }
        pendingUrl = url
        c.setMediaItem(item(url, title, uploader, artwork))
        c.prepare()
        c.play()
    }

    /** Plays a list (playlist / channel videos) starting at [startIndex]; next/previous follow the list. */
    fun playAll(videos: List<VideoItem>, startIndex: Int = 0) {
        val c = _controller.value ?: return
        if (videos.isEmpty()) return
        pendingUrl = videos.getOrNull(startIndex)?.url
        c.setMediaItems(videos.map { item(it.url, it.title, it.uploader, it.thumbnail) }, startIndex, C.TIME_UNSET)
        c.prepare()
        c.play()
    }

    /** Adds a video to the end of the play queue. */
    fun enqueue(video: VideoItem) {
        val c = _controller.value ?: return
        if (c.currentMediaItem == null) {
            play(video.url, video.title, video.uploader, video.thumbnail)
        } else {
            val fromCurrent = queue.value.dropWhile { !it.current }
            when {
                fromCurrent.firstOrNull()?.url == video.url -> toast("Already playing")
                fromCurrent.drop(1).any { it.url == video.url } -> toast("Already in the queue")
                else -> {
                    c.addMediaItem(item(video.url, video.title, video.uploader, video.thumbnail))
                    toast("Added to queue")
                }
            }
        }
    }

    private fun toast(text: String) {
        appContext?.let { android.widget.Toast.makeText(it, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    /** True when the queue has a video after the current one. */
    fun hasNext(): Boolean = PlayQueue.upcoming > 0

    private fun item(url: String, title: String, uploader: String, artwork: String?) =
        MediaItem.Builder()
            .setMediaId(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(uploader)
                    .setArtworkUri(artwork?.let(Uri::parse))
                    .build(),
            )
            .build()

    fun playAt(index: Int) = PlayQueue.controls?.playAt(index)
    fun removeFromQueue(index: Int) = PlayQueue.controls?.remove(index)
    fun moveInQueue(from: Int, to: Int) = PlayQueue.controls?.move(from, to)
    fun clearUpcoming() = PlayQueue.controls?.clearUpcoming()

    fun playNext(video: VideoItem) {
        val c = _controller.value ?: return
        val controls = PlayQueue.controls
        if (c.currentMediaItem == null || controls == null) {
            play(video.url, video.title, video.uploader, video.thumbnail)
        } else {
            controls.playNext(item(video.url, video.title, video.uploader, video.thumbnail))
            toast("Plays next")
        }
    }

    /** Plays the next video in the play queue (the controller only sees the current one). */
    fun next() {
        val controls = PlayQueue.controls
        if (controls == null || !controls.next()) toast("Queue is empty")
    }

    fun previous() {
        PlayQueue.controls?.previous() ?: _controller.value?.seekToPrevious()
    }

    /** Rebuilds the current item (e.g. after changing the max quality), keeping the position. */
    fun updateQualityCap(height: Int) {
        Settings.maxHeight = height
        val c = _controller.value ?: return
        // Auto = no cap; apply live to DASH tracks without reloading the media item.
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, if (height <= 0) Int.MAX_VALUE else height)
            .build()
    }

    fun reloadCurrent() {
        val c = _controller.value ?: return
        val item = c.currentMediaItem ?: return
        val position = c.currentPosition
        val wasPlaying = c.playWhenReady
        c.setMediaItem(item, position)
        c.prepare()
        c.playWhenReady = wasPlaying
    }

    // ------------------------------------------------------------ speed + sleep timer

    private val _speed = MutableStateFlow(Settings.playbackSpeed)
    val speed: StateFlow<Float> = _speed

    fun setSpeed(value: Float) {
        Settings.playbackSpeed = value
        _speed.value = value
        _controller.value?.setPlaybackSpeed(value)
    }

    /** Sleep timer: [endsAtMs] wall-clock deadline, or [endOfVideo]. */
    data class SleepTimer(val endsAtMs: Long = 0L, val endOfVideo: Boolean = false)

    private val _sleep = MutableStateFlow<SleepTimer?>(null)
    val sleepTimer: StateFlow<SleepTimer?> = _sleep
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val sleepNow = Runnable {
        _controller.value?.pause()
        _sleep.value = null
        toast("Sleep timer: paused")
    }

    /** minutes > 0: pause after that many minutes; 0: at the end of this video; null: cancel. */
    fun setSleepTimer(minutes: Int?) {
        handler.removeCallbacks(sleepNow)
        PlayQueue.controls?.stopAfterCurrent(false)
        _sleep.value = when {
            minutes == null -> null
            minutes == 0 -> {
                PlayQueue.controls?.stopAfterCurrent(true)
                SleepTimer(endOfVideo = true)
            }
            else -> {
                handler.postDelayed(sleepNow, minutes * 60_000L)
                SleepTimer(endsAtMs = System.currentTimeMillis() + minutes * 60_000L)
            }
        }
    }

    fun togglePlay() {
        val c = _controller.value ?: return
        if (c.playbackState == Player.STATE_ENDED) {
            c.seekTo(0)
            c.play()
        } else if (c.playWhenReady) c.pause() else c.play()
    }

    fun stop() {
        val c = _controller.value ?: return
        c.stop()
        c.clearMediaItems()
    }

    /** Called by MainActivity when it goes to the background / comes back. */
    fun onAppForegroundChanged(foreground: Boolean) {
        appInForeground = foreground
        applyVideoTrackState()
    }

    fun setAudioOnly(enabled: Boolean) {
        Settings.audioOnly = enabled
        applyVideoTrackState()
    }

    /**
     * Video is turned off while the app is in the background or in audio-only mode, so
     * only the audio stream is downloaded (saves data and battery).
     */
    private fun applyVideoTrackState() {
        val c = _controller.value ?: return
        val disableVideo = !appInForeground || Settings.audioOnly
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disableVideo)
            .setMaxVideoSize(Int.MAX_VALUE, if (Settings.maxHeight <= 0) Int.MAX_VALUE else Settings.maxHeight)
            .build()
    }
}
