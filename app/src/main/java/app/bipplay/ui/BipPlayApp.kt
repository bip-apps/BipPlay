package app.bipplay.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween

import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil3.compose.AsyncImage
import app.bipplay.R
import app.bipplay.player.NowPlaying
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.flow.MutableStateFlow

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("feed", "Home", Icons.Default.Home),
    Tab("search", "Search", Icons.Default.Search),
    Tab("subs", "Channels", Icons.Default.Subscriptions),
    Tab("library", "Library", Icons.Default.VideoLibrary),
)

/**
 * The video player is intentionally NOT a NavHost destination.
 * Browsing navigation remains mounted while the player expands, minimizes,
 * rotates and receives deep links. This avoids NavHost resetting the player
 * during an Android configuration change.
 */
fun NavHostController.openVideo(url: String) = UiFlags.openVideo(url)
fun NavHostController.openChannel(url: String) = navigate("channel?url=" + android.net.Uri.encode(url))
fun NavHostController.openPlaylist(url: String) = navigate("playlist?url=" + android.net.Uri.encode(url))

@Composable
fun BipPlayApp(pendingLink: MutableStateFlow<ExternalLink?>) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "feed"
    val nowPlaying by PlayerConnection.nowPlaying.collectAsState()
    val link by pendingLink.collectAsState()

    // This Compose state belongs to the activity's process, not a page in
    // the NavHost: rotating or minimizing cannot send the player back to Feed.
    val expandedVideo = UiFlags.expandedVideoUrl
    val expanded = UiFlags.playerExpanded && expandedVideo != null
    val fullscreen = expanded && UiFlags.fullscreen
    PlayerWindowEffect(expanded = expanded, fullscreen = fullscreen)

    // Where you were: the last tab opens again after a restart (not after a crash loop, see CrashGuard).
    var tabRestored by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!tabRestored) {
            tabRestored = true
            val last = app.bipplay.data.NavMemory.tab
            if (last != "feed" && pendingLink.value == null) nav.navigate(last) {
                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
            }
        }
    }
    LaunchedEffect(route) { if (route in tabs.map { it.route }) app.bipplay.data.NavMemory.tab = route }

    LaunchedEffect(link) {
        when (val item = link) {
            is ExternalLink.Video -> UiFlags.openVideo(item.url)
            is ExternalLink.Channel -> nav.openChannel(item.url)
            is ExternalLink.Playlist -> nav.openPlaylist(item.url)
            null -> Unit
        }
        pendingLink.value = null
    }

    // Back in the player: fullscreen first, then the small player. Never past it to the page behind
    // (owner, 2026-11-30: Back from a fullscreen video closed the search page and its results).
    BackHandler(enabled = expanded) {
        if (fullscreen) UiFlags.fullscreen = false else UiFlags.minimize()
    }

    // "Connect to your home server?" after scanning its QR code.
    PairingConfirmDialog()
    InviteConfirmDialog()
    FamilyInviteDialogs()
    FriendJoinedDialog(openShared = { nav.navigate("shared") { launchSingleTop = true } })

    // First-use tour (phone): once, on a fresh grown-up's phone; never over an invite, pairing or
    // shared link the app was opened with (that goes first). Settings can show it again.
    val tourContext = androidx.compose.ui.platform.LocalContext.current
    var showTour by rememberSaveable {
        mutableStateOf(app.bipplay.data.FirstRun.decide(
            alreadySetUp = app.bipplay.data.Settings.serverConfigured ||
                app.bipplay.data.Profiles.chosenOnThisDevice ||
                app.bipplay.data.FamilyInvite.pending.value != null ||
                wasUpdated(tourContext),
            kidPhone = app.bipplay.data.Profiles.isKid,
            openedByLink = pendingLink.value != null ||
                app.bipplay.data.FamilyInvite.offered.value != null ||
                app.bipplay.data.Pairing.pending.value != null ||
                (tourContext as? android.app.Activity)?.intent?.getStringExtra("open") != null,
        ))
    }
    var showJoinFromTour by rememberSaveable { mutableStateOf(false) }
    var showProvision by remember { mutableStateOf(false) }
    if (showProvision && !app.bipplay.data.Profiles.isKid) app.bipconnect.ProvisionHomeDialog { showProvision = false }
    if (showTour) {
        val finish = { app.bipplay.data.Settings.tourSeen = true; showTour = false }
        // A full-screen dialog: its own window, so nothing behind it can be tapped or read out.
        androidx.compose.ui.window.Dialog(
            onDismissRequest = finish,
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            TourScreen(onDone = finish, onChoose = { choice ->
                finish()
                when (choice) {
                    TourChoice.JUST_ME -> nav.navigate("interests") { launchSingleTop = true }
                    TourChoice.JOIN_FAMILY -> showJoinFromTour = true
                    TourChoice.SETUP_HOME -> showProvision = true
                    TourChoice.KIDS -> nav.navigate("family") { launchSingleTop = true }
                }
            })
        }
    }
    if (showJoinFromTour) JoinCircleDialog(onDismiss = { showJoinFromTour = false })

    // "Check everything" on problem screens opens Settings → Help & check-up and runs the check.
    androidx.compose.runtime.CompositionLocalProvider(LocalCheckEverything provides {
        UiFlags.minimize()
        nav.navigate("checkup") { launchSingleTop = true }
    }) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Scaffold(
            topBar = {
                if (!expanded && route != "profiles") {
                    val me by app.bipplay.data.Profiles.current.collectAsState()
                    Surface(color = MaterialTheme.colorScheme.background) {
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("BipPlay", modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            // The companion has its own layout slot, never on top of tabs or search.
                            BipCompanion(Modifier.widthIn(max = 164.dp), size = 40)
                            IconButton(onClick = { nav.navigate("profiles") { launchSingleTop = true } },
                                modifier = Modifier.semantics { contentDescription = "Switch profile" }) {
                                ProfileAvatar(me, 32.dp)
                            }
                        }
                    }
                }
            },
            bottomBar = {
                Column {
                    if (!expanded && nowPlaying != null) {
                        MiniPlayer(
                            nowPlaying!!,
                            onOpen = { UiFlags.openVideo(nowPlaying!!.url) },
                            onClose = { UiFlags.closePlayer() },
                        )
                    }
                    if (!expanded) ServerAwayLine()
                    if (!expanded && route != "interests") {
                        BrowserNavigationBar(currentRoute = route) { target ->
                            if (target == "feed") {
                                // Feed is the start page: go back to it. (navigate + restoreState could
                                // bring back another tab's saved pages here, e.g. Channels, instead of the feed.)
                                if (!nav.popBackStack("feed", inclusive = false, saveState = true)) nav.navigate("feed")
                            } else {
                                nav.navigate(target) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = "feed",
                modifier = Modifier.padding(padding),
                enterTransition = { fadeIn(tween(200)) },
                exitTransition = { fadeOut(tween(150)) },
                popEnterTransition = { fadeIn(tween(200)) },
                popExitTransition = { fadeOut(tween(150)) },
            ) {
                composable("feed") {
                    FeedScreen(
                        openVideo = nav::openVideo,
                        openSearch = { nav.navigate("search") { launchSingleTop = true } },
                        openChannels = { nav.navigate("subs") { launchSingleTop = true } },
                        openInterests = { nav.navigate("interests") { launchSingleTop = true } },
                    )
                }
                composable("search") {
                    SearchScreen(
                        openVideo = nav::openVideo,
                        openChannel = nav::openChannel,
                        openPlaylist = nav::openPlaylist,
                        openMyPlaylist = { id -> nav.navigate("myplaylist?id=" + android.net.Uri.encode(id)) },
                    )
                }
                composable("subs") { SubscriptionsScreen(openChannel = nav::openChannel) }
                composable("library") {
                    LibraryScreen(
                        openVideo = nav::openVideo,
                        openDownloads = { nav.navigate("downloads") },
                        openSettings = { nav.navigate("settings") },
                        openInterests = { nav.navigate("interests") { launchSingleTop = true } },
                        openLiked = { nav.navigate("liked") { launchSingleTop = true } },
                        openMyPlaylists = { nav.navigate("myplaylists") { launchSingleTop = true } },
                        openProfiles = { nav.navigate("profiles") { launchSingleTop = true } },
                        openRemote = { nav.navigate("remote") { launchSingleTop = true } },
                        openReport = { nav.navigate("report") { launchSingleTop = true } },
                        openShared = { nav.navigate("shared") { launchSingleTop = true } },
                        openPodcasts = { nav.navigate("podcasts") { launchSingleTop = true } },
                    )
                }
                composable("remote") { RemoteScreen(openVideo = nav::openVideo) }
                composable("report") { ReportScreen(openVideo = nav::openVideo) }
                composable("liked") { LikedScreen(openVideo = nav::openVideo) }
                // My playlists (both builds): the profile's own playlists.
                composable("myplaylists") {
                    MyPlaylistsScreen(openPlaylist = { id -> nav.navigate("myplaylist?id=" + android.net.Uri.encode(id)) })
                }
                composable(
                    "myplaylist?id={id}",
                    arguments = listOf(navArgument("id") { type = NavType.StringType }),
                ) { entry ->
                    val id = entry.arguments?.getString("id") ?: return@composable
                    MyPlaylistScreen(id, openVideo = nav::openVideo, onGone = { nav.popBackStack() })
                }
                // Circles (public app only): a friend's "Shared with you", and "Shared outside the family".
                composable("shared") { SharedWithYouScreen(openVideo = nav::openVideo) }
                composable("outside") { SharedOutsideScreen() }
                composable("downloads") { DownloadsScreen() }
                composable("podcasts") { PodcastsScreen(openVideo = nav::openVideo) }
                composable("settings") {
                    SettingsScreen(openFamily = { nav.navigate("family") }, openTour = { showTour = true },
                        openProvision = { showProvision = true },
                        openSharedOutside = { nav.navigate("outside") { launchSingleTop = true } })
                }
                composable("checkup") {
                    SettingsScreen(openFamily = { nav.navigate("family") }, openTour = { showTour = true },
                        openProvision = { showProvision = true },
                        openSharedOutside = { nav.navigate("outside") { launchSingleTop = true } }, start = "help")
                }
                composable("family") { FamilyScreen() }
                composable("profiles") {
                    WhoIsWatching(
                        onDone = { nav.popBackStack() },
                        onCancel = { nav.popBackStack() },
                        onSettings = { nav.popBackStack(); nav.navigate("settings") },
                        onAddProfile = { nav.popBackStack(); nav.navigate("family") },
                    )
                }
                composable("interests") { InterestPickerScreen(onDone = { nav.popBackStack() }) }
                composable(
                    "playlist?url={url}",
                    arguments = listOf(navArgument("url") { type = NavType.StringType }),
                ) { entry ->
                    val url = entry.arguments?.getString("url") ?: return@composable
                    PlaylistScreen(url, openVideo = nav::openVideo)
                }
                composable(
                    "channel?url={url}",
                    arguments = listOf(navArgument("url") { type = NavType.StringType }),
                ) { entry ->
                    val url = entry.arguments?.getString("url") ?: return@composable
                    ChannelScreen(url, openVideo = nav::openVideo)
                }
            }
        }

        // Only one expanded VideoScreen is composed, on top of the browser.
        // Browser route and scroll positions are preserved behind it.
        if (expanded && expandedVideo != null) {
            Box(Modifier.fillMaxSize().background(Color.Black)
                .bipEntrance(fullscreen, slide = if (fullscreen) 0f else 6f, enabled = !UiFlags.inPictureInPicture)) {
                VideoScreen(
                    url = expandedVideo,
                    openVideo = UiFlags::openVideo,
                    openChannel = { url ->
                        UiFlags.minimize()
                        nav.openChannel(url)
                    },
                    onMinimize = UiFlags::minimize,
                )
            }
        }

        // Bip pops into the corner of the player only for a moment (time left, bedtime, a star).
        val bipOverVideo by app.bipplay.ui.Bip.overVideo.collectAsState()
        if (expanded && bipOverVideo && !fullscreen) app.bipplay.ui.BipCompanion(
            Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 2.dp, end = 6.dp))

        // The expanded player never shows the browser tabs: a tap on the video only
        // toggles the player controls. Minimize (button, swipe down, Back) returns to tabs.

        // BipPlay opens on "Who's watching?" (can be turned off on that page). Back = carry on as
        // the last profile.
        var atStart by rememberSaveable { mutableStateOf(app.bipplay.data.Settings.askProfileAtStart && pendingLink.value == null) }
        // The Sunday "family week" notification opens the family report.
        val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
        LaunchedEffect(activity?.intent) {
            if (activity?.intent?.getStringExtra("open") == "report") {
                activity.intent.removeExtra("open")
                atStart = false
                nav.navigate("report") { launchSingleTop = true }
            }
        }
        LaunchedEffect(atStart) { UiFlags.profilesOpen = atStart }
        if (atStart) {
            androidx.activity.compose.BackHandler { atStart = false }
            WhoIsWatching(
                onDone = { atStart = false },
                onSettings = { atStart = false; nav.navigate("settings") },
                onAddProfile = { atStart = false; nav.navigate("family") },
                showStartToggle = true,
            )
        }

        ContinueHere(atStart = atStart)

        // "Hi <name>!" for a moment after picking a profile.
        WelcomeOverlay()

        // Kids: bedtime / time used up covers everything until a parent unlocks (it shows its own PIN pad).
        val kidLock by app.bipplay.data.Profiles.kidLock.collectAsState()
        kidLock?.let { reason ->
            KidLockScreen(reason)
            return@Box
        }

        // The parent PIN (or fingerprint on a parent's phone), when something parental asks for it.
        ParentGateHost()

        if (UiFlags.queueVisible) {
            PlaybackQueueSheet(onDismiss = { UiFlags.queueVisible = false })
        }
    }
    }
}

@Composable
private fun BrowserNavigationBar(
    currentRoute: String,
    modifier: Modifier = Modifier,
    onNavigate: (String) -> Unit,
) {
    NavigationBar(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        tabs.forEach { tab ->
            NavigationBarItem(
                selected = currentRoute == tab.route,
                onClick = { onNavigate(tab.route) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.label, fontWeight = if (currentRoute == tab.route) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal) },
                // The open tab is unmistakable: bright pill, dark icon, cyan label.
                colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                    indicatorColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun MiniPlayer(np: NowPlaying, onOpen: () -> Unit, onClose: () -> Unit) {
    val controller by PlayerConnection.controller.collectAsState()
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).bipEntrance(slide = 6f)
                .clickable(onClick = onOpen).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.height(42.dp).aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(7.dp)).background(Color.Black),
            ) {
                if (controller != null) {
                    AndroidView(
                        factory = { context ->
                            (LayoutInflater.from(context).inflate(
                                R.layout.bipplay_player_texture, null,
                            ) as PlayerView).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setBackgroundColor(android.graphics.Color.BLACK)
                            }
                        },
                        update = { view ->
                            view.player = controller
                            view.keepScreenOn = np.isPlaying
                        },
                        onRelease = { view -> view.player = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    AsyncImage(
                        model = bipThumbnail(np.artwork),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // Tap target above the native video surface.
                Box(Modifier.matchParentSize().clickable(onClick = onOpen))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(np.title.ifBlank { "Now playing" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (np.error != null) "Playback interrupted" else if (np.isBuffering) "Buffering…" else np.uploader,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (np.error != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = PlayerConnection::togglePlay) {
                val wantsPlay = np.isPlaying || (np.isBuffering && controller?.playWhenReady == true)
                Icon(if (wantsPlay) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (wantsPlay) "Pause" else "Play")
            }
            val queue by PlayerConnection.queue.collectAsState()
            val upcoming = (queue.size - 1 - queue.indexOfFirst { it.current }).coerceAtLeast(0)
            IconButton(onClick = { UiFlags.queueVisible = true }) {
                BadgedBox(badge = { if (upcoming > 0) Badge { Text(upcoming.toString()) } }) {
                    Icon(Icons.Default.PlaylistPlay, contentDescription = "Open playback queue")
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close player")
            }
        }
    }
}


/**
 * Phone side of "Watch on…": a TV (or another phone) sent its video here, or this profile was
 * just watching something on another device. Asks once: "Continue here?" (at the same second).
 * Videos added to this phone's queue from another device go to Up next.
 */
@Composable
private fun ContinueHere(atStart: Boolean) {
    val me by app.bipplay.data.Profiles.current.collectAsState()
    var offer by remember { mutableStateOf<app.bipplay.data.RemoteLast?>(null) }
    LaunchedEffect(Unit) {
        app.bipplay.data.RemoteLink.commands.collect { cmd ->
            val url = cmd.optString("url")
            val from = cmd.optString("from").ifBlank { "another device" }
            val thumb = cmd.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" }
            when (cmd.optString("type")) {
                "play" -> offer = app.bipplay.data.RemoteLast(
                    app.bipplay.data.RemotePlayback(url, cmd.optString("title"), cmd.optString("uploader"),
                        thumb, cmd.optLong("positionMs"), 0, true), from, "tv")
                "enqueue" -> {
                    app.bipplay.data.RemoteLink.addedBy[url] = from
                    PlayerConnection.enqueue(app.bipplay.data.VideoItem(url = url, title = cmd.optString("title"),
                        uploader = cmd.optString("uploader"), uploaderUrl = null, thumbnail = thumb, durationSec = 0,
                        views = -1, uploadedText = null, uploadedEpochMs = null))
                }
                "pause" -> PlayerConnection.controller.value?.pause()
                "resume" -> PlayerConnection.controller.value?.play()
                "stop" -> PlayerConnection.stop()
            }
        }
    }
    // Opening BipPlay (after "Who's watching?"): offer what this profile was watching elsewhere.
    LaunchedEffect(atStart, me.id) {
        if (!atStart && PlayerConnection.nowPlaying.value == null) {
            app.bipplay.data.RemoteLink.last()?.let { offer = it }
        }
    }
    val o = offer ?: return
    val p = o.playback
    val clock = (p.positionMs / 1000).let { s -> if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { offer = null },
        icon = { Text(if (o.kind == "phone") "📱" else "📺", fontSize = 28.sp) },
        title = { Text("Continue watching?") },
        text = { Text("“${p.title}” from ${o.deviceName}, at $clock") },
        confirmButton = {
            androidx.compose.material3.Button(onClick = {
                offer = null
                app.bipplay.data.RemoteLink.startAt(p.url, p.positionMs)
                PlayerConnection.play(p.url, p.title, p.uploader, p.thumbnail)
                UiFlags.openVideo(p.url)
            }) { Text("Continue here") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { offer = null }) { Text("Not now") } },
    )
}


/**
 * A quiet line while the home server can't be reached (owner, 2026-11-25): BipPlay keeps working
 * away from home, this only says what waits. It checks again every minute.
 */
@Composable
private fun ServerAwayLine() {
    val away by app.bipplay.data.ServerClient.away.collectAsState()
    if (!away || !app.bipplay.data.Settings.serverConfigured) return
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { app.bipplay.data.ServerClient.health() }
            }
        }
    }
    val kid = app.bipplay.data.Profiles.isKid
    Text(
        if (kid) "Away from home · your channels and safe videos only"
        else "Away from the home server · videos play, sync and TVs wait",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/** True when this app was updated over an older install (someone already using it), not newly installed. */
private fun wasUpdated(context: android.content.Context): Boolean = runCatching {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    info.lastUpdateTime > info.firstInstallTime
}.getOrDefault(false)
