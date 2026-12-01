package app.bipplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.bipplay.data.PlaylistDetails
import app.bipplay.data.YouTube
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.launch

class PlaylistViewModel(private val url: String) : ViewModel() {
    var details by mutableStateOf<PlaylistDetails?>(null)
    var error by mutableStateOf<String?>(null)

    init { load() }

    fun load() {
        error = null
        viewModelScope.launch {
            runCatching { YouTube.playlist(url) }
                .onSuccess { details = it }
                .onFailure { error = it.friendly() }
        }
    }
}

@Composable
fun PlaylistScreen(url: String, openVideo: (String) -> Unit) {
    val vm: PlaylistViewModel = viewModel(key = url) { PlaylistViewModel(url) }
    val d = vm.details

    when {
        vm.error != null -> ErrorMessage(vm.error!!) { vm.load() }
        d == null -> Loading()
        else -> LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(Modifier.padding(12.dp)) {
                    Text(d.name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${d.uploader} • ${d.videos.size} videos",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = { PlayerConnection.playAll(d.videos) }) {
                            Icon(Icons.Default.PlayArrow, null)
                            Text(" Play all")
                        }
                        OutlinedButton(onClick = { PlayerConnection.playAll(d.videos.shuffled()) }) {
                            Icon(Icons.Default.Shuffle, null)
                            Text(" Shuffle")
                        }
                    }
                    // Circles (public app only): share this playlist with friends or by a link.
                    WhoCanSeeThisButton(d.name, app.bipplay.data.CircleWords.shareKey(d.url), d.videos)
                }
                HorizontalDivider()
            }
            itemsIndexed(d.videos) { index, video ->
                VideoRowWithMenu(
                    video,
                    // Tapping a video plays the playlist from there, then opens the player.
                    onClick = {
                        PlayerConnection.playAll(d.videos, index)
                        openVideo(video.url)
                    },
                )
            }
        }
    }
}
