package app.bipplay.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.bipplay.data.Profiles
import app.bipplay.data.Resolved
import app.bipplay.data.StreamKind
import app.bipplay.data.UnifiedSearch
import app.bipplay.data.VideoItem
import app.bipplay.download.DownloadKind
import app.bipplay.sources.Credit
import app.bipplay.sources.PodcastFeed
import app.bipplay.sources.PodcastFeeds
import app.bipplay.sources.SearchFilter
import app.bipplay.sources.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Screens and pieces for the legal sources (docs/SOURCES.md), shared by the phone and the TV.

/** Under the player: who made it, the licence, where it comes from (tap: the item's page). */
@Composable
fun SourceCreditBlock(origin: Credit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    if (origin.source == app.bipplay.sources.SourceId.OURS) {
        // The family's own video: where it comes from, nothing to open, no licence line.
        Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(origin.attribution, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        return
    }
    Column(
        modifier
            .fillMaxWidth()
            .clickable {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(origin.pageUrl))) }
            }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text("From ${origin.source.label}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(origin.attribution, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull("Licence: ${origin.licence.name}", origin.note).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "All · YouTube · NASA · Archive · Commons · PeerTube · Podcasts". */
@Composable
fun SourceFilterRow(selected: SearchFilter, onSelect: (SearchFilter) -> Unit) {
    // "Ours" only when the home server has the family's videos (else it simply isn't there).
    val ours by (Sources.ours?.available ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { Sources.ours?.all() } } }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchFilter.entries.filter { it != SearchFilter.OURS || ours || selected == it }.forEach { f ->
            FilterChip(selected = f == selected, onClick = { onSelect(f) }, label = { Text(f.label) })
        }
    }
}

/** A kid's harmful search, or nothing safe found: a gentle line, ideas to tap, a few safe videos. */
@Composable
fun SomethingElsePanel(se: UnifiedSearch.SomethingElse, onIdea: (String) -> Unit, openVideo: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(se.message, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                se.ideas.forEach { idea -> AssistChip(onClick = { onIdea(idea) }, label = { Text(idea) }) }
            }
            Spacer(Modifier.height(8.dp))
        }
        items(se.featured) { v -> VideoRow(v, onClick = { openVideo(v.url) }) }
    }
}

/** What a legal source lets you keep: its own files, as published (empty when it doesn't allow it). */
data class SourceDownloadOption(val label: String, val kind: DownloadKind, val height: Int?)

fun sourceDownloadOptions(r: Resolved): List<SourceDownloadOption> {
    if (r.origin?.downloadAllowed != true) return emptyList()
    val video = r.streams.filter { it.kind != StreamKind.AUDIO }.distinctBy { it.height }.sortedByDescending { it.height }
        .map { SourceDownloadOption("Video ${if (it.height > 0) "${it.height}p " else ""}(${it.container.uppercase()})", DownloadKind.VIDEO, it.height) }
    val audio = r.streams.filter { it.kind == StreamKind.AUDIO }.take(1)
        .map { SourceDownloadOption("Audio (${it.container.uppercase()})", DownloadKind.AUDIO, null) }
    return video + audio
}

/**
 * Podcasts: the feeds added on this device and their latest episodes; add any HTTPS feed, or a
 * suggested one. Grown-ups only add feeds (a kid sees the episodes the kids rules allow, in search).
 */
@Composable
fun PodcastsScreen(openVideo: (String) -> Unit) {
    val feeds by PodcastFeeds.list.collectAsState()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf<List<PodcastFeed>>(emptyList()) }
    var open by remember { mutableStateOf<String?>(null) }
    val kid = Profiles.isKid
    LaunchedEffect(feeds) {
        loaded = withContext(Dispatchers.IO) {
            feeds.mapNotNull { url -> runCatching { Sources.podcasts?.feed(url) }.getOrNull() }
        }
    }
    val context = LocalContext.current
    val suggestions = remember { runCatching { app.bipplay.sources.PodcastSuggestions.parse(
        context.assets.open("sources/podcasts.json").bufferedReader().use { it.readText() }) }.getOrDefault(emptyList()) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text("Podcasts", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
            Text(
                "Episodes play as their show publishes them, from the show's own servers (sponsor messages included).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (!kid) item {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input, onValueChange = { input = it; message = null }, singleLine = true,
                    placeholder = { Text("Feed address (https://…)") }, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = {
                    val url = input.trim()
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            val kept = PodcastFeeds.add(url) ?: return@withContext "Use an https:// feed address"
                            runCatching { Sources.podcasts?.feed(kept) }.fold(
                                { null },
                                { PodcastFeeds.remove(kept); "That address isn't a podcast feed (${it.message})" },
                            )
                        }
                        message = ok
                        if (ok == null) input = ""
                    }
                }) { Icon(Icons.Default.Add, "Add feed") }
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
            val notAdded = suggestions.filter { s -> feeds.none { s.matches(it) } }
            if (notAdded.isNotEmpty()) {
                Text("Suggested", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(16.dp, 8.dp))
                notAdded.forEach { s ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.bodyMedium)
                            Text(listOfNotNull(s.publisher, if (s.ads) "has sponsor messages" else "no ads").joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { PodcastFeeds.add(s.url) }) { Text("Add") }
                    }
                }
            }
        }
        if (feeds.isEmpty()) item { EmptyMessage(if (kid) "No podcasts yet. Ask a parent." else "No podcasts yet: add a feed above.") }
        loaded.forEach { feed ->
            item(key = feed.feedUrl) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = if (open == feed.feedUrl) null else feed.feedUrl }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(feed.image, 40)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(feed.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(feed.author, "${feed.episodes.size} episodes", if (feed.explicit) "explicit" else null)
                            .joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!kid) IconButton(onClick = { PodcastFeeds.remove(feed.feedUrl) }) { Icon(Icons.Default.Delete, "Remove") }
                }
            }
            if (open == feed.feedUrl && !kid) {
                items(feed.episodes.take(30), key = { it.url }) { e ->
                    VideoRow(Sources.toVideo(e), onClick = { openVideo(e.url) })
                }
            }
        }
    }
}

/** For a quick list of safe things to start with (search screen before typing). */
@Composable
fun FeaturedSources(kid: Boolean, openVideo: (String) -> Unit) {
    var items by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    LaunchedEffect(kid) {
        items = withContext(Dispatchers.IO) {
            runCatching {
                val found = Sources.featured(listOf(app.bipplay.sources.SourceId.BLENDER, app.bipplay.sources.SourceId.NASA), kids = kid)
                if (kid) app.bipplay.data.KidsSearch.judge(null, found, "browse").verdicts.filter { it.second.shown }.map { Sources.toVideo(it.first) }
                else found.map { Sources.toVideo(it) }
            }.getOrDefault(emptyList()).take(10)
        }
    }
    if (items.isEmpty()) return
    Column {
        Text("Free films and space videos", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(16.dp, 8.dp))
        items.forEach { v -> VideoRow(v, onClick = { openVideo(v.url) }) }
    }
}

/**
 * Library: "Our videos", the family's own videos (from its photo library, through the home server),
 * newest first. Nothing at all when there are none to show (no home server, BipPic not linked or away).
 */
@Composable
fun OurVideosShelf(openVideo: (String) -> Unit) {
    val me by Profiles.current.collectAsState()
    var items by remember(me.id) { mutableStateOf<List<VideoItem>>(emptyList()) }
    LaunchedEffect(me.id) { items = withContext(Dispatchers.IO) { Sources.ourVideos() } }
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Our videos", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        androidx.compose.foundation.lazy.LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { it.url }) { v ->
                Column(Modifier.width(180.dp).clickable { openVideo(v.url) }) {
                    androidx.compose.foundation.layout.Box {
                        coil3.compose.AsyncImage(
                            model = v.thumbnail, contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(101.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                        if (v.durationSec > 0) Text(
                            formatDuration(v.durationSec), style = MaterialTheme.typography.labelSmall,
                            color = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                                .background(androidx.compose.ui.graphics.Color(0xAA000000), androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                    Text(v.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}
