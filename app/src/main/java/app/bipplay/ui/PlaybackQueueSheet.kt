package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bipplay.player.PlayerConnection

/**
 * The real play queue owned by the playback service: the current video plus everything
 * added with "Add to queue" / long-press. Reachable from the player and the mini-player.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackQueueSheet(onDismiss: () -> Unit) {
    val items by PlayerConnection.queue.collectAsState()
    val currentIndex = items.indexOfFirst { it.current }
    val upcoming = (items.size - 1 - currentIndex).coerceAtLeast(0)
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { if (currentIndex > 0) listState.scrollToItem(currentIndex) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Up next", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (upcoming == 1) "1 video queued" else "$upcoming videos queued",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (upcoming > 0) {
                TextButton(onClick = { PlayerConnection.clearUpcoming() }) { Text("Clear") }
            }
        }
        Text(
            "Add videos with the + button or a long press. Swipe a video sideways to remove it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (items.isEmpty()) {
            Text("Nothing is playing", modifier = Modifier.padding(24.dp))
        } else {
            LazyColumn(state = listState) {
                itemsIndexed(items, key = { i, item -> "$i-${item.url}" }) { index, item ->
                    val played = index < currentIndex
                    val row: @Composable () -> Unit = { Row(
                        Modifier.fillMaxWidth()
                            .background(if (item.current) Color(0x2234D8F0) else Color.Transparent)
                            .clickable {
                                PlayerConnection.playAt(index)
                                onDismiss()
                            }
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.width(96.dp).aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(6.dp)).background(Color.Black),
                        ) {
                            AsyncImage(
                                model = item.artwork,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().height(54.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = if (item.current) FontWeight.Bold else FontWeight.Normal,
                                color = when {
                                    item.current -> MaterialTheme.colorScheme.primary
                                    played -> MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                if (item.current) "Now playing" else item.uploader,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        if (!item.current) {
                            Column {
                                IconButton(
                                    enabled = index > 0,
                                    onClick = { PlayerConnection.moveInQueue(index, index - 1) },
                                ) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move up") }
                                IconButton(
                                    enabled = index < items.lastIndex,
                                    onClick = { PlayerConnection.moveInQueue(index, index + 1) },
                                ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move down") }
                            }
                            IconButton(onClick = { PlayerConnection.removeFromQueue(index) }) {
                                Icon(Icons.Default.Close, contentDescription = "Remove from queue")
                            }
                        }
                    } }
                    if (item.current) {
                        row()
                    } else {
                        // Swipe a queued video sideways to remove it.
                        SwipeToDismissBox(
                            state = rememberSwipeToDismissBoxState(),
                            backgroundContent = {
                                Box(
                                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer)
                                        .padding(horizontal = 24.dp),
                                    contentAlignment = Alignment.CenterEnd,
                                ) { Icon(Icons.Default.Delete, contentDescription = null) }
                            },
                            onDismiss = { PlayerConnection.removeFromQueue(index) },
                        ) {
                            Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)) { row() }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
