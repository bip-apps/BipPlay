package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.session.MediaController
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.delay

/** Position/duration/play state of the shared controller, polled while composed. */
@Stable
class PlaybackProgress {
    var position by mutableLongStateOf(0L)
    var buffered by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var isPlaying by mutableStateOf(false)
    var playWhenReady by mutableStateOf(false)
    var seeking by mutableStateOf(false)
    var seekFraction by mutableFloatStateOf(0f)

    val fraction: Float
        get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}

@Composable
fun rememberPlaybackProgress(controller: MediaController?, fastPolling: Boolean): PlaybackProgress {
    val progress = remember { PlaybackProgress() }
    LaunchedEffect(controller, fastPolling) {
        while (true) {
            val c = controller
            if (c != null && !progress.seeking) {
                progress.position = c.currentPosition.coerceAtLeast(0L)
                progress.buffered = c.bufferedPosition.coerceAtLeast(0L)
                val d = c.duration
                progress.duration = if (d == C.TIME_UNSET || d <= 0) 0L else d
            }
            progress.isPlaying = c?.isPlaying == true
            progress.playWhenReady = c?.let { it.playWhenReady && it.playbackState != androidx.media3.common.Player.STATE_ENDED } == true
            delay(if (fastPolling) 250 else 1_000)
        }
    }
    return progress
}

/** Previous / play-pause / next, centred on the video. */
@Composable
fun TransportButtons(
    controller: MediaController?,
    progress: PlaybackProgress,
    onInteract: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.background(Color(0xAD101B36), RoundedCornerShape(40.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Previous restarts the video, or goes back in the queue near the start.
        IconButton(
            enabled = controller != null,
            onClick = { PlayerConnection.previous(); onInteract() },
            modifier = Modifier.size(52.dp),
        ) { Icon(Icons.Default.SkipPrevious, contentDescription = "Previous video", tint = Color.White, modifier = Modifier.size(32.dp)) }
        // Play / pause: the big round one in the middle (owner, 2026-12-04: bigger, clearer buttons).
        IconButton(modifier = Modifier.size(64.dp).background(Color(0x33FFFFFF), androidx.compose.foundation.shape.CircleShape), onClick = {
            PlayerConnection.togglePlay()
            onInteract()
        }) {
            Icon(
                if (progress.playWhenReady) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (progress.playWhenReady) "Pause video" else "Play video",
                tint = Color.White,
                modifier = Modifier.size(40.dp),
            )
        }
        val queue by PlayerConnection.queue.collectAsState()
        IconButton(
            enabled = queue.dropWhile { !it.current }.size > 1,
            onClick = { PlayerConnection.next(); onInteract() },
            modifier = Modifier.size(52.dp),
        ) { Icon(Icons.Default.SkipNext, contentDescription = "Next video", tint = Color.White, modifier = Modifier.size(32.dp)) }
    }
}

/**
 * Seek bar with elapsed / total time. Shown as soon as the duration is known; while the
 * duration is still unknown (loading) only the time row is shown, so the bar never
 * silently disappears.
 */
@Composable
fun SeekBar(
    controller: MediaController?,
    progress: PlaybackProgress,
    onInteract: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth()
            .background(Color(0x99000000))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shown = if (progress.seeking) (progress.duration * progress.seekFraction).toLong() else progress.position
        Text(clock(shown), color = Color.White, fontSize = 12.sp)
        Slider(
            value = if (progress.seeking) progress.seekFraction else progress.fraction,
            enabled = progress.duration > 0L,
            onValueChange = {
                progress.seekFraction = it
                progress.seeking = true
                onInteract()
            },
            onValueChangeFinished = {
                val target = (progress.duration * progress.seekFraction).toLong()
                controller?.seekTo(target)
                progress.position = target
                progress.seeking = false
                onInteract()
            },
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = Color(0x66FFFFFF),
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                .semantics { contentDescription = "Seek bar" },
        )
        Text(
            if (progress.duration > 0) clock(progress.duration) else "--:--",
            color = Color.White, fontSize = 12.sp,
        )
    }
}

/** Thin always-visible progress line along the bottom edge while the controls are hidden. */
@Composable
fun MiniProgressLine(progress: PlaybackProgress, modifier: Modifier = Modifier) {
    if (progress.duration <= 0) return
    Box(modifier.fillMaxWidth().height(3.dp).background(Color(0x33FFFFFF))) {
        Box(Modifier.fillMaxWidth((progress.buffered.toFloat() / progress.duration).coerceIn(0f, 1f))
            .height(3.dp).background(Color(0x88FFFFFF)))
        Box(
            Modifier.fillMaxWidth(progress.fraction).height(3.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s)
    else "%d:%02d".format(m, s)
}
