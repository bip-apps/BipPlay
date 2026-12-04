package app.bipplay.ui

import android.view.LayoutInflater

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryAdd
import app.bipplay.data.VideoItem
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import app.bipplay.data.LikeStore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.ui.PlayerView
import androidx.media3.common.C
import app.bipplay.R
import app.bipplay.data.Settings
import app.bipplay.data.Subscription
import app.bipplay.data.SubscriptionStore
import app.bipplay.data.Dislikes
import app.bipplay.data.Engine
import app.bipplay.data.Resolved
import app.bipplay.data.Resolver
import app.bipplay.download.DownloadKind
import app.bipplay.download.DownloadManager
import app.bipplay.player.PlayerConnection
import app.bipplay.player.StreamPicker
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun VideoScreen(
    url: String,
    openVideo: (String) -> Unit,
    openChannel: (String) -> Unit,
    onMinimize: () -> Unit,
) {
    val vm: VideoViewModel = viewModel(key = url) { VideoViewModel(url) }

    val controller by PlayerConnection.controller.collectAsState()
    val context = LocalContext.current
    val info = vm.info
    var seekFeedback by remember { mutableStateOf("") }
    var seekEvents by remember { mutableIntStateOf(0) }
    LaunchedEffect(seekEvents) {
        if (seekEvents > 0) {
            kotlinx.coroutines.delay(850)
            seekFeedback = ""
        }
    }

    // Continue watching: where this profile stopped this video, read once when it opens (not when
    // the small player is opened again). The player starts there; "Start over" goes back to 0:00.
    val resumeAt = remember(url) {
        if (app.bipplay.data.Settings.resumePlayback && PlayerConnection.nowPlaying.value?.url != url)
            app.bipplay.data.HistoryStore.resumePosition(url) else 0L
    }
    var resumeOffer by remember(url) { mutableStateOf(resumeAt > 0) }
    LaunchedEffect(resumeOffer, info) {
        if (resumeOffer && info != null) { kotlinx.coroutines.delay(10_000); resumeOffer = false }
    }

    // Start playback once the stream info is loaded (the service then reuses the cached info).
    LaunchedEffect(info, controller) {
        val i = info ?: return@LaunchedEffect
        if (controller != null) {
            PlayerConnection.play(url, i.title, i.uploader, i.thumbnail)
            // "Take back here" from a TV: continue at the TV's position.
            app.bipplay.data.RemoteLink.takeStartPosition(url)?.takeIf { it > 0 }?.let { controller?.seekTo(it) }
        }
    }
    LaunchedEffect(UiFlags.fullscreen) {
        android.util.Log.d("BipPlayUX", "composed_fullscreen=" + UiFlags.fullscreen)
    }

    // Controls are Compose overlays in both portrait and fullscreen; the native PlayerView
    // controller is never used (its touches are blocked by the gesture layer anyway).
    var controlsVisible by remember { mutableStateOf(true) }
    var revealSerial by remember { mutableIntStateOf(0) }
    val progress = rememberPlaybackProgress(controller, fastPolling = controlsVisible && !UiFlags.fullscreen)
    LaunchedEffect(controlsVisible, revealSerial, progress.seeking, progress.isPlaying) {
        if (controlsVisible && !progress.seeking && progress.isPlaying) {
            kotlinx.coroutines.delay(3_500)
            controlsVisible = false
        }
    }

    val player: @Composable (Modifier) -> Unit = { modifier ->
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.bipplay_player_texture, null) as PlayerView).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = {
                it.player = controller
                it.useController = false
                it.keepScreenOn = progress.isPlaying
                it.resizeMode = if (UiFlags.videoFill) {
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            onRelease = { it.player = null },
            modifier = modifier.background(Color.Black),
        )
    }

    if (UiFlags.inPictureInPicture) {
        player(Modifier.fillMaxSize())
        return
    }

    if (UiFlags.fullscreen) {
        ImmersivePlayer(
            controller = controller,
            content = { player(Modifier.fillMaxSize()) },
            onExit = { UiFlags.fullscreen = false },
            onMinimize = onMinimize,
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        // This toolbar is NOT layered over PlayerView: native video surfaces and
        // Android system bars cannot intercept its buttons.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .background(Color(0xFF111B36))
                .padding(horizontal = 12.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            IconButton(onClick = { UiFlags.queueVisible = true }) {
                Icon(Icons.Default.PlaylistPlay, contentDescription = "Open playback queue",
                    tint = Color.White)
            }
            IconButton(onClick = onMinimize) {
                Icon(Icons.Default.ExpandMore, contentDescription = "Minimize video and browse",
                    tint = Color.White)
            }
            IconButton(onClick = {
                android.util.Log.d("BipPlayUX", "fullscreen_enter")
                UiFlags.fullscreen = true
            }) {
                Icon(Icons.Default.Fullscreen, contentDescription = "Enter fullscreen",
                    tint = Color.White)
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
        ) {
            player(Modifier.fillMaxSize())
            // ONE gesture layer: overlapping sibling layers would steal each other's
            // touches. Tap = show/hide controls, double tap = ±10 s, swipe down = minimize.
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(controller) {
                        detectTapGestures(
                            onTap = {
                                controlsVisible = !controlsVisible
                                revealSerial++
                                android.util.Log.d("BipPlayUX", "portrait_tap controls=" + controlsVisible)
                            },
                            onDoubleTap = { offset ->
                                val direction = if (offset.x < size.width / 2f) -1 else 1
                                val current = controller?.currentPosition ?: 0L
                                val duration = controller?.duration ?: C.TIME_UNSET
                                val candidate = (current + direction * 10_000L).coerceAtLeast(0L)
                                controller?.seekTo(
                                    if (duration > 0 && duration != C.TIME_UNSET)
                                        candidate.coerceAtMost(duration) else candidate
                                )
                                seekFeedback = if (direction < 0) "−10 s" else "+10 s"
                                seekEvents++
                            },
                        )
                    }
                    .pointerInput(onMinimize) {
                        var totalDrag = 0f
                        detectVerticalDragGestures(
                            onDragStart = { totalDrag = 0f },
                            onVerticalDrag = { change, dy ->
                                totalDrag += dy
                                change.consume()
                            },
                            onDragEnd = {
                                if (totalDrag > 110.dp.toPx()) onMinimize()
                                totalDrag = 0f
                            },
                            onDragCancel = { totalDrag = 0f },
                        )
                    },
            )
            if (seekFeedback.isNotEmpty()) {
                Text(
                    text = seekFeedback,
                    modifier = Modifier.align(Alignment.Center)
                        .background(Color(0xCC101C3B), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    color = Color.White,
                )
            } else {
                androidx.compose.animation.AnimatedVisibility(
                    visible = controlsVisible,
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    TransportButtons(controller, progress, onInteract = { revealSerial++ })
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                SeekBar(controller, progress, onInteract = { revealSerial++ })
            }
            if (!controlsVisible) {
                MiniProgressLine(progress, Modifier.align(Alignment.BottomCenter))
            }
        }
        if (resumeOffer && info != null) Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Continued from " + app.bipplay.data.ResumeRules.clock(resumeAt),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = { controller?.seekTo(0); resumeOffer = false }) { Text("Start over") }
            androidx.compose.material3.TextButton(onClick = { resumeOffer = false }) { Text("OK") }
        }
        if (vm.discretionFor != null) ViewerDiscretionDialog(onPlay = vm::playAnyway, onCancel = vm::declineDiscretion)
        when {
            vm.error != null && vm.askParent -> AskParentPanel(url) { vm.load() }
            vm.error != null -> ErrorMessage(vm.error!!) { vm.load() }
            info == null -> Loading()
            else -> VideoDetails(info, vm.dislikes, openVideo, openChannel)
        }
    }
}

@Composable
private fun VideoDetails(
    info: Resolved,
    dislikes: Long?,
    openVideo: (String) -> Unit,
    openChannel: (String) -> Unit,
) {
    val context = LocalContext.current
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val subscribed = subs.any { it.url == info.uploaderUrl }
    var showDescription by remember { mutableStateOf(false) }
    var showDownload by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var audioOnly by remember { mutableStateOf(Settings.audioOnly) }
    var maxHeight by remember { mutableIntStateOf(Settings.maxHeight) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(12.dp)) {
                Text(info.title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(
                        info.views.takeIf { it >= 0 }?.let { "${formatCount(it)} views" },
                        info.uploadDate,
                        info.likes.takeIf { it >= 0 }?.let { "${formatCount(it)} likes" },
                        dislikes?.let { "${formatCount(it)} dislikes" },
                        info.note, // e.g. "Playing via the backup engine", only when another engine stepped in
                    ).joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Not from YouTube: credits and licence of the item (docs/SOURCES.md).
        info.origin?.let { origin -> item { SourceCreditBlock(origin) } }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { if (info.origin == null) info.uploaderUrl?.let(openChannel) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(info.uploaderAvatar, 40)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(info.uploader, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    if (info.uploaderSubscribers >= 0) {
                        Text(
                            "${formatCount(info.uploaderSubscribers)} subscribers",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val uploaderUrl = info.uploaderUrl
                // Subscriptions are YouTube channels; a legal source's author has no YouTube feed.
                if (uploaderUrl != null && info.origin == null) {
                    SubscribeButton(subscribed) {
                        SubscriptionStore.toggle(
                            Subscription(uploaderUrl, info.uploader, info.uploaderAvatar),
                        )
                    }
                }
            }
        }
        item {
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Likes teach the "For you" algorithm (and sync to the home server).
                val likes by LikeStore.likes.collectAsState()
                val rating = likes[info.url]?.rating ?: 0
                fun rate(value: Int) = LikeStore.rate(
                    info.url, info.title, info.uploader, info.uploaderUrl, info.thumbnail,
                    if (rating == value) 0 else value,
                )
                FilterChip(
                    colors = activeChipColors(),
                    selected = rating > 0,
                    onClick = { rate(1) },
                    label = { Text(if (rating > 0) "Liked" else "Like") },
                    leadingIcon = { Icon(Icons.Default.ThumbUp, null) },
                )
                FilterChip(
                    colors = activeChipColors(accent = DislikeRed),
                    selected = rating < 0,
                    onClick = { rate(-1) },
                    label = { Text("Dislike") },
                    leadingIcon = { Icon(Icons.Default.ThumbDown, null) },
                )
                FilterChip(
                    colors = activeChipColors(),
                    selected = audioOnly,
                    onClick = {
                        audioOnly = !audioOnly
                        PlayerConnection.setAudioOnly(audioOnly)
                    },
                    label = { Text("Audio only") },
                    leadingIcon = { Icon(Icons.Default.Headphones, null) },
                )
                Box {
                    FilterChip(
                        colors = activeChipColors(),
                        selected = false,
                        onClick = { showQuality = true },
                        label = { Text(if (maxHeight <= 0) "Auto quality" else "${maxHeight}p max") },
                        leadingIcon = { Icon(Icons.Default.HighQuality, null) },
                    )
                    DropdownMenu(expanded = showQuality, onDismissRequest = { showQuality = false }) {
                        Settings.heightChoices.forEach { h ->
                            DropdownMenuItem(
                                text = { Text(if (h <= 0) "Auto (recommended)" else "${h}p") },
                                onClick = {
                                    showQuality = false
                                    maxHeight = h
                                    PlayerConnection.updateQualityCap(h)
                                },
                            )
                        }
                    }
                }
                SpeedChip()
                SleepTimerChip()
                // Phone -> TV handoff through the home server.
                if (Settings.serverConfigured) {
                    var showTvs by remember { mutableStateOf(false) }
                    FilterChip(
                        colors = activeChipColors(),
                        selected = false,
                        onClick = { showTvs = true },
                        label = { Text("Watch on…") },
                        leadingIcon = { Icon(Icons.Default.Cast, null) },
                    )
                    if (showTvs) PlayOnTvSheet(info.url, info.title, info.uploader, info.thumbnail,
                        onDismiss = { showTvs = false })
                }
                // My playlists (both builds): save this video to one of the profile's own playlists.
                run {
                    var showSave by remember { mutableStateOf(false) }
                    val mine by app.bipplay.data.MyPlaylistStore.playlists.collectAsState()
                    val saved = mine.any { it.contains(info.url) }
                    FilterChip(
                        colors = activeChipColors(),
                        selected = saved,
                        onClick = { showSave = true },
                        label = { Text(if (saved) "Saved" else "Save") },
                        leadingIcon = { Icon(Icons.Default.LibraryAdd, null) },
                    )
                    if (showSave) SaveToPlaylistDialog(
                        VideoItem(info.url, info.title, info.uploader, info.uploaderUrl, info.thumbnail, info.durationSec,
                            info.views, null, null),
                        onDismiss = { showSave = false },
                    )
                }
                // The family's own videos ("Our videos"): stream only, never sent outside the family.
                val ours = info.origin?.source == app.bipplay.sources.SourceId.OURS
                if (!ours) FilterChip(
                    colors = activeChipColors(),
                    selected = false,
                    onClick = { showDownload = true },
                    label = { Text("Download") },
                    leadingIcon = { Icon(Icons.Default.Download, null) },
                )
                if (!ours) FilterChip(
                    colors = activeChipColors(),
                    selected = false,
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, info.url)
                        context.startActivity(Intent.createChooser(send, "Share"))
                    },
                    label = { Text("Share") },
                    leadingIcon = { Icon(Icons.Default.Share, null) },
                )
            }
        }
        item {
            val description = info.description
            if (description.isNotBlank()) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (showDescription) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDescription = !showDescription }
                        .padding(12.dp),
                )
            }
            HorizontalDivider()
        }
        items(info.related) { video ->
            VideoRowWithMenu(
                video,
                onClick = { openVideo(video.url) },
            )
        }
    }

    if (showDownload) {
        DownloadDialog(info) { showDownload = false }
    }
}

@Composable
fun SubscribeButton(subscribed: Boolean, onClick: () -> Unit) {
    if (subscribed) {
        OutlinedButton(onClick = onClick) { Text("Subscribed") }
    } else {
        Button(onClick = onClick) { Text("Subscribe") }
    }
}

@Composable
private fun DownloadDialog(info: Resolved, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val videoOptions = remember(info) { StreamPicker.mp4VideoOptions(info).map { it.height } }
    // Android 9 (Fire OS 7) writes Download/BipPlay directly and needs storage access.
    val storage = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(Unit) {
        val permission = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (android.os.Build.VERSION.SDK_INT < 29 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, permission) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) storage.launch(permission)
    }
    val origin = info.origin
    if (origin != null) {
        // A legal source: its own files, only when it allows downloads, kept with its credits.
        val options = remember(info) { sourceDownloadOptions(info) }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Download") },
            text = {
                Column {
                    if (options.isEmpty()) {
                        Text(origin.note ?: "${origin.source.label} doesn't allow downloads of this item.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    options.forEach { o ->
                        TextButton(onClick = {
                            DownloadManager.enqueue(context, info.url, info.title, o.kind, o.height)
                            onDismiss()
                        }) { Text(o.label) }
                    }
                    Text("Licence: ${origin.licence.name}. The credits are saved next to the file.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download") },
        text = {
            Column {
                TextButton(onClick = {
                    DownloadManager.enqueue(context, info.url, info.title, DownloadKind.AUDIO, null)
                    onDismiss()
                }) { Text("Audio only (M4A)") }
                videoOptions.forEach { h ->
                    TextButton(onClick = {
                        DownloadManager.enqueue(context, info.url, info.title, DownloadKind.VIDEO, h)
                        onDismiss()
                    }) { Text("Video ${h}p (MP4)") }
                }
                if (videoOptions.isEmpty()) {
                    Text(
                        "No MP4 video available for this one — audio only.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
