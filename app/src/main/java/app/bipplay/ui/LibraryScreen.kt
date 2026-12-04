package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.bipplay.data.HistoryStore
import app.bipplay.data.VideoItem

@Composable
fun LibraryScreen(
    openVideo: (String) -> Unit,
    openDownloads: () -> Unit,
    openSettings: () -> Unit,
    openInterests: () -> Unit = {},
    openLiked: () -> Unit = {},
    openMyPlaylists: () -> Unit = {},
    openProfiles: () -> Unit = {},
    openRemote: () -> Unit = {},
    openReport: () -> Unit = {},
    openShared: () -> Unit = {},
    openPodcasts: () -> Unit = {},
) {
    val history by HistoryStore.history.collectAsState()
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Removing is undone with one tap (no "Are you sure?" dialogs, owner 2026-12-03).
    fun removeWithUndo(urls: Collection<String>?, message: String) {
        val saved = HistoryStore.snapshot(urls)
        if (saved.isEmpty()) return
        if (urls == null) HistoryStore.clear() else urls.forEach(HistoryStore::remove)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(message, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Long) ==
                androidx.compose.material3.SnackbarResult.ActionPerformed) HistoryStore.restore(saved)
        }
    }

    val me by app.bipplay.data.Profiles.current.collectAsState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = rememberRememberedListState("library")) {
        item {
            // Who is using this phone (each profile has its own likes, history, For you).
            Row(
                Modifier.fillMaxWidth().clickable(onClick = openProfiles).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(me, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(me.name, style = MaterialTheme.typography.titleMedium)
                    Text(if (me.isKid) "Kids profile · switch profile" else "Switch profile",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider()
            // Continue watching: started, not finished (positions are kept per profile).
            ContinueWatchingShelf(history, openVideo)
            // The family's own videos (from its photo library), when the home server has them.
            OurVideosShelf(openVideo)
            LinkRow(Icons.Default.Download, "Downloads", openDownloads)
            LinkRow(Icons.Default.ThumbUp, "Liked videos", openLiked)
            LinkRow(Icons.Default.Headphones, "Podcasts", openPodcasts)
            LinkRow(Icons.AutoMirrored.Filled.PlaylistPlay, "My playlists", openMyPlaylists)
            LinkRow(Icons.Default.Favorite, "My interests", openInterests)
            if (app.bipplay.data.Settings.serverConfigured)
                LinkRow(Icons.Default.Tv, "TV remote", openRemote)
            if (app.bipplay.data.Settings.serverConfigured && !app.bipplay.data.Profiles.isKid)
                LinkRow(Icons.Default.BarChart, "Family report", openReport)
            // Circles (public app only): playlists friends share with this phone.
            val friendCircles by app.bipplay.data.FriendCircles.circles.collectAsState()
            if (app.bipplay.data.Circles.ENABLED && friendCircles.isNotEmpty())
                LinkRow(Icons.Default.Group, "Shared with you", openShared)
            LinkRow(Icons.Default.Settings, "Settings", openSettings)
            HorizontalDivider()
            Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("History", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (history.isNotEmpty()) {
                    TextButton(onClick = { removeWithUndo(null, "Watch history cleared") }) { Text("Clear") }
                }
            }
        }
        if (history.isEmpty()) {
            item {
                Text(
                    "Videos you watch appear here, so you can pick up where you left off.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        items(history, key = { it.url }) { h ->
            VideoRowWithMenu(
                VideoItem(h.url, h.title, h.uploader, null, h.thumbnail, h.durationMs / 1000, -1, null, null),
                onClick = { openVideo(h.url) },
                extra = listOf("Remove from history" to { removeWithUndo(listOf(h.url), "Removed from history") }),
                progress = if (h.durationMs > 0) (h.positionMs.toFloat() / h.durationMs).coerceIn(0f, 1f) else null,
            )
        }
    }

    androidx.compose.material3.SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/** "Continue watching": videos started and not finished, newest first; a tap continues where it stopped. */
@Composable
private fun ContinueWatchingShelf(history: List<app.bipplay.data.HistoryEntry>, openVideo: (String) -> Unit) {
    val shelf = remember(history) { app.bipplay.data.ResumeRules.shelf(history) }
    if (shelf.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Continue watching", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
        androidx.compose.foundation.lazy.LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
        ) {
            items(shelf, key = { it.url }) { h ->
                Column(Modifier.width(180.dp).clickable { openVideo(h.url) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)) {
                        coil3.compose.AsyncImage(h.thumbnail, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize())
                        if (h.durationMs > 0) androidx.compose.material3.LinearProgressIndicator(
                            progress = { (h.positionMs.toFloat() / h.durationMs).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                        )
                    }
                    Text(h.title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                    Text("From " + app.bipplay.data.ResumeRules.clock(h.positionMs),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun LinkRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null)
        Spacer(Modifier.width(16.dp))
        Text(label, modifier = Modifier.weight(1f))
        Icon(Icons.Default.ChevronRight, null)
    }
}
