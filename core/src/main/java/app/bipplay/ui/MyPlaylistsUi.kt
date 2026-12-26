package app.bipplay.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.bipplay.data.MyPlaylistStore
import app.bipplay.data.PlaylistOps
import app.bipplay.data.VideoItem
import app.bipplay.player.PlayerConnection

/*
 * My playlists (both builds): "Save to playlist" for one video, the name dialog, and a video row whose long
 * press offers "Add to queue" / "Save to playlist" (plus the screen's own actions).
 */

/** A playlist's name: new ("Create") or a rename ("Rename"). Calls [onDone] with the cleaned name. */
@Composable
fun PlaylistNameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val clean = PlaylistOps.cleanTitle(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(PlaylistOps.TITLE_MAX) }, singleLine = true,
                label = { Text("Name") }, modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(enabled = clean.isNotEmpty(), onClick = { onDone(clean) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Save to playlist: tick the playlists this video is in (tick again to take it out), or make a new one. */
@Composable
fun SaveToPlaylistDialog(video: VideoItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val playlists by MyPlaylistStore.playlists.collectAsState()
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        PlaylistNameDialog("New playlist", "", "Create", onDismiss = { naming = false }) { name ->
            val id = MyPlaylistStore.create(name)
            if (id == null) {
                Toast.makeText(context, "Too many playlists", Toast.LENGTH_SHORT).show()
            } else {
                MyPlaylistStore.add(id, video)
                Toast.makeText(context, "Saved to ${MyPlaylistStore.get(id)?.title ?: name}", Toast.LENGTH_SHORT).show()
            }
            onDismiss()
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save to playlist") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (playlists.isEmpty()) {
                    Text("No playlists yet. Make one: it stays on this phone (and your other devices, with a home server).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                playlists.forEach { p ->
                    val inIt = p.contains(video.url)
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (inIt) MyPlaylistStore.remove(p.id, video.url)
                            else if (!MyPlaylistStore.add(p.id, video))
                                Toast.makeText(context, "This playlist is full", Toast.LENGTH_SHORT).show()
                        }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Checkbox(checked = inIt, onCheckedChange = null)
                        Column(Modifier.weight(1f)) {
                            Text(p.title, maxLines = 1)
                            Text(if (p.items.size == 1) "1 video" else "${p.items.size} videos",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = { naming = true }) { Text("New playlist") } },
    )
}

/**
 * A [VideoRow] whose long press opens a small menu: Add to queue, Save to playlist, then [extra] actions
 * (label to action) of the screen it's on.
 */
@Composable
fun VideoRowWithMenu(
    video: VideoItem,
    onClick: () -> Unit,
    showUploader: Boolean = true,
    progress: Float? = null,
    extra: List<Pair<String, () -> Unit>> = emptyList(),
    compact: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf(false) }
    Box {
        VideoRow(video, onClick = onClick, showUploader = showUploader, onLongClick = { menu = true }, progress = progress, compact = compact)
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Add to queue") }, onClick = { menu = false; PlayerConnection.enqueue(video) })
            DropdownMenuItem(text = { Text("Save to playlist") }, onClick = { menu = false; save = true })
            extra.forEach { (label, action) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; action() })
            }
        }
    }
    if (save) SaveToPlaylistDialog(video) { save = false }
}
