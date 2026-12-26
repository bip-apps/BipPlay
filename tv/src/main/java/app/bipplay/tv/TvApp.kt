package app.bipplay.tv

import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import app.bipplay.ui.BipMoments
import app.bipplay.ui.MomentPick
import app.bipplay.ui.bipThumbnail
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected as semanticSelected
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.ui.PlayerView
import androidx.media3.common.Player
import app.bipplay.player.TvSeekPolicy
import coil3.compose.AsyncImage
import app.bipplay.ui.EmptyMessage
import app.bipplay.ui.ErrorMessage
import app.bipplay.ui.FeedViewModel
import app.bipplay.ui.ForYouViewModel
import app.bipplay.ui.InterestPickerScreen
import app.bipplay.ui.Loading
import app.bipplay.ui.SettingsScreen
import app.bipplay.ui.WhoIsWatching
import app.bipplay.ui.ProfileAvatar
import app.bipplay.ui.KidLockScreen
import app.bipplay.ui.FamilyScreen
import app.bipplay.data.Profiles
import app.bipplay.ui.VideoViewModel
import app.bipplay.ui.formatDuration
import app.bipplay.ui.friendly
import app.bipplay.data.HistoryStore
import app.bipplay.data.InterestStore
import app.bipplay.data.LikeStore
import app.bipplay.data.Recommendation
import app.bipplay.data.Recommender
import app.bipplay.data.RecEvents
import app.bipplay.data.ResultItem
import app.bipplay.data.SubscriptionStore
import app.bipplay.data.VideoItem
import app.bipplay.data.Settings
import app.bipplay.data.SearchHistoryStore
import app.bipplay.data.ServerClient
import app.bipplay.data.YouTube
import app.bipplay.data.withoutShortsIfHidden
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException

private enum class TvSection(val label: String, val icon: ImageVector) {
    FOR_YOU("For you", Icons.Default.Home),
    FOLLOWING("Following", Icons.Default.Subscriptions),
    SEARCH("Search", Icons.Default.Search),
    LIBRARY("Library", Icons.Default.VideoLibrary),
    INTERESTS("My interests", Icons.Default.Favorite),
    SETTINGS("Settings", Icons.Default.Settings),
    FAMILY("Family", Icons.Default.Favorite),
}

/**
 * The TV interface: a left menu and rows of large cards, all driven by the remote
 * (arrows + OK + Back). Same engines, player, sync, likes and "For you" as the phone.
 */
@Composable
fun TvApp() {
    var section by rememberSaveable { mutableStateOf(TvSection.FOR_YOU) }
    var playing by rememberSaveable { mutableStateOf<String?>(null) }
    val play: (String) -> Unit = { playing = it }

    // Family: the TV is shared, so it asks "Who's watching?" when it opens (if there are several).
    val me by Profiles.current.collectAsState()
    val everyone by Profiles.all.collectAsState()
    // An in-memory return target belongs to this profile and section only.
    val browseReturn = remember(me.id, section) { TvBrowseReturn() }
    val activeBrowseReturn by rememberUpdatedState(browseReturn)
    var picking by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) { Profiles.refresh() }
    val askAgain by TvWho.ask.collectAsState()
    LaunchedEffect(askAgain) { if (askAgain > 0) { picking = true; playing = null } }
    val kidLock by Profiles.kidLock.collectAsState()
    LaunchedEffect(picking, kidLock) { if (picking || kidLock != null) browseReturn.target = null }
    kidLock?.let { reason ->
        KidLockScreen(reason)
        return
    }
    // The parent PIN when something parental asks for it (a TV is shared: always the PIN, no session).
    app.bipplay.ui.ParentGateHost()
    // Bip says hello when the TV opens BipPlay (once a day: good morning…; later: "continue your video?").
    val history by HistoryStore.history.collectAsState()
    LaunchedEffect(picking, me.id) {
        if (picking && everyone.size > 1) return@LaunchedEffect
        kotlinx.coroutines.delay(1_500)
        val unfinished = history.firstOrNull { it.durationMs > 0 && it.positionMs in 10_000..(it.durationMs * 9 / 10) }
        if (!app.bipplay.ui.Bip.greetToday() && unfinished != null) app.bipplay.ui.Bip.continueVideo(unfinished.title)
    }
    // "Continue here?": the video this profile was just watching on a phone or the other TV.
    var resume by remember { mutableStateOf<app.bipplay.data.RemoteLast?>(null) }
    LaunchedEffect(picking, me.id) {
        if (!picking || everyone.size <= 1) resume = app.bipplay.data.RemoteLink.last()
    }
    resume?.let { r ->
        if (playing == null) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { resume = null },
                title = { Text("Continue watching?") },
                text = { Text("“${r.playback.title}” from ${r.deviceName}, at ${clockText(r.playback.positionMs)}") },
                confirmButton = {
                    Button(onClick = {
                        val p = r.playback
                        TvPlaybackContext.video = VideoItem(url = p.url, title = p.title, uploader = p.uploader,
                            uploaderUrl = null, thumbnail = p.thumbnail, durationSec = p.durationMs / 1000, views = -1,
                            uploadedText = null, uploadedEpochMs = null)
                        app.bipplay.data.RemoteLink.startAt(p.url, p.positionMs)
                        resume = null
                        browseReturn.target = null
                        playing = p.url
                    }) { Text("Continue here") }
                },
                dismissButton = { TextButton(onClick = { resume = null }) { Text("Not now") } },
            )
        }
    }
    // A brand-new TV: "How will you use it?" once (never on a TV the home server set up).
    var welcome by rememberSaveable {
        mutableStateOf(!Settings.tourSeen && !Settings.serverConfigured && !Profiles.chosenOnThisDevice)
    }
    var joinFromWelcome by remember { mutableStateOf(false) }
    if (joinFromWelcome) app.bipplay.ui.JoinCircleDialog(onDismiss = { joinFromWelcome = false })
    if (welcome) {
        TvWelcome { pick ->
            Settings.tourSeen = true
            welcome = false
            when (pick) {
                TvStart.JUST_ME -> section = TvSection.INTERESTS
                TvStart.JOIN_FAMILY -> joinFromWelcome = true
                TvStart.KIDS -> section = TvSection.FAMILY
                null -> {}
            }
        }
        return
    }
    if (picking && (everyone.size > 1 || everyone.any { it.hasPin })) {
        WhoIsWatching(
            onDone = { picking = false; section = TvSection.FOR_YOU; playing = null },
            onSettings = { picking = false; section = TvSection.SETTINGS; playing = null },
            onAddProfile = { picking = false; section = TvSection.FAMILY; playing = null },
        )
        return
    }

    TvUpdateHost()

    // A phone sent a video here ("Play on TV"), or typed text for the search box.
    LaunchedEffect(Unit) {
        TvRemote.playRequest.collect { r ->
            if (r == null) return@collect
            activeBrowseReturn.target = null
            TvPlaybackContext.video = r.video
            picking = false
            playing = r.video.url
            TvRemote.playRequest.value = null
        }
    }
    val remoteText by TvRemote.searchText.collectAsState()
    LaunchedEffect(remoteText) {
        if (remoteText == null) return@LaunchedEffect
        playing = null; section = TvSection.SEARCH          // kids too: the server keeps it kids-only
    }

    val url = playing
    if (url != null) {
        Box(Modifier.fillMaxSize()) {
            TvPlayer(url, onClose = { playing = null }, onRelated = play)
            // Bip pops in for a moment only (five minutes left, a star), never for long over the video.
            val bipOverVideo by app.bipplay.ui.Bip.overVideo.collectAsState()
            if (bipOverVideo) app.bipplay.ui.BipCompanion(Modifier.align(Alignment.TopEnd).padding(24.dp), size = 120, tv = true)
        }
        return
    }

    val contentFocus = remember { FocusRequester() }
    var enterContent by remember { mutableStateOf(false) }
    // "help" while Settings was opened by "Check everything"; back to normal once you leave Settings.
    var settingsStart by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(section) { if (section != TvSection.SETTINGS) settingsStart = null }
    LaunchedEffect(section, enterContent) {
        if (enterContent) {
            runCatching { contentFocus.requestFocus() }
            enterContent = false
        }
    }
    val menuFocus = remember { TvSection.entries.associateWith { FocusRequester() } }
    val firstItem = menuFocus.getValue(TvSection.FOR_YOU)
    val hidden = if (me.isKid) setOf(TvSection.SETTINGS, TvSection.INTERESTS, TvSection.FAMILY) else emptySet()
    // Safe fallback: the selected menu item, not always the first menu.
    LaunchedEffect(Unit) {
        runCatching { menuFocus.getValue(if (section in hidden) TvSection.FOR_YOU else section).requestFocus() }
    }

    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            Modifier.width(230.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "BipPlay",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 28.dp, bottom = 18.dp),
            )
            // Kids don't get Settings, interests or family management.
            TvSection.entries.filter { it !in hidden }.forEach { s ->
                TvMenuItem(
                    s.label, s.icon, selected = s == section,
                    onFocus = { browseReturn.target = null; section = s; enterContent = true },
                    modifier = Modifier.focusRequester(menuFocus.getValue(s)),
                )
            }
            Spacer(Modifier.weight(1f))
            // Who is watching now; OK switches profile (a parent PIN is asked to leave a kid profile).
            var meFocused by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (meFocused) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .onFocusChanged { meFocused = it.isFocused }
                    .clickable { picking = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(me, 36.dp)
                Spacer(Modifier.width(12.dp))
                Text(me.name, color = if (meFocused) Color.Black else Color.White, maxLines = 1)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().focusRequester(contentFocus).focusGroup()) {
            // Bip in the top corner (not focusable: the remote never lands on him).
            app.bipplay.ui.BipCompanion(Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 24.dp).zIndex(2f),
                size = 120, tv = true)
            // "Check everything" on a problem screen: Settings → Help & check-up, checking right away.
            androidx.compose.runtime.CompositionLocalProvider(LocalTvBrowseReturn provides browseReturn, app.bipplay.ui.LocalCheckEverything provides {
                settingsStart = "help"; section = TvSection.SETTINGS; enterContent = true
            }) {
            when (section) {
                TvSection.FOR_YOU -> TvForYou(play, openInterests = { section = TvSection.INTERESTS; enterContent = true })
                TvSection.FOLLOWING -> TvFollowing(play)
                // Keyed by profile: each person's own searches, nothing left over from the last one.
                TvSection.SEARCH -> androidx.compose.runtime.key(me.id) { TvSearch(play, onMenu = { firstItem.requestFocus() }) }
                TvSection.LIBRARY -> TvLibrary(play)
                TvSection.INTERESTS -> InterestPickerScreen(onDone = { section = TvSection.FOR_YOU; enterContent = true }, tvMode = true)
                TvSection.SETTINGS -> androidx.compose.runtime.key(settingsStart) {
                    SettingsScreen(openFamily = { section = TvSection.FAMILY; enterContent = true }, start = settingsStart)
                }
                TvSection.FAMILY -> FamilyScreen()
            }
            }
        }
    }
}

/** Arrows browse the menu; OK opens a section and moves focus into its controls. */
@Composable
private fun TvMenuItem(label: String, icon: ImageVector, selected: Boolean, onFocus: () -> Unit, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(
                when {
                    selected -> MaterialTheme.colorScheme.primary
                    focused -> MaterialTheme.colorScheme.surfaceContainerHigh
                    else -> Color.Transparent
                },
            )
            .border(3.dp, if (focused) TvFocusRing else Color.Transparent, MaterialTheme.shapes.medium)
            .semantics { semanticSelected = selected }
            .onFocusChanged { focused = it.isFocused }
            .clickable { onFocus() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(14.dp))
        Text(label, color = tint, style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Normal)
    }
}

internal object TvPlaybackContext { var video: VideoItem? = null }

/** Where the remote is: a thick bright ring with a dark gap, visible on any thumbnail (owner, 2026-11-30:
 *  "sometimes I cannot see which one is selected"). Same in BipPic on the TV. */
internal val TvFocusRing = app.bipplay.ui.BipColors.RemoteFocus

/** A large video card that grows and gets a bright ring when the remote selects it. */
@Composable
private fun TvVideoCard(
    video: VideoItem,
    onClick: () -> Unit,
    subtitle: String? = null,
    progress: Float? = null,
    width: androidx.compose.ui.unit.Dp = 300.dp,
    focusModifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val focusScale by animateFloatAsState(if (focused) 1.07f else 1f, tween(170), label = "tvCardFocus")
    Column(
        Modifier
            .width(width)
            .scale(focusScale)
            .zIndex(if (focused) 1f else 0f)
            .then(focusModifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable { TvPlaybackContext.video = video; onClick() }
            .padding(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .shadow(if (focused) 18.dp else 0.dp, RoundedCornerShape(13.dp))
                .background(MaterialTheme.colorScheme.background, RoundedCornerShape(13.dp))
                .border(4.dp, if (focused) TvFocusRing else Color.Transparent, RoundedCornerShape(13.dp))
                .padding(4.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black),
        ) {
            AsyncImage(
                model = bipThumbnail(video.thumbnail), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
            if (video.durationSec > 0) {
                Text(
                    formatDuration(video.durationSec),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .background(Color(0xDD10172B), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (progress != null && progress > 0f) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            video.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
            color = if (focused) Color.White else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
        )
        Text(
            subtitle ?: listOfNotNull(video.uploader.ifBlank { null }, app.bipplay.sources.Sources.label(video.source))
                .joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = if (subtitle != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        video.uploadLabel()?.let { label -> Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp)) }
    }
}

/** "Nov 15, 2026 · 3 days ago" when the date is known; null (no line) otherwise. */
private fun VideoItem.uploadLabel(): String? = uploadedEpochMs?.takeIf { it > 0 }?.let {
    java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.getDefault()).format(java.util.Date(it)) +
        (app.bipplay.data.relativeAge(it)?.let { age -> " · $age" } ?: "")
} ?: uploadedText?.takeIf { it.isNotBlank() }

private data class TvShelf(
    val title: String,
    val videos: List<VideoItem>,
    val progress: Map<String, Float> = emptyMap(),
    /** Recommendations: report shown / opened to the home server's ranking model. */
    val tracked: Boolean = false,
    val emptyMessage: String? = null,
)

private data class TvReturnTarget(val shelf: String, val url: String)
private class TvBrowseReturn {
    var target by mutableStateOf<TvReturnTarget?>(null)
}
private val LocalTvBrowseReturn = staticCompositionLocalOf<TvBrowseReturn?> { null }

@Composable
private fun TvShelves(shelves: List<TvShelf>, play: (String) -> Unit, header: (@Composable () -> Unit)? = null) {
    val returnState = LocalTvBrowseReturn.current
    val target = returnState?.target
    val visibleShelves = shelves.filter { it.videos.isNotEmpty() || it.emptyMessage != null }
    val targetRow = if (target == null) -1 else visibleShelves.indexOfFirst {
        it.title == target.shelf && it.videos.any { video -> video.url == target.url }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(target, targetRow, header != null) {
        if (target != null) {
            // Never resurrect a removed/filtered video or jump to a different one.
            if (targetRow < 0) returnState?.target = null
            else listState.scrollToItem(targetRow + if (header != null) 1 else 0)
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(top = 24.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        if (header != null) item { header() }
        items(visibleShelves, key = { it.title }) { shelf ->
            val rowState = rememberLazyListState()
            val targetIndex = if (target != null && target.shelf == shelf.title) shelf.videos.indexOfFirst { it.url == target.url } else -1
            LaunchedEffect(target, targetIndex) {
                if (targetIndex >= 0) rowState.scrollToItem(targetIndex)
            }
            Column {
                Text(
                    shelf.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 36.dp, bottom = 8.dp),
                )
                if (shelf.videos.isEmpty()) Text(shelf.emptyMessage ?: "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 36.dp))
                LazyRow(
                    state = rowState,
                    contentPadding = PaddingValues(horizontal = 30.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(shelf.videos, key = { it.url }) { v ->
                        if (shelf.tracked) LaunchedEffect(v.url) { RecEvents.shown(v.url) }
                        val restore = target != null && target.shelf == shelf.title && target.url == v.url
                        val requester = remember { FocusRequester() }
                        if (restore) LaunchedEffect(target) {
                            // Both lazy containers must place the card before requesting TV focus.
                            withFrameNanos { }
                            withFrameNanos { }
                            if (returnState?.target == target) {
                                runCatching { requester.requestFocus() }
                                returnState?.target = null
                            }
                        }
                        TvVideoCard(v, onClick = {
                            returnState?.target = TvReturnTarget(shelf.title, v.url)
                            if (shelf.tracked) RecEvents.opened(v.url)
                            play(v.url)
                        }, progress = shelf.progress[v.url],
                            focusModifier = if (restore) Modifier.focusRequester(requester) else Modifier)
                    }
                }
            }
        }
    }
}

/** History items started but not finished, newest first. */
@Composable
private fun continueWatching(): TvShelf {
    val history by HistoryStore.history.collectAsState()
    val partial = history.filter { it.durationMs > 0 && it.positionMs in 10_000..(it.durationMs * 9 / 10) }.take(20)
    return TvShelf(
        "Continue watching",
        partial.map {
            VideoItem(it.url, it.title, it.uploader, null, it.thumbnail, it.durationMs / 1000, -1, null, null)
        },
        partial.associate { it.url to (it.positionMs.toFloat() / it.durationMs) },
    )
}

@Composable
private fun TvForYou(play: (String) -> Unit, openInterests: () -> Unit, vm: ForYouViewModel = viewModel()) {
    val interests by InterestStore.state.collectAsState()
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val urls = subs.map { it.url }
    val history by HistoryStore.history.collectAsState()
    val me by Profiles.current.collectAsState()
    LaunchedEffect(me.id) {
        while (true) { vm.refreshEpisodes(); delay(120_000) }
    }
    val cards = remember(history, vm.continueItems) { app.bipplay.ui.HomeShelf.resumeCards(history, vm.continueItems) }
    val ready = remember(history, vm.continueItems) { app.bipplay.ui.HomeShelf.episodeCards(history, vm.continueItems, true) }
    val possible = remember(history, vm.continueItems) { app.bipplay.ui.HomeShelf.episodeCards(history, vm.continueItems, false) }
    fun shelf(title: String, cards: List<app.bipplay.ui.ShelfCard>) = TvShelf(title, cards.map { c ->
        VideoItem(c.url, c.title, c.label, null, c.thumbnail, 0, -1, null, null)
    }, cards.associate { it.url to (it.progress ?: 0f) })
    val episodeShelves = listOf(shelf("Continue watching", cards), shelf("Your next episode is here", ready),
        shelf("Possible next episodes · check the channel", possible))
    val watched = TvShelf("Recently watched", history.take(20).map {
        VideoItem(it.url, it.title, it.uploader, null, it.thumbnail, it.durationMs / 1000, -1, null, null)
    }, history.associate { it.url to if (it.durationMs > 0) (it.positionMs.toFloat() / it.durationMs).coerceIn(0f, 1f) else 0f }, emptyMessage = "Watch a video and it will appear here.")
    var popular by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    LaunchedEffect(vm.recs) {
        popular = if (Settings.serverConfigured) withContext(Dispatchers.IO) {
            runCatching { ServerClient.popularInterests() }.getOrDefault(emptyList())
        } else emptyList()
    }
    if (interests.subtopics.isEmpty() && interests.custom.isEmpty() && !Settings.serverConfigured) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("Your own recommendations", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text("Tell BipPlay what you like and it builds a feed for you.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Button(onClick = openInterests) { Text("Choose what I like") }
        }
        return
    }
    val key = Triple(interests.subtopics, interests.custom, interests.languages)
    LaunchedEffect(me.id, key, urls) { vm.refreshIfNeeded(key to urls, urls) }
    val moment: @Composable () -> Unit = {
        if (!me.isKid && !me.isGuest) BipMoments(me.id,
            vm.recs.map { MomentPick(it.video, it.reason) }, vm.continueItems,
            history.filter { it.durationMs > 0 && it.positionMs >= it.durationMs * .9 }.map { it.url }.toSet(),
            openVideo = { TvPlaybackContext.video = it; play(it.url) },
            modifier = Modifier.padding(horizontal = 36.dp).widthIn(max = 740.dp))
    }
    if (vm.recs.isEmpty()) {
        TvShelves(episodeShelves + listOf(watched,
            TvShelf("Suggested for you", emptyList(), emptyMessage = if (vm.loading) "Preparing your suggestions…" else vm.error ?: "Add more interests to find videos."),
            TvShelf("Popular in your interests · last 30 days", popular, emptyMessage = "Waiting for recent videos with verified dates and view counts.")),
            play, header = {
                TvGreeting()
                moment()
                if (vm.error != null) Button(onClick = { vm.refresh(key to urls, urls) },
                    modifier = Modifier.padding(horizontal = 36.dp)) { Text("Retry suggestions") }
            })
        return
    }
    // "Top picks", then one row per reason ("Because you like Space", "New from …").
    val recs = vm.recs.filter { r -> listOf(r.video).withoutShortsIfHidden().isNotEmpty() }
    val byReason = recs.drop(15).groupBy(Recommendation::reason).entries
        .sortedByDescending { it.value.size }.take(8)
        .map { (reason, list) -> TvShelf(reason, list.map { it.video }.take(20), tracked = true) }
    // Series autopilot first, then picks, then mood shelves (😌 Chill, 🎓 Learn, ...).
    val shelves by Recommender.moodShelves.collectAsState()
    val byUrl = recs.associateBy { it.video.url }
    val moods = shelves.map { s -> TvShelf(s.title, s.urls.mapNotNull { byUrl[it]?.video }.take(20), tracked = true) }
    // Free & open to watch (NASA, Blender films, Archive, Commons, PeerTube), with source and licence.
    var free by remember(me.id) { mutableStateOf<List<app.bipplay.ui.ShelfCard>>(emptyList()) }
    LaunchedEffect(me.id) { free = app.bipplay.ui.FreeAndOpen.cards(me.isKid, me.id) }
    val freeShelf = TvShelf("Free & open to watch", free.map { c ->
        VideoItem(c.url, c.title, c.label, null, c.thumbnail, 0, -1, null, null)
    })
    TvShelves(episodeShelves + listOf(TvShelf("Suggested for you", recs.take(15).map { it.video }, tracked = true, emptyMessage = "Preparing your suggestions…")) +
        listOf(freeShelf) + moods + listOf(watched,
        TvShelf("Popular in your interests · last 30 days", popular.withoutShortsIfHidden(), emptyMessage = "Waiting for recent videos with verified dates and view counts.")) + byReason, play,
        header = { TvGreeting(); moment() })
}

@Composable
private fun TvFollowing(play: (String) -> Unit, vm: FeedViewModel = viewModel()) {
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val urls = subs.map { it.url }
    LaunchedEffect(urls) { vm.refreshIfNeeded(urls) }
    when {
        subs.isEmpty() -> EmptyMessage("No subscriptions yet. Subscribe on your phone: they sync through your home server.")
        vm.videos.isEmpty() && vm.refreshing -> Loading()
        else -> {
            val videos = vm.videos.withoutShortsIfHidden()
            TvShelves(
                listOf(TvShelf("Latest", videos.take(20))) +
                    videos.drop(20).groupBy { it.uploader }.entries.take(10)
                        .map { (channel, list) -> TvShelf(channel, list) },
                play,
            )
        }
    }
}

/**
 * Each profile's search (typed text and results), kept outside the search screen: opening a video
 * replaces the whole TV screen, and Back must find the results again (owner, 2026-11-30).
 */
private object TvSearchMemory {
    class Memory {
        val query = mutableStateOf("")
        val results = mutableStateOf<List<VideoItem>>(emptyList())
        val editing = mutableStateOf(true)
        val newest = mutableStateOf(false)
    }
    private val byProfile = HashMap<String, Memory>()
    fun of(profile: String) = byProfile.getOrPut(profile) { Memory() }
}

@Composable
private fun TvSearch(play: (String) -> Unit, onMenu: () -> Unit) {
    val memory = remember(Profiles.currentId) { TvSearchMemory.of(Profiles.currentId) }
    var query by memory.query
    // Bip has an idea for a kid who hasn't typed anything yet.
    LaunchedEffect(Unit) { delay(3_500); if (query.isBlank()) app.bipplay.ui.Bip.suggest(null) }
    var results by memory.results
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var suggestionsVisible by remember { mutableStateOf(true) }
    var editing by memory.editing
    val context = LocalContext.current
    // Each profile's searches are its own (a Guest's are never kept). Before 0.13 one list was
    // shared by everyone on the TV: it is dropped, since nobody knows whose searches it holds.
    val profileName = Profiles.current.value.name
    val keepSearches = Settings.keepHistory && SearchHistoryStore.saving
    val historyKey = "queries-" + Profiles.currentId
    val searchPrefs = remember {
        context.getSharedPreferences("tv-search-history", 0).also { it.edit().remove("queries").apply() }
    }
    // Searches before 0.23 were in the TV's own list: moved once into the profile's search history.
    LaunchedEffect(Unit) {
        searchPrefs.getString(historyKey, null)?.let { json ->
            runCatching { val arr = org.json.JSONArray(json); (0 until arr.length()).map { arr.getString(it) } }
                .onSuccess { SearchHistoryStore.importOlder(it) }
            searchPrefs.edit().remove(historyKey).apply()
        }
    }
    val savedSearches by SearchHistoryStore.entries.collectAsState()
    val recent = savedSearches.map { it.query }
    var historyMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var newest by memory.newest
    LaunchedEffect(Unit) {
        // The home server's list for this profile (other TVs), as before: added to this TV's.
        if (keepSearches && Settings.serverConfigured) {
            runCatching { withContext(Dispatchers.IO) { ServerClient.searchHistory() } }
                .onSuccess { SearchHistoryStore.importOlder(it) }
        }
    }
    // Voice search with the remote's microphone (when the TV has a speech recogniser).
    val voiceAvailable = remember { app.bipplay.ui.LocalSearch.voiceAvailable(context) }
    var voiceText by remember { mutableStateOf<String?>(null) }
    val voice = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) voiceText = app.bipplay.ui.LocalSearch.voiceResult(result.data)
    }
    fun listen() { if (voiceAvailable) runCatching { voice.launch(app.bipplay.ui.LocalSearch.voiceIntent()) } }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val searchButton = remember { FocusRequester() }
    val keyboardStart = remember { FocusRequester() }
    LaunchedEffect(editing) {
        keyboard?.hide()
        runCatching { if (editing) keyboardStart.requestFocus() else searchButton.requestFocus() }
    }
    val scope = rememberCoroutineScope()
    val remoteText by TvRemote.searchText.collectAsState()

    // Debounce typing; a cancelled/old request must never replace a newer query's hints.
    LaunchedEffect(query, suggestionsVisible, recent) {
        suggestions = emptyList()
        if (!suggestionsVisible) return@LaunchedEffect
        val typed = query.trim()
        if (typed.isBlank()) {
            // Kids: ideas to start with (they search everything; the home server keeps it for kids).
            suggestions = if (Profiles.isKid) (recent.take(8) + kidIdeas()).distinctBy { it.lowercase() } else recent.take(100)
            return@LaunchedEffect
        }
        // This TV's own lists only: nothing is sent while typing (owner, 2026-12-03).
        val mine = app.bipplay.data.SearchSuggest.suggest(typed, recent, limit = 6).map { it.text }
        val interests = InterestStore.state.value.custom
            .filter { app.bipplay.data.SearchSuggest.matchOf(it, typed) != null && !it.equals(typed, ignoreCase = true) }
        suggestions = (mine + interests).distinctBy { it.lowercase() }.take(6)
    }

    fun run(requested: String = query) {
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        searchButton.requestFocus()
        val searched = requested.trim()
        if (searched.isBlank()) return
        editing = false
        suggestionsVisible = false
        suggestions = emptyList()
        query = searched
        if (keepSearches) {
            SearchHistoryStore.record(searched)
            scope.launch(Dispatchers.IO) { runCatching { if (Settings.serverConfigured) ServerClient.recordSearch(searched) } }
        }
        searchJob?.cancel()
        loading = true
        error = null
        app.bipplay.ui.Bip.searching()
        searchJob = scope.launch {
            try {
                var held = 0
                // The legal sources (docs/SOURCES.md), searched alongside YouTube, kids rules applied.
                val fromSources = if (newest) null else scope.async(Dispatchers.IO) {
                    runCatching { app.bipplay.data.UnifiedSearch.sourceVideos(searched) }.getOrDefault(emptyList())
                }
                val youtube = if (Settings.serverConfigured) withContext(Dispatchers.IO) {
                    // Held-back videos (Ask a parent) are for the phone, where their picture is blurred.
                    val all = ServerClient.search(searched, if (newest) "newest" else "relevance")
                        .filterIsInstance<ResultItem.Video>().map { it.item }
                    held = all.count { it.held }
                    all.filterNot { it.held }
                } else YouTube.search(searched).items.filterIsInstance<ResultItem.Video>().map { it.item }
                val videos = app.bipplay.data.UnifiedSearch.merge(youtube, fromSources?.await().orEmpty())
                results = (if (newest) videos.sortedByDescending { it.uploadedEpochMs ?: Long.MIN_VALUE } else videos)
                    .withoutShortsIfHidden()
                app.bipplay.ui.Bip.found(searched, results.size + held, held)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.friendly()
                // A kid's search for something not for kids: Bip shakes his head and says so.
                if (Profiles.isKid && (failure is app.bipplay.data.KidsGuard.NotForKids ||
                        (failure is ServerClient.ServerException && !failure.askParent &&
                            failure.message.orEmpty().contains("something else")))) app.bipplay.ui.Bip.refused()
                else app.bipplay.ui.Bip.react(app.bipplay.ui.Bip.Move.IDLE)
            } finally {
                loading = false
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear $profileName's search history?") },
        text = { Text("This removes $profileName's saved searches from this TV and the home server. Other profiles and watch history stay unchanged.") },
        confirmButton = {
            Button(onClick = {
                confirmClear = false
                // A kid's searches: only a parent clears them (the PIN, always, on a TV).
                app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.MEDIUM,
                    "Clearing $profileName's searches needs a parent") {
                    scope.launch {
                        val cleared = runCatching {
                            if (Settings.serverConfigured) withContext(Dispatchers.IO) { ServerClient.clearSearchHistory() }
                        }
                        if (cleared.isSuccess) {
                            SearchHistoryStore.clearAll(parentOk = true); suggestions = emptyList()
                            historyMessage = "Search history cleared."
                        } else historyMessage = "Could not clear server history. Please try again."
                    }
                }
            }) { Text("Clear search history") }
        },
        dismissButton = { Button(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
    fun edit(value: String) {
        query = value.take(200)
        suggestionsVisible = true
    }
    // Spoken into the remote: search it right away.
    LaunchedEffect(voiceText) {
        val text = voiceText ?: return@LaunchedEffect
        voiceText = null
        run(text)
    }
    // Text typed on a phone: search it right away.
    LaunchedEffect(remoteText) {
        val text = remoteText ?: return@LaunchedEffect
        TvRemote.searchText.value = null
        run(text)
    }
    BackHandler(enabled = editing) {
        editing = false
        keyboard?.hide()
        searchButton.requestFocus()
    }
    if (editing) {
        // Fire TV's fullscreen IME covers app content. Never open it here: keep our
        // remote keyboard and suggestions in the same ordinary layout.
        Column(
            Modifier.fillMaxSize().padding(24.dp)
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    if (key.action != android.view.KeyEvent.ACTION_DOWN) false
                    else when (key.keyCode) {
                        // The remote's microphone / search button.
                        android.view.KeyEvent.KEYCODE_SEARCH, android.view.KeyEvent.KEYCODE_VOICE_ASSIST ->
                            if (voiceAvailable) { listen(); true } else false
                        android.view.KeyEvent.KEYCODE_DEL -> { edit(query.dropLast(1)); true }
                        android.view.KeyEvent.KEYCODE_ENTER -> { run(); true }
                        else -> {
                            val char = key.unicodeChar
                            if (char >= 32 && char != 127) {
                                edit(query + char.toChar())
                                true
                            } else false
                        }
                    }
                },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Search", style = MaterialTheme.typography.headlineMedium)
            Text(
                query.ifBlank { "Choose letters below" },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
                    .padding(12.dp),
            )
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("qwertyuiop", "asdfghjkl", "zxcvbnm", "1234567890").forEach { letters ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            letters.forEach { letter ->
                                TvKeyboardKey(letter.toString(), { edit(query + letter) }, Modifier.weight(1f)
                                    .then(if (letter == 'q') Modifier.focusRequester(keyboardStart) else Modifier))
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TvKeyboardKey("Space", { edit(query + " ") }, Modifier.weight(1f))
                        TvKeyboardKey("Delete", { edit(query.dropLast(1)) }, Modifier.weight(1f))
                        TvKeyboardKey("Clear", { edit("") }, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TvKeyboardKey("é", { edit(query + "é") }, Modifier.weight(1f))
                        TvKeyboardKey("è", { edit(query + "è") }, Modifier.weight(1f))
                        TvKeyboardKey("ê", { edit(query + "ê") }, Modifier.weight(1f))
                        TvKeyboardKey("à", { edit(query + "à") }, Modifier.weight(1f))
                        TvKeyboardKey("ç", { edit(query + "ç") }, Modifier.weight(1f))
                        TvKeyboardKey("ɛ", { edit(query + "ɛ") }, Modifier.weight(1f))
                        TvKeyboardKey("ɣ", { edit(query + "ɣ") }, Modifier.weight(1f))
                        TvKeyboardKey("'", { edit(query + "'") }, Modifier.weight(1f))
                        TvKeyboardKey("-", { edit(query + "-") }, Modifier.weight(1f))
                    }
                    Button(onClick = { run() }, modifier = Modifier.fillMaxWidth().focusRequester(searchButton)) {
                        Text("Search")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (voiceAvailable) Button(onClick = { listen() }, modifier = Modifier.weight(1f)) { Text("🎤 Speak") }
                        Button(onClick = { query = ""; suggestionsVisible = true }, modifier = Modifier.weight(1f)) { Text("History") }
                        Button(onClick = { confirmClear = true }, modifier = Modifier.weight(1f)) { Text("Clear") }
                        Button(onClick = {
                            editing = false; keyboard?.hide(); focusManager.clearFocus(force = true); onMenu()
                        }, modifier = Modifier.weight(1f)) { Text("Menu") }
                    }
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item {
                        historyMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Text(if (query.isBlank()) (if (Profiles.isKid) "Ideas for you" else "Recent searches") else "Suggested searches",
                            style = MaterialTheme.typography.titleMedium)
                        Text("Right → suggestions • OK → search",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (suggestions.isEmpty()) item {
                        Text(if (query.isBlank()) "Start typing to see suggestions." else "You can search this text at any time.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 16.dp))
                    }
                    items(suggestions, key = { it }) { suggestion ->
                        TvSearchSuggestion(suggestion, onClick = { run(suggestion) }, typed = query)
                    }
                }
            }
        }
        return
    }
    TvShelves(
        listOf(
            TvShelf("Results", results.take(20)),
            TvShelf("More results", results.drop(20)),
        ),
        play,
        header = {
            Column(Modifier.padding(horizontal = 36.dp)) {
                Button(onClick = { editing = true; suggestionsVisible = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (query.isBlank()) "Enter a search" else "Edit search: $query", maxLines = 1)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (voiceAvailable) Button(onClick = { listen() }) { Text("🎤 Speak") }
                    Button(onClick = { newest = !newest; run() }) { Text(if (newest) "Newest first" else "Most relevant") }
                    Button(onClick = { run() }, modifier = Modifier.focusRequester(searchButton)) { Text("Search") }
                    Button(onClick = { keyboard?.hide(); focusManager.clearFocus(force = true); onMenu() }) { Text("Back to menu") }
                }
                Text(
                    "Use Down to choose a suggestion, then OK to search.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                if (suggestionsVisible && suggestions.isNotEmpty()) {
                    Text(
                        if (query.isBlank()) "Recent searches" else "Suggested searches",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    suggestions.forEach { suggestion ->
                        TvSearchSuggestion(suggestion, onClick = { run(suggestion) })
                    }
                }
                historyMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (loading) Text("Searching…", modifier = Modifier.padding(top = 12.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
            }
        },
    )
}


/**
 * Player panel shown with Down: title, progress with times, -10 s / play-pause / +10 s / next,
 * then suggestions. Focus starts on the seek timeline; Down moves to controls and suggestions.
 */
@Composable
private fun TvPlayerPanel(
    url: String,
    title: String,
    controller: androidx.media3.session.MediaController?,
    related: List<VideoItem>,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onPick: (VideoItem) -> Unit,
    focus: FocusRequester,
    onWatchOn: () -> Unit,
    modifier: Modifier = Modifier,
    /** A legal source's credits and licence (docs/SOURCES.md). */
    credit: String? = null,
) {
    var position by remember { mutableStateOf(0L) }
    var duration by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var canSeek by remember { mutableStateOf(false) }
    var buffered by remember { mutableStateOf(0L) }
    var buffering by remember { mutableStateOf(false) }
    LaunchedEffect(controller, url) {
        while (true) {
            controller?.let {
                val sameVideo = it.currentMediaItem?.mediaId == url
                position = if (sameVideo) it.currentPosition.coerceAtLeast(0) else 0L
                duration = if (sameVideo) it.duration.takeIf { d -> d > 0 } ?: 0L else 0L
                playing = sameVideo && it.playWhenReady
                canSeek = sameVideo && duration > 0L && it.isCurrentMediaItemSeekable &&
                    it.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                buffered = if (sameVideo) it.bufferedPosition.coerceAtLeast(0) else 0L
                buffering = sameVideo && it.playbackState == Player.STATE_BUFFERING
            }
            delay(500)
        }
    }
    val queue by PlayerConnection.queue.collectAsState()
    val hasNext = queue.dropWhile { !it.current }.size > 1
    fun seekTo(target: Long) {
        controller?.let {
            if (it.currentMediaItem?.mediaId == url && it.isCurrentMediaItemSeekable &&
                it.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && it.duration > 0) {
                it.seekTo(target.coerceIn(0, it.duration))
            }
        }
    }
    fun seekBy(ms: Long) { controller?.let { seekTo(it.currentPosition + ms) } }
    Column(
        modifier.fillMaxWidth()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(Color.Transparent, Color(0xE60A1022), Color(0xF70A1022))))
            .padding(top = 40.dp, bottom = 18.dp),
    ) {
        if (title.isNotBlank()) Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 36.dp))
        if (!credit.isNullOrBlank()) Text(credit, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.bodySmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 36.dp))
        TvTimeline(url, position, duration, buffered, canSeek, buffering, focus, ::seekTo)
        Row(Modifier.padding(horizontal = 30.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvControlButton(Icons.Default.Replay10, "Back 10 seconds") { seekBy(-10_000) }
            TvControlButton(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (playing) "Pause" else "Play") {
                PlayerConnection.togglePlay(); playing = !playing
            }
            TvControlButton(Icons.Default.Forward10, "Forward 10 seconds") { seekBy(10_000) }
            if (hasNext) TvControlButton(Icons.Default.SkipNext, "Next in queue") { PlayerConnection.next() }
            Spacer(Modifier.width(26.dp))
            TvRateButtons(controller)
            Spacer(Modifier.width(26.dp))
            // Send this video, at this second, to another TV or a phone.
            TvPillButton(Icons.Default.Cast, "Watch on…", onClick = onWatchOn)
        }
        // Watch together: what's queued, and who added it from a phone.
        val upNext = queue.dropWhile { !it.current }.drop(1)
        if (upNext.isNotEmpty()) {
            Text(
                "Up next: " + upNext.take(4).joinToString("  ·  ") { q ->
                    q.title.take(40) + (app.bipplay.data.RemoteLink.addedBy[q.url]?.let { " ($it)" } ?: "")
                } + if (upNext.size > 4) "  · +${upNext.size - 4}" else "",
                color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        when {
            related.isNotEmpty() -> LazyRow(
                contentPadding = PaddingValues(horizontal = 30.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(related, key = { it.url }) { video ->
                    TvVideoCard(video, onClick = { onPick(video) }, width = 230.dp)
                }
            }
            loading -> Text("Finding videos…", color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 36.dp, vertical = 12.dp))
            else -> Row(Modifier.padding(horizontal = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(error ?: "No suggestions yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Button(onClick = onRetry) { Text("Try again") }
            }
        }
    }
}

/** The timeline owns focus and stores a pending position, not a series of expensive seeks. */
@Composable
private fun TvTimeline(url: String, position: Long, duration: Long, buffered: Long,
                       canSeek: Boolean, buffering: Boolean, focus: FocusRequester,
                       onSeek: (Long) -> Unit) {
    var focused by remember(url) { mutableStateOf(false) }
    var preview by remember(url) { mutableStateOf<Long?>(null) }
    val shown = (preview ?: position).coerceIn(0, duration.coerceAtLeast(0))
    val progress = if (duration > 0) (shown.toDouble() / duration).toFloat() else 0f
    val loaded = if (duration > 0) (buffered.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
    LaunchedEffect(canSeek) { if (!canSeek) preview = null }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 6.dp)
            .focusRequester(focus)
            .onFocusChanged { state -> focused = state.isFocused; if (!focused) preview = null }
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val direction = when (key.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> 0
                }
                when {
                    canSeek && direction != 0 -> {
                        if (key.action == android.view.KeyEvent.ACTION_DOWN)
                            preview = TvSeekPolicy.target(preview ?: position, duration, direction, key.repeatCount)
                        true
                    }
                    key.keyCode in listOf(android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                        android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) -> {
                        if (key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                            preview?.let { target -> if (canSeek) onSeek(target) }
                            preview = null
                        }
                        true
                    }
                    else -> false // Up/Down still move focus; Back cancels via the panel's BackHandler.
                }
            }
            .semantics {
                contentDescription = "Playback timeline"
                stateDescription = if (canSeek) "Position ${clockText(shown)} of ${clockText(duration)}" else "Seeking unavailable"
            }
            .focusable()
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) MaterialTheme.colorScheme.surfaceContainerHigh else Color(0x22FFFFFF))
            .border(if (focused) 2.dp else 1.dp,
                if (focused) TvFocusRing else Color(0x55FFFFFF), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(clockText(shown), color = Color.White, style = MaterialTheme.typography.labelLarge)
            Box(Modifier.weight(1f).padding(horizontal = 14.dp).height(12.dp)
                .clip(RoundedCornerShape(8.dp)).background(Color(0x44FFFFFF))) {
                Box(Modifier.fillMaxWidth(loaded).fillMaxHeight().background(Color(0x77777788)))
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary))
            }
            Text(if (duration > 0) clockText(duration) else "--:--", color = Color.White,
                style = MaterialTheme.typography.labelLarge)
        }
        Text(when {
            !canSeek -> if (buffering) "Buffering… · seeking will be available when ready" else "Seeking unavailable for this video"
            buffering -> if (preview != null) "Jump to ${clockText(shown)} · OK to confirm" else "Buffering… · use Left / Right to choose a position"
            preview != null -> "Jump to ${clockText(shown)} · OK to confirm · Back to cancel"
            focused -> "Left / Right to move · Hold to go faster · OK to jump"
            else -> "Select timeline to jump to any point"
        }, color = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
}

/**
 * Like / Not for me on the TV: the same likes as the phone (synced to the home server, which uses
 * them for "For you"). Pressing the same button again undoes it.
 */
@Composable
private fun TvRateButtons(controller: androidx.media3.session.MediaController?) {
    val item = controller?.currentMediaItem ?: return
    val url = item.mediaId
    val likes by app.bipplay.data.LikeStore.likes.collectAsState()
    val rating = likes[url]?.rating ?: 0
    fun rate(r: Int) {
        val md = item.mediaMetadata
        app.bipplay.data.LikeStore.rate(
            url, md.title?.toString().orEmpty(), md.artist?.toString().orEmpty(), null,
            md.artworkUri?.toString(), if (rating == r) 0 else r,
        )
        app.bipplay.data.SyncManager.schedule(delayMs = 5_000)
    }
    TvControlButton(
        if (rating > 0) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
        if (rating > 0) "Liked" else "Like", active = rating > 0,
    ) { rate(1) }
    Spacer(Modifier.width(10.dp))
    TvControlButton(
        if (rating < 0) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
        "Not for me", active = rating < 0,
    ) { rate(-1) }
}

/** Round control button with a clear remote-focus look. */
@Composable
private fun TvControlButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.size(54.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(when {
                focused -> MaterialTheme.colorScheme.primary
                active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                else -> Color(0x33FFFFFF)
            })
            .then(if (active && !focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary,
                androidx.compose.foundation.shape.CircleShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label,
            tint = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White)
    }
}

/** A rounded button with an icon and a word, for the TV player's control row. */
@Composable
private fun TvPillButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.height(52.dp).clip(RoundedCornerShape(26.dp))
            .background(if (focused) MaterialTheme.colorScheme.primary else Color(0x33FFFFFF))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White)
        Spacer(Modifier.width(8.dp))
        Text(label, color = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White,
            style = MaterialTheme.typography.titleSmall)
    }
}

/**
 * "Watch on…": the other TVs and the phones with BipPlay open. The chosen one continues this
 * video at this second; this TV stops. A TV whose app is closed is opened by the home server.
 */
@Composable
private fun TvWatchOnDialog(url: String, title: String, uploader: String, thumbnail: String?,
                            onDismiss: () -> Unit, onSent: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<app.bipplay.data.RemoteDevice>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { app.bipplay.data.RemoteLink.devices("all") }
            .onSuccess { devices = it }.onFailure { error = it.friendly() }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Watch on…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    error != null -> Text(error!!)
                    devices == null -> Text("Looking for TVs and phones…")
                    devices!!.isEmpty() -> Text("No other TV or phone found. Open BipPlay on it, then try again.")
                    else -> devices!!.forEach { d ->
                        Button(onClick = {
                            scope.launch {
                                val position = PlayerConnection.controller.value?.currentPosition ?: 0L
                                runCatching {
                                    app.bipplay.data.RemoteLink.sendPlay(d.id, url, title, uploader, thumbnail, position)
                                }.onSuccess { waking ->
                                    android.widget.Toast.makeText(context,
                                        if (waking) "Opening BipPlay on ${d.name}…" else "Continuing on ${d.name}",
                                        android.widget.Toast.LENGTH_SHORT).show()
                                    onSent()
                                }.onFailure { error = it.friendly() }
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text((if (d.kind == "phone") "📱 " else "📺 ") + d.name +
                                if (!d.online) "  (opens BipPlay)" else "")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun clockText(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** App-drawn keys never summon the system IME; the right-hand hints remain visible. */
@Composable
private fun TvKeyboardKey(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.heightIn(min = 36.dp).clip(shape)
            .background(if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

/** Search ideas for a kid, in their language. */
private fun kidIdeas(): List<String> {
    val langs = Profiles.current.value.languages
    return if ("FR" in langs && "EN" !in langs)
        listOf("dinosaures", "animaux", "espace et planètes", "expériences scientifiques", "lego", "dessins animés",
            "apprendre à dessiner", "comptines", "histoires", "jeux de maths")
    else listOf("dinosaurs", "animals", "space and planets", "science experiments", "lego", "cartoons",
        "learn to draw", "kids songs", "stories", "math games")
}

@Composable
private fun TvSearchSuggestion(label: String, onClick: () -> Unit, typed: String = "") {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val foreground = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp)
            .clip(shape)
            .background(if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, null, tint = foreground)
        Spacer(Modifier.width(12.dp))
        // The typed part stands out (bold), also on the focused (highlighted) row.
        val match = remember(label, typed) { app.bipplay.data.SearchSuggest.matchOf(label, typed)?.second }
        Text(app.bipplay.ui.highlighted(label, match), color = foreground, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TvLibrary(play: (String) -> Unit) {
    val likes by LikeStore.likes.collectAsState()
    val history by HistoryStore.history.collectAsState()
    val liked = likes.values.filter { it.rating > 0 }.sortedByDescending { it.updatedAt }
        .map { VideoItem(it.url, it.title, it.uploader, it.uploaderUrl, it.thumbnail, 0, -1, null, null) }
    val watched = history.take(40).map {
        VideoItem(it.url, it.title, it.uploader, null, it.thumbnail, it.durationMs / 1000, -1, null, null)
    }
    // My playlists (made on the phone, synced through the home server): one shelf each.
    val mine by app.bipplay.data.MyPlaylistStore.playlists.collectAsState()
    // "Our videos": the family's own videos (from its photo library, through the home server), newest first.
    val me by app.bipplay.data.Profiles.current.collectAsState()
    var ours by remember(me.id) { mutableStateOf<List<VideoItem>>(emptyList()) }
    LaunchedEffect(me.id) { ours = withContext(Dispatchers.IO) { app.bipplay.sources.Sources.ourVideos() } }
    if (ours.isEmpty() && liked.isEmpty() && watched.isEmpty() && mine.all { it.items.isEmpty() }) {
        EmptyMessage("Your liked videos, playlists and history appear here.")
        return
    }
    val used = mutableSetOf("Our videos", "Continue watching", "Liked videos", "History")   // shelves are keyed by title
    val playlists = mine.filter { it.items.isNotEmpty() }.map { p ->
        var title = p.title
        var n = 2
        while (!used.add(title)) title = "${p.title} (${n++})"
        TvShelf(title, p.videos)
    }
    TvShelves(listOf(TvShelf("Our videos", ours), continueWatching(), TvShelf("Liked videos", liked)) + playlists +
        TvShelf("History", watched), play)
}

/**
 * Fullscreen TV player. Media3's PlayerView controls are made for remotes: any key shows
 * them, arrows move between buttons and scrub the seek bar, OK presses. Back closes.
 * The remote's play/pause/next keys go through the media session (incl. our queue).
 */
@Composable
private fun TvPlayer(url: String, onClose: () -> Unit, onRelated: (String) -> Unit) {
    val vm: VideoViewModel = viewModel(key = "tv:$url") { VideoViewModel(url) }
    val controller by PlayerConnection.controller.collectAsState()
    val info = vm.info
    var showRelated by remember(url) { mutableStateOf(false) }
    var related by remember(url) { mutableStateOf<List<VideoItem>>(emptyList()) }
    var relatedLoading by remember(url) { mutableStateOf(false) }
    var relatedError by remember(url) { mutableStateOf<String?>(null) }
    var relatedRound by remember(url) { mutableStateOf(0) }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    val relatedFocus = remember { FocusRequester() }
    var watchOn by remember(url) { mutableStateOf(false) }
    LaunchedEffect(info, controller) {
        val i = info ?: return@LaunchedEffect
        val c = controller ?: return@LaunchedEffect
        PlayerConnection.play(url, i.title, i.uploader, i.thumbnail)
        app.bipplay.data.RemoteLink.takeStartPosition(url)?.takeIf { it > 0 }?.let { c.seekTo(it) } // handed off from a phone
    }
    LaunchedEffect(showRelated, info, relatedRound) {
        if (!showRelated) { playerView?.requestFocus(); return@LaunchedEffect }
        delay(50) // let the panel compose before moving focus into it
        runCatching { relatedFocus.requestFocus() }
        val i = info
        val selected = TvPlaybackContext.video?.takeIf { it.url == url }
        val title = i?.title ?: selected?.title ?: return@LaunchedEffect
        val uploader = i?.uploader ?: selected?.uploader.orEmpty()
        relatedLoading = true
        relatedError = null
        related = try {
            // The family's own video: its suggestions are the family's other videos (its title, a place and a
            // date, is never sent to look for related videos elsewhere).
            val ours = app.bipplay.sources.Sources.isOurs(url)
            val candidates = if (ours) withContext(Dispatchers.IO) { app.bipplay.sources.Sources.ourVideos() }
            else if (Settings.serverConfigured) withContext(Dispatchers.IO) {
                ServerClient.related(url, title, uploader)
            } else i?.related.orEmpty()
            candidates.filter { it.url != url }.distinctBy { it.url }.withoutShortsIfHidden()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            relatedError = failure.friendly()
            i?.related.orEmpty().filter { it.url != url }.withoutShortsIfHidden()
        } finally { relatedLoading = false }
    }
    BackHandler {
        if (showRelated) showRelated = false
        else { PlayerConnection.stop(); onClose() }
    }
    var lastKey by remember { mutableStateOf(0L) }
    LaunchedEffect(showRelated, lastKey, watchOn) {
        if (showRelated && !watchOn) {
            delay(12_000)
            showRelated = false
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (showRelated) lastKey = android.os.SystemClock.uptimeMillis()
        if (!showRelated && key.action == android.view.KeyEvent.ACTION_DOWN &&
            (key.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN ||
                (key.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER && playerView?.isControllerFullyVisible != true))) {
            showRelated = true
            true
        } else false
    }) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.bipplay_player_texture, null) as PlayerView).apply {
                    useController = true
                    controllerShowTimeoutMs = 4_000
                    keepScreenOn = true
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setOnKeyListener { _, code, event ->
                        if (!showRelated && event.action == android.view.KeyEvent.ACTION_DOWN &&
                            (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN ||
                                (code == android.view.KeyEvent.KEYCODE_DPAD_CENTER && !isControllerFullyVisible))) {
                            showRelated = true; true
                        } else false
                    }
                    playerView = this
                    post { requestFocus() }
                }
            },
            update = {
                it.player = controller
                // Our panel replaces Media3's bar while it is open, so they never overlap.
                it.useController = !showRelated
                if (showRelated) it.hideController()
            },
            onRelease = { it.player = null; playerView = null },
            modifier = Modifier.fillMaxSize(),
        )
        // Nothing is drawn over the video while watching. Down shows progress, controls and
        // suggestions together (like YouTube on TV); Back or 12 s without a key hides them.
        if (showRelated) TvPlayerPanel(
            url = url,
            title = info?.title ?: TvPlaybackContext.video?.takeIf { it.url == url }?.title.orEmpty(),
            controller = controller,
            related = related,
            loading = relatedLoading,
            error = relatedError,
            onRetry = { relatedRound++ },
            onPick = { video -> showRelated = false; onRelated(video.url) },
            focus = relatedFocus,
            onWatchOn = { watchOn = true },
            modifier = Modifier.align(Alignment.BottomCenter),
            credit = info?.origin?.let {
                // The family's own video: where it comes from, no licence line.
                if (it.source == app.bipplay.sources.SourceId.OURS) it.attribution
                else "${it.attribution} · Licence: ${it.licence.name}"
            },
        )
        if (watchOn) TvWatchOnDialog(
            url = url,
            title = info?.title ?: TvPlaybackContext.video?.takeIf { it.url == url }?.title.orEmpty(),
            uploader = info?.uploader ?: TvPlaybackContext.video?.takeIf { it.url == url }?.uploader.orEmpty(),
            thumbnail = info?.thumbnail ?: TvPlaybackContext.video?.takeIf { it.url == url }?.thumbnail,
            onDismiss = { watchOn = false },
            onSent = { watchOn = false; PlayerConnection.stop(); onClose() },
        )
        if (vm.discretionFor != null) {
            app.bipplay.ui.ViewerDiscretionDialog(onPlay = vm::playAnyway, onCancel = vm::declineDiscretion)
        }
        when {
            !showRelated && vm.error != null && vm.askParent -> app.bipplay.ui.AskParentPanel(url) { vm.load() }
            !showRelated && vm.error != null -> ErrorMessage(
                if (vm.error!!.contains("not a bot", ignoreCase = true))
                    "YouTube is asking for verification for this video. Try another video or retry."
                else vm.error!!,
            ) { vm.load() }
            !showRelated && info == null -> Loading()
        }
    }
}

/** The top of the TV Home: "Good evening, Sam", big and calm (not focusable: the remote skips it). */
@Composable
private fun TvGreeting() {
    val me by app.bipplay.data.Profiles.current.collectAsState()
    val text = remember(me.id) {
        app.bipplay.ui.HomeShelf.greeting(
            java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), me.name, me.isGuest)
    }
    Column(Modifier.padding(start = 36.dp, end = 160.dp)) {
        Text(text, style = MaterialTheme.typography.headlineMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        Text(if (me.isKid) "Videos picked for you" else "Picked for you, from what you like and watch",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What a new TV's owner picked on the welcome screen. */
private enum class TvStart { JUST_ME, JOIN_FAMILY, KIDS }

/**
 * A brand-new TV (no home server, never set up): "How will you use it?", the same three choices as the
 * phone's tour, as big cards picked with the remote (arrows, OK). Shown once; "Not now" carries on.
 * The family's TVs (set up by the home server) never see it.
 */
@Composable
private fun TvWelcome(onPick: (TvStart?) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    androidx.activity.compose.BackHandler { onPick(null) }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 72.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Welcome to BipPlay", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(8.dp))
        Text("How will you use it? Pick one with the arrows and OK. You can change everything later.",
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(36.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            TvChoiceCard("🙂", "Just watch", "Pick what you like: your Home starts from there.",
                Modifier.focusRequester(first)) { onPick(TvStart.JUST_ME) }
            TvChoiceCard("👨‍👩‍👧", "Join my family", "Connect to the family's home server with its code.") {
                onPick(TvStart.JOIN_FAMILY)
            }
            TvChoiceCard("🧒", "For my kids", "Kids profiles with the channels you allow and a bedtime.") {
                onPick(TvStart.KIDS)
            }
        }
        Spacer(Modifier.height(28.dp))
        TextButton(onClick = { onPick(null) }) { Text("Not now, just look around") }
    }
}

@Composable
private fun TvChoiceCard(emoji: String, title: String, text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    androidx.compose.material3.Surface(
        onClick = onClick,
        interactionSource = source,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.width(300.dp).height(260.dp)
            .graphicsLayer { val s = if (focused) 1.06f else 1f; scaleX = s; scaleY = s },
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(emoji, fontSize = 48.sp)
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
