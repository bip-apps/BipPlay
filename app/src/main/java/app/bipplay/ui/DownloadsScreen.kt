package app.bipplay.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.bipplay.download.DownloadKind
import app.bipplay.download.DownloadManager
import app.bipplay.download.DownloadState

@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    val tasks by DownloadManager.tasks.collectAsState()

    if (tasks.isEmpty()) {
        EmptyMessage("Downloads appear here.\nFiles are saved to Downloads/BipPlay on your phone.")
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        items(tasks, key = { it.id }) { task ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = task.state == DownloadState.DONE && task.resultUri != null) {
                        val open = Intent(Intent.ACTION_VIEW)
                            .setDataAndType(Uri.parse(task.resultUri), task.mime)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { context.startActivity(open) }.onFailure {
                            Toast.makeText(context, "No app can open this file", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (task.kind == DownloadKind.AUDIO) Icons.Default.MusicNote else Icons.Default.Movie,
                    null,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(task.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    when (task.state) {
                        DownloadState.QUEUED -> Status("Waiting…")
                        DownloadState.DOWNLOADING -> {
                            LinearProgressIndicator(
                                progress = { task.progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Status("${(task.progress * 100).toInt()}%")
                        }
                        DownloadState.MERGING -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Status("Merging…")
                        }
                        DownloadState.DONE -> Status("Saved — tap to open")
                        DownloadState.FAILED -> Text(
                            "Failed: ${task.error}",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (task.state == DownloadState.FAILED) {
                    IconButton(onClick = { DownloadManager.retry(context, task.id) }) {
                        Icon(Icons.Default.Refresh, "Retry")
                    }
                }
                if (task.state == DownloadState.DONE || task.state == DownloadState.FAILED) {
                    IconButton(onClick = { DownloadManager.remove(task.id) }) {
                        Icon(Icons.Default.Close, "Remove from list")
                    }
                }
            }
        }
    }
}

@Composable
private fun Status(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
