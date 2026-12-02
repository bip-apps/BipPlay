package app.bipplay.ui

import androidx.compose.foundation.clickable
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
    var confirmClear by remember { mutableStateOf(false) }
    var removeUrl by remember { mutableStateOf<String?>(null) }

    val me by app.bipplay.data.Profiles.current.collectAsState()
    LazyColumn(Modifier.fillMaxSize()) {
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
                    TextButton(onClick = { confirmClear = true }) { Text("Clear") }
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
                extra = listOf("Remove from history" to { removeUrl = h.url }),
                progress = if (h.durationMs > 0) (h.positionMs.toFloat() / h.durationMs).coerceIn(0f, 1f) else null,
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear watch history?") },
            text = { Text("This also clears resume positions (on all synced devices).") },
            confirmButton = {
                TextButton(onClick = {
                    HistoryStore.clear()
                    confirmClear = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
    removeUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { removeUrl = null },
            title = { Text("Remove from history?") },
            confirmButton = {
                TextButton(onClick = {
                    HistoryStore.remove(url)
                    removeUrl = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removeUrl = null }) { Text("Cancel") } },
        )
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
