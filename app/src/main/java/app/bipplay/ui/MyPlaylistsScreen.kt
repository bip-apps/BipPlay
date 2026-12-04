package app.bipplay.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bipplay.data.MyPlaylist
import app.bipplay.data.MyPlaylistStore
import app.bipplay.player.PlayerConnection

private fun count(n: Int) = if (n == 1) "1 video" else "$n videos"

/** Library → My playlists: the profile's own playlists, newest change first. */
@Composable
fun MyPlaylistsScreen(openPlaylist: (String) -> Unit) {
    val playlists by MyPlaylistStore.playlists.collectAsState()
    var naming by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("My playlists", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { naming = true }) {
                    Icon(Icons.Default.Add, null)
                    Text(" New playlist")
                }
            }
        }
        if (playlists.isEmpty()) item {
            EmptyMessage("No playlists yet.\n\nMake one here, or long-press a video (or use Save under a video) and " +
                "choose Save to playlist.")
        }
        items(playlists, key = { it.id }) { p -> PlaylistCard(p) { openPlaylist(p.id) } }
    }
    if (naming) PlaylistNameDialog("New playlist", "", "Create", onDismiss = { naming = false }) { name ->
        naming = false
        MyPlaylistStore.create(name)?.let(openPlaylist)
    }
}

@Composable
private fun PlaylistCard(p: MyPlaylist, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF111A32))) {
            p.items.firstOrNull()?.thumbnail?.let {
                AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(count(p.items.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One of my playlists: play, shuffle, rename, delete, share (public app), and reorder / remove its videos. */
@Composable
fun MyPlaylistScreen(id: String, openVideo: (String) -> Unit, onGone: () -> Unit) {
    val playlists by MyPlaylistStore.playlists.collectAsState()
    val p = playlists.firstOrNull { it.id == id }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (p == null) {
        EmptyMessage("This playlist was deleted.")
        return
    }
    val videos = p.videos
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { renaming = true }) { Icon(Icons.Default.Edit, "Rename") }
                    IconButton(onClick = { deleting = true }) { Icon(Icons.Default.Delete, "Delete playlist") }
                }
                Text(count(videos.size) + " · only you (and this profile on your other devices)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (videos.isNotEmpty()) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { PlayerConnection.playAll(videos) }) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(" Play all")
                    }
                    OutlinedButton(onClick = { PlayerConnection.playAll(videos.shuffled()) }) {
                        Icon(Icons.Default.Shuffle, null)
                        Text(" Shuffle")
                    }
                }
                // Circles (public app only): share this playlist with friends or by a link (a snapshot; share again to update).
                WhoCanSeeThisButton(p.title, p.shareKey, videos)
            }
            HorizontalDivider()
        }
        if (videos.isEmpty()) item {
            EmptyMessage("No videos yet.\n\nLong-press a video (or use Save under a video) and choose Save to playlist.")
        }
        itemsIndexed(videos, key = { _, v -> v.url }) { index, video ->
            val last = videos.lastIndex
            VideoRowWithMenu(
                video,
                onClick = { PlayerConnection.playAll(videos, index); openVideo(video.url) },
                extra = buildList {
                    if (index > 0) add("Move to top" to { MyPlaylistStore.move(id, index, 0) })
                    if (index > 0) add("Move up" to { MyPlaylistStore.move(id, index, index - 1) })
                    if (index < last) add("Move down" to { MyPlaylistStore.move(id, index, index + 1) })
                    if (index < last) add("Move to bottom" to { MyPlaylistStore.move(id, index, last) })
                    add("Remove from playlist" to {
                        // Removed at once, with Undo (no dialog).
                        MyPlaylistStore.remove(id, video.url)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            if (snackbar.showSnackbar("Removed from ${p.title}", actionLabel = "Undo",
                                    duration = androidx.compose.material3.SnackbarDuration.Long) ==
                                androidx.compose.material3.SnackbarResult.ActionPerformed) MyPlaylistStore.restore(id, video.url)
                        }
                    })
                },
            )
        }
    }
    androidx.compose.material3.SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    if (renaming) PlaylistNameDialog("Rename playlist", p.title, "Rename", onDismiss = { renaming = false }) { name ->
        MyPlaylistStore.rename(id, name)
        renaming = false
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Delete \"${p.title}\"?") },
        text = { Text("The playlist goes away on all your synced devices. The videos themselves stay on YouTube." +
            if (app.bipplay.data.Circles.ENABLED) " If you shared it with friends or by a link, stop that in " +
                "Settings → Shared outside the family." else "") },
        confirmButton = { TextButton(onClick = { deleting = false; MyPlaylistStore.delete(id); onGone() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
    )
}
