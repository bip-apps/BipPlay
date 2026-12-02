package app.bipplay.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bipplay.data.ChannelItem
import app.bipplay.data.PlaylistItem
import app.bipplay.data.VideoItem
import app.bipplay.player.PlayerConnection

/** App-wide UI flags. */
object UiFlags {
    /** Expanded/fullscreen player state. The browser tabs are never drawn over the player. */
    var expandedVideoUrl by mutableStateOf<String?>(null)
        private set
    var playerExpanded by mutableStateOf(false)
        private set
    var touchLocked by mutableStateOf(false)

    /** Expanding never changes the browser route or starts a second player. */
    fun openVideo(url: String) {
        expandedVideoUrl = url
        playerExpanded = true
        touchLocked = false
    }
    fun minimize() {
        android.util.Log.d("BipPlayUX",
            "minimize caller=" + Throwable().stackTrace.getOrNull(1)?.toString())
        fullscreen = false
        touchLocked = false
        queueVisible = false
        playerExpanded = false
    }
    fun closePlayer() {
        minimize()
        expandedVideoUrl = null
        PlayerConnection.stop()
    }
    private var fullscreenState by mutableStateOf(false)
    var fullscreen: Boolean
        get() = fullscreenState
        set(value) {
            android.util.Log.d("BipPlayUX",
                "fullscreen_state=" + value + " caller=" + Throwable().stackTrace.getOrNull(1)?.toString())
            fullscreenState = value
        }
    var lastVideoUrl by mutableStateOf<String?>(null)
    var queueVisible by mutableStateOf(false)
    /** The activity is shown as a floating picture-in-picture window: draw only the video. */
    var inPictureInPicture by mutableStateOf(false)
    /** Actual player scaling, not a crop of its outer Compose container. */
    var videoFill by mutableStateOf(false)
}

/** Text/icon colour on a bright "active" chip. */
private val OnActive = Color(0xFF04222A)

/**
 * Toggle chips (Like, Audio only, Speed, interests…): when ON they are filled with a bright
 * accent and dark text, so "on" can't be mistaken for "off" (the default was a dim grey).
 */
@Composable
fun activeChipColors(accent: Color = MaterialTheme.colorScheme.primary) =
    androidx.compose.material3.FilterChipDefaults.filterChipColors(
        selectedContainerColor = accent,
        selectedLabelColor = OnActive,
        selectedLeadingIconColor = OnActive,
        selectedTrailingIconColor = OnActive,
    )

/** Red "active" for negative choices such as Dislike. */
val DislikeRed = Color(0xFFFF6B6B)

// Every role is set: Material's defaults for the missing ones (purple containers, grey tracks)
// made switches, checkboxes and chips look almost the same ON and OFF on this navy background.
private val colors = darkColorScheme(
    primary = Color(0xFF4EE9FA),
    onPrimary = OnActive, // dark text on the bright cyan (white was hard to read)
    primaryContainer = Color(0xFF0E4A57),
    onPrimaryContainer = Color(0xFFBDF6FD),
    secondary = Color(0xFFAB8BFF),
    onSecondary = Color(0xFF1E1240),
    secondaryContainer = Color(0xFF2A5F6B), // selected chips / tabs without their own colours
    onSecondaryContainer = Color(0xFFE6FBFE),
    tertiary = Color(0xFFFFB86B),
    onTertiary = Color(0xFF2E1600),
    background = Color(0xFF0A1022),
    onBackground = Color(0xFFE8ECF6),
    surface = Color(0xFF0A1022),
    onSurface = Color(0xFFE8ECF6),
    onSurfaceVariant = Color(0xFFA9B3CC),
    surfaceVariant = Color(0xFF243055),
    surfaceContainerLowest = Color(0xFF070C18),
    surfaceContainerLow = Color(0xFF111A32),
    surfaceContainer = Color(0xFF182242),
    surfaceContainerHigh = Color(0xFF1F2B50),
    surfaceContainerHighest = Color(0xFF2A375F), // OFF switch track
    outline = Color(0xFF7D89A8), // OFF switch thumb / border, checkbox border
    outlineVariant = Color(0xFF34406A),
    inverseSurface = Color(0xFFE8ECF6),
    inverseOnSurface = Color(0xFF0A1022),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2B0606),
)

@Composable
fun BipPlayTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoRow(
    video: VideoItem,
    onClick: () -> Unit,
    showUploader: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    progress: Float? = null,
    /** Why this video is recommended, e.g. "Because you like Science". */
    reason: String? = null,
) {
    // Full-width, media-first cards, with readable metadata and touch targets.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(
                onClick = {
                    PlayerConnection.play(video.url, video.title, video.uploader, video.thumbnail)
                    onClick()
                },
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF111A32)),
        ) {
            AsyncImage(
                model = video.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (progress != null && progress > 0f) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth().height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color(0x66000000),
                )
            }
            if (video.durationSec > 0) {
                Text(
                    formatDuration(video.durationSec),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .background(Color(0xDD10172B), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(start = 14.dp, end = 7.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    video.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                // Not from YouTube: the source's name next to the author (e.g. "NASA · Internet Archive").
                val sourceLabel = app.bipplay.sources.Sources.label(video.source)
                if (showUploader || sourceLabel != null) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        listOfNotNull(video.uploader.takeIf { showUploader && it.isNotBlank() && it != sourceLabel }, sourceLabel)
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (reason != null || video.note != null) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        listOfNotNull(reason, video.note).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val details = listOfNotNull(
                    video.views.takeIf { it >= 0 }?.let { formatCount(it) + " views" },
                    video.uploadedText?.takeIf { it.isNotBlank() },
                ).joinToString("  ·  ")
                if (details.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        details,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = { PlayerConnection.enqueue(video) }) {
                Icon(
                    Icons.Default.PlaylistAdd,
                    contentDescription = "Add to playback queue",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
fun ChannelRow(channel: ChannelItem, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(channel.avatar, 56)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(channel.name, style = MaterialTheme.typography.titleSmall)
            if (channel.subscribers >= 0) {
                Text(
                    "${formatCount(channel.subscribers)} subscribers",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun PlaylistRow(playlist: PlaylistItem, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Box(
            Modifier
                .width(168.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.DarkGray),
        ) {
            AsyncImage(
                model = playlist.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                if (playlist.count >= 0) "${playlist.count} videos" else "Playlist",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(playlist.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                playlist.uploader,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun Avatar(url: String?, sizeDp: Int) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(Color.DarkGray),
    )
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun ErrorMessage(message: String, onRetry: (() -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, color = MaterialTheme.colorScheme.error)
        if (onRetry != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onRetry) { Text("Retry") }
        }
    }
}

@Composable
fun EmptyMessage(message: String) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatCount(n: Long): String = when {
    n >= 1_000_000_000 -> "%.1fB".format(n / 1e9)
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "%.1fK".format(n / 1e3)
    else -> n.toString()
}.replace(".0", "")

fun Throwable.friendly(): String = when (this) {
    is java.net.UnknownHostException -> "No internet connection"
    is org.schabi.newpipe.extractor.exceptions.ReCaptchaException ->
        "YouTube is asking for a captcha (too many requests). Try again later."
    is org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException ->
        "This video is age-restricted and can't be watched without an account."
    is org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException ->
        "This video is not available in your country."
    is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException ->
        "YouTube is temporarily blocking this network. Set up the home server backup engine in Settings."
    is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException ->
        message ?: "This content is not available."
    is app.bipplay.data.ServerClient.ServerException -> message ?: "Home server error"
    else -> message ?: javaClass.simpleName
}
