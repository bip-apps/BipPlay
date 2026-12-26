package app.bipplay.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import app.bipplay.data.Engine
import app.bipplay.data.HistoryStore
import app.bipplay.data.KidsGuard
import app.bipplay.data.KidsCatalog
import app.bipplay.data.Profiles
import app.bipplay.data.RecEvents
import app.bipplay.data.ServerClient
import app.bipplay.data.SyncManager
import app.bipplay.data.Resolved
import app.bipplay.data.Resolver
import app.bipplay.data.Segment
import app.bipplay.data.Settings
import app.bipplay.data.SponsorBlock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the player. As a MediaSessionService, playback keeps going with the screen off or
 * the app closed, with notification and lock-screen controls.
 *
 * It also: keeps a play queue (playlists), resumes where you left off, records history,
 * skips SponsorBlock segments, and recovers from broken stream links (refresh, then
 * the home-server backup engine).
 */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Queue of watch URLs (with whatever metadata the UI knew). Only the current one is resolved.
    // Published to the UI through [PlayQueue] on every change.
    private var queue: List<MediaItem> = emptyList()
        set(value) { field = value; PlayQueue.publish(value, queueIndex) }
    private var queueIndex = 0
        set(value) { field = value; PlayQueue.publish(queue, value) }

    private val retries = mutableMapOf<String, Int>()
    private val failedEngines = mutableMapOf<String, MutableSet<Engine>>()
    private var segments: List<Segment> = emptyList()
    private var segmentsFor: String? = null
    /** Segments already skipped in this video: rewinding into one on purpose plays it. */
    private val skipped = mutableSetOf<Long>()
    private var ticker: Job? = null
    private var stopAfterCurrent = false
    private val recoveryGate = PlaybackRecoveryGate()

    /** Stalls of the current video (elapsed-realtime ms) and the last seek, for [checkStalls]. */
    private val stalls = ArrayDeque<Long>()
    private var lastSeekAt = 0L
    /** Per video: 1 = moved to the lighter 720p home copy, 2 = moved to YouTube's adaptive streams. */
    private val smoothStage = mutableMapOf<String, Int>()
    /** Kids: videos that already earned their learning star. */
    private val starred = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()
        exo = ExoPlayer.Builder(this)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 120_000, 1_500, 6_000).setPrioritizeTimeOverSizeThresholds(true).build())
            .setRenderersFactory(DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(YtMediaSourceFactory())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exo.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        exo.setPlaybackSpeed(Settings.playbackSpeed)
        PlaybackStats.attach(exo, this)

        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = recover(error)

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                recoveryGate.invalidate()
                stalls.clear()
                mediaItem?.let { onNewItem(it) }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) lastSeekAt = android.os.SystemClock.elapsedRealtime()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) startTicker() else {
                    ticker?.cancel()
                    savePosition()
                }
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                // The UI cleared the player (close button): forget the queue too.
                if (exo.mediaItemCount == 0 && queue.isNotEmpty()) {
                    queueIndex = 0
                    queue = emptyList()
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING && exo.playWhenReady) checkStalls()
                if (state == Player.STATE_ENDED) {
                    exo.currentMediaItem?.let { HistoryStore.savePosition(it.mediaId, exo.duration, exo.duration) }
                    when {
                        stopAfterCurrent -> stopAfterCurrent = false
                        queueIndex < queue.lastIndex -> playQueueIndex(queueIndex + 1)
                        Settings.autoplay -> autoplayNext()
                    }
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            // The phone app or the TV app, whichever is installed as this package.
            (packageManager.getLaunchIntentForPackage(packageName)
                ?: packageManager.getLeanbackLaunchIntentForPackage(packageName)
                ?: Intent())
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        PlayQueue.controls = QueueControls()

        session = MediaSession.Builder(this, QueuePlayer(exo))
            .setCallback(QueueCallback())
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!exo.playWhenReady || exo.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        savePosition()
        PlayQueue.controls = null
        PlayQueue.publish(emptyList(), 0)
        session?.release()
        session = null
        exo.release()
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- queue

    /** Exposes next/previous buttons (notification, headphones, lock screen) driven by our queue. */
    private inner class QueuePlayer(player: Player) : ForwardingPlayer(player) {
        private val extra = listOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )

        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().addAll(*extra.toIntArray()).build()

        override fun isCommandAvailable(command: Int): Boolean =
            command in extra || super.isCommandAvailable(command)

        override fun hasNextMediaItem() = queueIndex < queue.lastIndex
        override fun hasPreviousMediaItem() = queueIndex > 0

        override fun seekToNext() = seekToNextMediaItem()
        override fun seekToNextMediaItem() {
            if (queueIndex < queue.lastIndex) playQueueIndex(queueIndex + 1)
        }

        override fun seekToPrevious() {
            if (currentPosition > 3_000 || queueIndex == 0) seekTo(0) else playQueueIndex(queueIndex - 1)
        }

        override fun seekToPreviousMediaItem() {
            if (queueIndex > 0) playQueueIndex(queueIndex - 1)
        }
    }

    private fun playQueueIndex(index: Int) {
        val item = queue.getOrNull(index) ?: return
        queueIndex = index
        retries.remove(item.mediaId)
        failedEngines.remove(item.mediaId)
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { resolve(item) } }
                .onSuccess { resolved ->
                    replaceQueueItem(index, resolved)
                    exo.setMediaItem(resolved, startPositionFor(resolved.mediaId, C.TIME_UNSET))
                    exo.prepare()
                    exo.play()
                }
                .onFailure { e ->
                    Log.e(TAG, "Skipping unplayable queue item", e)
                    if (index < queue.lastIndex) playQueueIndex(index + 1)
                }
        }
    }

    /** Keeps the resolved title/artwork in the queue (deep links arrive without them). */
    private fun replaceQueueItem(index: Int, resolved: MediaItem) {
        if (queue.getOrNull(index)?.mediaId == resolved.mediaId) {
            queue = queue.toMutableList().also { it[index] = resolved }
        }
    }

    /** UI-side queue editing (see [PlayQueue]). */
    private inner class QueueControls : PlayQueue.Controls {
        override fun next(): Boolean {
            if (queueIndex >= queue.lastIndex) return false
            playQueueIndex(queueIndex + 1)
            return true
        }

        override fun previous() {
            if (exo.currentPosition > 3_000 || queueIndex == 0) exo.seekTo(0)
            else playQueueIndex(queueIndex - 1)
        }

        override fun playAt(index: Int) {
            if (index == queueIndex) exo.play() else playQueueIndex(index)
        }

        override fun remove(index: Int) {
            if (index !in queue.indices || index == queueIndex) return
            val shifted = if (index < queueIndex) queueIndex - 1 else queueIndex
            queue = queue.filterIndexed { i, _ -> i != index }
            queueIndex = shifted
        }

        override fun move(from: Int, to: Int) {
            if (from !in queue.indices || to !in queue.indices || from == to) return
            val current = queue[queueIndex]
            val list = queue.toMutableList()
            list.add(to, list.removeAt(from))
            queue = list
            queueIndex = list.indexOf(current)
        }

        override fun playNext(item: MediaItem) {
            if (queue.isEmpty()) return
            insertAfterCurrent(item)
        }

        override fun clearUpcoming() {
            queue = queue.take(queueIndex + 1)
        }

        override fun stopAfterCurrent(enabled: Boolean) {
            stopAfterCurrent = enabled
        }
    }

    /** Queue ran out: continue with the first related video not played in this queue. */
    /** Queue ran out: the next episode of a series first (home server), else a related video. */
    private fun autoplayNext() {
        val current = queue.getOrNull(queueIndex) ?: return
        // The family's own videos ("Our videos"): nothing starts by itself after one, and its title (a place
        // and a date) is never sent to look for a next episode or related videos.
        if (app.bipplay.sources.Sources.isOurs(current.mediaId)) return
        val r = Resolver.cached(current.mediaId)
        val title = current.mediaMetadata.title?.toString() ?: r?.title
        if (title == null || !Settings.serverConfigured || Profiles.isGuest) return autoplayRelated()
        val uploader = current.mediaMetadata.artist?.toString() ?: r?.uploader.orEmpty()
        val profileId = Profiles.current.value.id
        scope.launch {
            val decision = withContext(Dispatchers.IO) {
                runCatching { ServerClient.episodeDecision(title, uploader, r?.uploaderUrl) }.getOrNull()
            }
            // Do not let a slow recommendation replace a video the user has since selected.
            if (queue.getOrNull(queueIndex)?.mediaId != current.mediaId || Profiles.current.value.id != profileId ||
                !Settings.autoplay || stopAfterCurrent) return@launch
            val next = decision?.confirmed
            if (next == null || queue.any { it.mediaId == next.url }) {
                // The user must choose a possible episode. A different channel cannot be silently played as its sequel.
                if (decision?.series == true) return@launch
                return@launch autoplayRelated()
            }
            Log.i(TAG, "autoplay next episode")
            queue = queue + MediaItem.Builder().setMediaId(next.url).setMediaMetadata(
                MediaMetadata.Builder().setTitle(next.title).setArtist(next.uploader)
                    .setArtworkUri(next.thumbnail?.let(Uri::parse)).build(),
            ).build()
            playQueueIndex(queue.lastIndex)
        }
    }

    private fun autoplayRelated() {
        val current = queue.getOrNull(queueIndex) ?: return
        val seen = queue.map { it.mediaId }.toSet()
        val next = Resolver.cached(current.mediaId)?.related
            ?.firstOrNull { it.url !in seen && it.durationSec != 0L } ?: return
        val item = MediaItem.Builder().setMediaId(next.url).setMediaMetadata(
            MediaMetadata.Builder().setTitle(next.title).setArtist(next.uploader)
                .setArtworkUri(next.thumbnail?.let(Uri::parse)).build(),
        ).build()
        Log.i(TAG, "autoplay related video")
        queue = queue + item
        playQueueIndex(queue.lastIndex)
    }

    /** Puts [item] right after the current video, dropping an upcoming duplicate. */
    private fun insertAfterCurrent(item: MediaItem) {
        val current = queue.getOrNull(queueIndex)
        val before = queue.take(queueIndex + 1)
        val after = queue.drop(queueIndex + 1).filter { it.mediaId != item.mediaId }
        queue = if (current?.mediaId == item.mediaId) before + after else before + item + after
    }

    private fun startPositionFor(url: String, requested: Long): Long = when {
        requested != C.TIME_UNSET -> requested
        Settings.resumePlayback -> HistoryStore.resumePosition(url)
        else -> 0L
    }

    /**
     * The UI sends a list of watch URLs. We keep them as the queue and resolve only the one
     * that should start playing (network work happens off the main thread).
     */
    private inner class QueueCallback : MediaSession.Callback {
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaItemsWithStartPosition>()
            val index = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, mediaItems.lastIndex.coerceAtLeast(0))
            val start = mediaItems.getOrNull(index)
            if (start == null) {
                future.set(MediaItemsWithStartPosition(emptyList(), 0, 0))
                return future
            }
            val current = queue.getOrNull(queueIndex)
            when {
                // Reload of the current video (quality change, retry): keep the queue.
                mediaItems.size == 1 && current?.mediaId == start.mediaId -> Unit
                // Opening another video while a queue is playing: play it now and keep
                // the videos queued after the current one, instead of wiping them.
                mediaItems.size == 1 && exo.mediaItemCount > 0 && queueIndex < queue.lastIndex -> {
                    insertAfterCurrent(start)
                    queueIndex += 1
                }
                else -> {
                    queueIndex = 0
                    queue = mediaItems.toList()
                    queueIndex = index
                }
            }
            val playingIndex = queueIndex
            retries.remove(start.mediaId)
            failedEngines.remove(start.mediaId)
            scope.launch {
                try {
                    val resolved = withContext(Dispatchers.IO) { resolve(start) }
                    replaceQueueItem(playingIndex, resolved)
                    val position = startPositionFor(resolved.mediaId, startPositionMs)
                    future.set(MediaItemsWithStartPosition(listOf(resolved), 0, position))
                } catch (e: Exception) {
                    Log.e(TAG, "Could not resolve stream", e)
                    future.setException(e)
                }
            }
            return future
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            // "Add to queue": remember for later, don't put into the player.
            // Videos already waiting in the queue are not added twice.
            val waiting = queue.drop(queueIndex).map { it.mediaId }.toSet()
            queue = queue + mediaItems.filter { it.mediaId !in waiting }
            return SettableFuture.create<MutableList<MediaItem>>().apply { set(mutableListOf()) }
        }
    }

    private fun resolve(item: MediaItem, force: Boolean = false, exclude: Set<Engine> = emptySet()): MediaItem {
        val url = item.mediaId
        val r: Resolved = Resolver.resolveBlocking(url, force, exclude)
        val metadata = MediaMetadata.Builder()
            .setTitle(r.title)
            .setArtist(r.uploader)
            .setArtworkUri(r.thumbnail?.let(Uri::parse))
            .build()
        return MediaItem.Builder().setMediaId(url).setUri(url).setMediaMetadata(metadata).build()
    }

    // ---------------------------------------------------------------- history + sponsorblock

    private fun onNewItem(item: MediaItem) {
        val r = Resolver.cached(item.mediaId)
        HistoryStore.record(
            item.mediaId,
            item.mediaMetadata.title?.toString() ?: r?.title ?: "",
            item.mediaMetadata.artist?.toString() ?: r?.uploader ?: "",
            item.mediaMetadata.artworkUri?.toString() ?: r?.thumbnail,
            (r?.durationSec ?: 0) * 1000,
        )
        segments = emptyList()
        segmentsFor = item.mediaId
        skipped.clear()
        // Resolve the next queued video now, so pressing Next (or auto-advance) starts at once.
        queue.getOrNull(queueIndex + 1)?.mediaId?.let { next ->
            scope.launch(Dispatchers.IO) { runCatching { Resolver.resolveBlocking(next) } }
        }
        if (Settings.sponsorBlock && r?.isLive != true) {
            val id = item.mediaId
            scope.launch {
                val found = withContext(Dispatchers.IO) { runCatching { SponsorBlock.segments(id) }.getOrDefault(emptyList()) }
                if (segmentsFor == id) segments = found
            }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            var lastSave = 0L
            var watchedMs = 0L
            var lastKidCheck = 0L
            while (isActive) {
                if (exo.isPlaying) watchedMs += 500
                if (watchedMs >= 60_000) {
                    exo.currentMediaItem?.mediaId?.let { RecEvents.watched(it, (watchedMs / 1000).toInt()) }
                    KidsGuard.addWatched((watchedMs / 1000).toInt()) // kids: counted here too, for when the server is away
                    watchedMs = 0
                    SyncManager.schedule(delayMs = 1_000, restart = false)
                }
                if (Profiles.isKid && System.currentTimeMillis() - lastKidCheck > 60_000) {
                    lastKidCheck = System.currentTimeMillis()
                    launch(Dispatchers.IO) {
                        // The server counts every device; if it can't be reached, the rules saved on
                        // this device apply (bedtime, and today's minutes counted here).
                        val status = runCatching { ServerClient.kidStatus() }
                            .onSuccess { KidsGuard.serverSaw(it.minutesUsed) }
                            .getOrElse { if (it is ServerClient.ServerException && ServerClient.reachable) null else KidsGuard.localStatus() }
                        if (status != null && !status.allowed) withContext(Dispatchers.Main) {
                            exo.pause()
                            Profiles.kidLock.value = status.reason ?: "Time to stop for today."
                            app.bipplay.ui.Bip.timeUp(bedtime = status.reason.orEmpty().contains("Bedtime", ignoreCase = true))
                        } else {
                            // Bip: "five more minutes!" once a day, while the video plays.
                            val left = status?.minutesLeft
                            val key = Profiles.currentId + ":" + java.time.LocalDate.now()
                            if (left != null && left in 0.5..5.5 && app.bipplay.data.Settings.bipWarned != key) {
                                app.bipplay.data.Settings.bipWarned = key
                                withContext(Dispatchers.Main) { app.bipplay.ui.Bip.fiveMinutesLeft() }
                            }
                        }
                    }
                }
                val pos = exo.currentPosition
                if (Profiles.isKid) checkStar(pos)
                segments.firstOrNull { pos >= it.startMs && pos < it.endMs - 500 && it.startMs !in skipped }?.let { seg ->
                    skipped += seg.startMs
                    exo.seekTo(seg.endMs)
                    val what = when (seg.category) {
                        "sponsor" -> "sponsor"; "selfpromo" -> "self-promotion"; "interaction" -> "\"like and subscribe\""
                        "intro" -> "intro"; "outro" -> "end credits"; else -> seg.category
                    }
                    Toast.makeText(this@PlaybackService, "Skipped $what · ${(seg.endMs - seg.startMs) / 1000} s",
                        Toast.LENGTH_SHORT).show()
                }
                val now = System.currentTimeMillis()
                if (now - lastSave > 10_000) {
                    lastSave = now
                    savePosition()
                }
                delay(500)
            }
        }
    }

    private fun savePosition() {
        val item = exo.currentMediaItem ?: return
        if (exo.duration == C.TIME_UNSET) return
        HistoryStore.savePosition(item.mediaId, exo.currentPosition, exo.duration)
    }

    // ---------------------------------------------------------------- smooth playback

    /**
     * Home copies and home-server links come in one fixed quality. When the link to home is too
     * slow for it (2 stalls in 90 s, not counting seeks): first the lighter 720p home copy, then
     * YouTube's adaptive streams, at the same point. For 30 minutes the next videos start that way
     * too ([Resolver.homeLinkSlow]). Kids stay on the home server, where their rules apply.
     */
    private fun checkStalls() {
        val item = exo.currentMediaItem ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSeekAt < 3_000 || exo.currentPosition < 5_000) return
        val r = Resolver.cached(item.mediaId) ?: return
        val stage = smoothStage[item.mediaId] ?: 0
        if (r.engine != Engine.SERVER || Profiles.isKid || stage >= 2) return
        if (r.streams.any { it.url.startsWith("file:") }) return // copy on this phone: not the network
        stalls.addLast(now)
        while (stalls.isNotEmpty() && now - stalls.first() > 90_000) stalls.removeFirst()
        if (stalls.size < 2) return
        stalls.clear()
        Resolver.homeLinkSlow()
        // A big home copy playing: its 720p copy first (asked for while the link is slow); after
        // that, or for other server links, YouTube's adaptive streams.
        val homeCopy = r.streams.any { "/media/" in it.url }
        val lighter = stage == 0 && homeCopy && (exo.videoFormat?.height ?: 0) > 720
        smoothStage[item.mediaId] = if (lighter) 1 else 2
        Log.i(TAG, "home link too slow for this video: " + if (lighter) "lighter home copy" else "adaptive streams")
        val ticket = recoveryGate.ticket(Profiles.currentId, item.mediaId)
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    resolve(item, force = true, exclude = if (lighter) emptySet() else setOf(Engine.SERVER))
                }
            }.onSuccess { fresh ->
                if (!recoveryGate.accepts(ticket, Profiles.currentId, exo.currentMediaItem?.mediaId)) return@onSuccess
                val intent = exo.playWhenReady
                exo.setMediaItem(fresh, exo.currentPosition)
                exo.prepare()
                exo.playWhenReady = intent
                Toast.makeText(this@PlaybackService, "Slow connection to home: switched to smoother quality",
                    Toast.LENGTH_SHORT).show()
            }.onFailure { Log.w(TAG, "no adaptive stream available: ${it.message}") }
        }
    }

    /**
     * Kids: a learning video watched to 90% (science, maths, space, stories... from their channels)
     * earns a star, with a little cheer. The home server counts the same thing from the history.
     */
    private fun checkStar(pos: Long) {
        val item = exo.currentMediaItem ?: return
        val dur = exo.duration
        if (dur <= 0 || dur == C.TIME_UNSET || pos < dur * 0.9 || item.mediaId in starred) return
        starred += item.mediaId
        val r = Resolver.cached(item.mediaId) ?: return
        val me = Profiles.current.value
        val channel = KidsCatalog.channels(me).firstOrNull {
            it.url.trimEnd('/') == r.uploaderUrl?.trimEnd('/') || it.name.equals(r.uploader, ignoreCase = true)
        } ?: return
        if (channel.topics.none { it in KidsCatalog.LEARNING }) return
        Profiles.addStar()
        val stars = Profiles.current.value.stars
        Toast.makeText(this, "⭐ You earned a star! $stars this week", Toast.LENGTH_LONG).show()
        app.bipplay.ui.Bip.star()
    }

    // ---------------------------------------------------------------- recovery

    /**
     * 1st failure: fetch fresh links (they expire after a few hours).
     * 2nd and 3rd failure: switch to another engine than the one whose links failed.
     */
    private fun recover(error: PlaybackException) {
        val item = exo.currentMediaItem ?: return
        val attempt = retries.getOrDefault(item.mediaId, 0)
        if (attempt >= 3) return
        retries[item.mediaId] = attempt + 1
        Log.w(TAG, "Playback error (attempt ${attempt + 1}), recovering", error)
        // The legal sources aren't engines: their files failing says nothing about an engine's health.
        val failed = Resolver.cached(item.mediaId)?.takeIf { it.origin == null }?.engine
        if (attempt >= 1 && failed != null) {
            Resolver.reportPlaybackFailure(failed, error.errorCodeName)
            failedEngines.getOrPut(item.mediaId) { mutableSetOf() } += failed
        }
        val exclude = failedEngines[item.mediaId].orEmpty().toSet()
        val ticket = recoveryGate.ticket(Profiles.currentId, item.mediaId)
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { resolve(item, force = true, exclude = exclude) }
            }.onSuccess { fresh ->
                // A delayed recovery must never restart a closed video or another profile's video.
                if (!recoveryGate.accepts(ticket, Profiles.currentId, exo.currentMediaItem?.mediaId)) return@onSuccess
                val intent = exo.playWhenReady
                val position = exo.currentPosition
                exo.setMediaItem(fresh, position)
                exo.prepare()
                exo.playWhenReady = intent
            }
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
    }
}
