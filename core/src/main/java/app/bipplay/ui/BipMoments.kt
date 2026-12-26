package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bipplay.data.VideoItem
import app.bipplay.data.withoutShortsIfHidden
import app.bipplay.data.Profiles
import app.bipplay.data.RecEvents
import app.bipplay.data.InterestStore
import app.bipplay.data.LikeStore

/** Pick a little viewing moment rather than an endless feed. Local state, no autoplay or download. */
@Composable
fun BipMoments(profileId: String, recommendations: List<MomentPick>,
               episodes: List<Pair<VideoItem, String>>, watchedUrls: Set<String>,
               openVideo: (VideoItem) -> Unit, modifier: Modifier = Modifier) {
    val me by Profiles.current.collectAsState()
    // Only the adult profile's own already-vetted feed is used in this first release.
    if (me.id != profileId || me.isKid || me.isGuest) return
    var minutes by rememberSaveable(profileId) { mutableStateOf(0) }
    var pickIndex by rememberSaveable(profileId) { mutableStateOf(0) }
    val interests by InterestStore.state.collectAsState()
    val likes by LikeStore.likes.collectAsState()
    fun allowed(v: VideoItem) = listOf(v).withoutShortsIfHidden().isNotEmpty() &&
        v.url !in interests.notInterested && v.uploader !in interests.blockedChannels &&
        (likes[v.url]?.rating ?: 0) >= 0
    val candidates = BipMomentPolicy.picks(recommendations.filter { allowed(it.video) },
        episodes.filter { allowed(it.first) }, minutes, watchedUrls)
    val pick = candidates.getOrNull(if (candidates.isEmpty()) 0 else pickIndex.mod(candidates.size))
    val shape = RoundedCornerShape(28.dp)
    val primary = MaterialTheme.colorScheme.primary
    val base = MaterialTheme.colorScheme.surfaceContainer
    Column(modifier.fillMaxWidth().clip(shape)
        .background(Brush.verticalGradient(listOf(lerp(base, primary, .13f), base)))
        .border(1.dp, primary.copy(alpha = .38f), shape)
        .padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Bip Moments", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("How much time do you have?", style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BipMomentPolicy.minutes.forEach { m ->
                var focused by remember(m) { mutableStateOf(false) }
                FilterChip(selected = minutes == m, onClick = { minutes = m; pickIndex = 0 },
                    label = { Text("$m min") }, colors = activeChipColors(),
                    modifier = Modifier.onFocusChanged { focused = it.isFocused }
                        .border(if (focused) 3.dp else 0.dp,
                            if (focused) BipColors.RemoteFocus else Color.Transparent, RoundedCornerShape(10.dp)))
            }
        }
        if (minutes == 0) {
            Text("One good video for the time you have. You decide when to play.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (pick == null) {
            Text("No known-length video fits yet. Choose more time or browse your feed.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Column(Modifier.fillMaxWidth().bipEntrance(pick.video.url, slide = 4f),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                // Cap the hero width on television/tablet so it does not overwhelm the shelf.
                Box(Modifier.widthIn(max = 480.dp).fillMaxWidth().aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    AsyncImage(bipThumbnail(pick.video.thumbnail), null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize())
                    Text(formatDuration(pick.video.durationSec), color = Color.White,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                            .background(Color(0xCC10172B), RoundedCornerShape(8.dp)).padding(7.dp))
                }
                Text(pick.video.title, style = MaterialTheme.typography.titleLarge, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(pick.video.uploader, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(pick.reason.ifBlank { "From your recommendations" } + " · Fits your $minutes minutes",
                    style = MaterialTheme.typography.bodyMedium, color = primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MomentButton("Watch", primary = true) {
                        if (Profiles.currentId == profileId && !Profiles.current.value.isKid && !Profiles.current.value.isGuest && allowed(pick.video)) {
                            if (!pick.nextEpisode) RecEvents.opened(pick.video.url)
                            openVideo(pick.video)
                        }
                    }
                    if (candidates.size > 1) MomentButton("Another pick", primary = false) { pickIndex++ }
                    MomentButton("Clear", primary = false) { minutes = 0; pickIndex = 0 }
                }
            }
        }
    }
}

@Composable
private fun MomentButton(label: String, primary: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val modifier = Modifier.onFocusChanged { focused = it.isFocused }
        .border(if (focused) 3.dp else 0.dp,
            if (focused) BipColors.RemoteFocus else Color.Transparent, RoundedCornerShape(28.dp))
    if (primary) Button(onClick = onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}
