package app.bipplay.ui

import app.bipplay.data.withoutShortsIfHidden
import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import app.bipplay.data.ChannelDetails
import app.bipplay.data.Subscription
import app.bipplay.data.SubscriptionStore
import app.bipplay.data.YouTube
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.launch

class ChannelViewModel(private val url: String) : ViewModel() {
    var details by mutableStateOf<ChannelDetails?>(null)
    var error by mutableStateOf<String?>(null)

    init { load() }

    fun load() {
        error = null
        viewModelScope.launch {
            runCatching { YouTube.channel(url) }
                .onSuccess { details = it }
                .onFailure { error = it.friendly() }
        }
    }
}

@Composable
fun ChannelScreen(url: String, openVideo: (String) -> Unit) {
    val vm: ChannelViewModel = viewModel(key = url) { ChannelViewModel(url) }
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val d = vm.details

    when {
        vm.error != null -> ErrorMessage(vm.error!!) { vm.load() }
        d == null -> Loading()
        else -> LazyColumn(Modifier.fillMaxSize()) {
            item {
                if (d.banner != null) {
                    AsyncImage(
                        model = d.banner,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(6f)
                            .background(Color.DarkGray),
                    )
                }
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(d.avatar, 64)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = MaterialTheme.typography.titleLarge)
                        if (d.subscribers >= 0) {
                            Text(
                                "${formatCount(d.subscribers)} subscribers",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    // Subscribe with the URL we navigated with, so it matches the uploader URL on videos.
                    val subscribed = subs.any { it.url == url || it.url == d.url }
                    SubscribeButton(subscribed) {
                        val existing = subs.firstOrNull { it.url == url || it.url == d.url }
                        SubscriptionStore.toggle(existing ?: Subscription(d.url, d.name, d.avatar))
                    }
                }
                if (d.videos.isNotEmpty()) {
                    Row(Modifier.padding(horizontal = 12.dp)) {
                        Button(onClick = { PlayerConnection.playAll(d.videos) }) { Text("Play all") }
                    }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }
            if (d.videos.isEmpty()) {
                item { EmptyMessage("No videos") }
            }
            items(d.videos.withoutShortsIfHidden()) { video ->
                VideoRow(
                    video,
                    onClick = { openVideo(video.url) },
                    showUploader = false,
                    onLongClick = { PlayerConnection.enqueue(video) },
                )
            }
        }
    }
}
