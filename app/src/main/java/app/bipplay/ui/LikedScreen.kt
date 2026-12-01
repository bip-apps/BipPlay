package app.bipplay.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.bipplay.data.LikeStore
import app.bipplay.data.VideoItem
import app.bipplay.player.PlayerConnection

/** Videos you liked, newest first. Long press adds to the queue. */
@Composable
fun LikedScreen(openVideo: (String) -> Unit) {
    val likes by LikeStore.likes.collectAsState()
    val liked = likes.values.filter { it.rating > 0 }.sortedByDescending { it.updatedAt }
    Column(Modifier.fillMaxSize()) {
        Text(
            "Liked videos · ${liked.size}",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
        )
        // Circles (public app only): share this list with friends or by a link.
        androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 20.dp)) {
            WhoCanSeeThisButton("Videos I like", app.bipplay.data.CircleWords.shareKey(null), liked.map {
                VideoItem(url = it.url, title = it.title, uploader = it.uploader, uploaderUrl = it.uploaderUrl,
                    thumbnail = it.thumbnail, durationSec = 0, views = -1, uploadedText = null, uploadedEpochMs = null)
            })
        }
        if (liked.isEmpty()) {
            EmptyMessage("Nothing liked yet.\n\nTap 👍 Like under a video: it also teaches your “For you” feed.")
            return
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(liked, key = { it.url }) { l ->
                val video = VideoItem(
                    url = l.url, title = l.title, uploader = l.uploader, uploaderUrl = l.uploaderUrl,
                    thumbnail = l.thumbnail, durationSec = 0, views = -1,
                    uploadedText = null, uploadedEpochMs = null,
                )
                VideoRowWithMenu(
                    video,
                    onClick = { openVideo(l.url) },
                )
            }
        }
    }
}
