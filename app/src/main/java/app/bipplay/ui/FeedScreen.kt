package app.bipplay.ui

import app.bipplay.data.withoutShortsIfHidden
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import app.bipplay.data.InterestStore
import app.bipplay.data.Recommendation
import app.bipplay.data.Recommender
import app.bipplay.data.RecEvents
import app.bipplay.data.ServerClient
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.bipplay.R
import app.bipplay.data.Subscription
import app.bipplay.data.SubscriptionStore
import app.bipplay.data.SyncManager
import app.bipplay.player.PlayerConnection
import app.bipplay.data.VideoItem
import app.bipplay.data.YouTube
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Feed = "For you" (recommendations from the user's interests) or "Following" (subscriptions). */
@Composable
fun FeedScreen(
    openVideo: (String) -> Unit,
    openSearch: () -> Unit,
    openChannels: () -> Unit,
    openInterests: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val compactCards = !app.bipplay.data.Settings.largeFeedTiles
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp)
            .clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = openSearch).padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text("Search videos, channels or paste a link", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PrimaryTabRow(selectedTabIndex = tab) {
            listOf("For you", "Following").forEachIndexed { i, label ->
                val active = tab == i
                Tab(selected = active, onClick = { tab = i },
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
                    selectedContentColor = MaterialTheme.colorScheme.primary,
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(label, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().bipEntrance(tab)) {
            if (tab == 0) ForYouFeed(openVideo, openInterests, openSearch, openFollowing = { tab = 1 }, compactCards = compactCards)
            else FollowingFeed(openVideo, openSearch, openChannels, compactCards = compactCards)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForYouFeed(openVideo: (String) -> Unit, openInterests: () -> Unit, openSearch: () -> Unit,
                       openFollowing: () -> Unit, compactCards: Boolean, vm: ForYouViewModel = viewModel()) {
    val interests by InterestStore.state.collectAsState()
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val urls = subs.map { it.url }
    val hasInterests = interests.subtopics.isNotEmpty() || interests.custom.isNotEmpty()

    // Kids don't pick interests: their feed comes from their channels.
    if (!hasInterests && !app.bipplay.data.Profiles.isKid && !app.bipplay.data.Settings.serverConfigured) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("✨", style = MaterialTheme.typography.displayMedium)
            Spacer(Modifier.height(12.dp))
            Text("Your own recommendations", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "Choose interests for your own recommendations, or start by searching and following channels. " +
                    "The choice is yours.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = openInterests, modifier = Modifier.fillMaxWidth()) { Text("Choose what I like") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = openSearch, modifier = Modifier.fillMaxWidth()) { Text("Search videos") }
            TextButton(onClick = openFollowing, modifier = Modifier.fillMaxWidth()) { Text("Browse followed channels") }
        }
        return
    }

    val key = Triple(interests.subtopics, interests.custom, interests.languages)
    val suggestions by Recommender.suggestions.collectAsState()
    val shelves by Recommender.moodShelves.collectAsState()
    var mood by rememberSaveable { mutableStateOf<String?>(null) }
    val history by app.bipplay.data.HistoryStore.history.collectAsState()
    val me by app.bipplay.data.Profiles.current.collectAsState()
    LaunchedEffect(me.id, key, urls) { vm.refreshIfNeeded(key to urls, urls) }
    LaunchedEffect(me.id) {
        while (true) { vm.refreshEpisodes(); delay(120_000) }
    }
    val continueCards = remember(history, vm.continueItems) { HomeShelf.resumeCards(history, vm.continueItems) }
    val readyEpisodes = remember(history, vm.continueItems) { HomeShelf.episodeCards(history, vm.continueItems, strong = true) }
    val possibleEpisodes = remember(history, vm.continueItems) { HomeShelf.episodeCards(history, vm.continueItems, strong = false) }

    PullToRefreshBox(
        isRefreshing = vm.loading && vm.recs.isNotEmpty(),
        onRefresh = { vm.refresh(key to urls, urls) },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = rememberRememberedListState("feed")) {
                item(key = "greeting") {
                    HomeGreeting(subtitle = null, onEdit = if (!me.isKid) openInterests else null)
                }
                if (app.bipplay.data.Profiles.isKid) item { KidStars() }
                // Continue watching: started on this device (with how far), and the series autopilot (next episode).
                if (continueCards.isNotEmpty()) item(key = "continue-shelf") { ContinueShelf(continueCards, openVideo, compact = compactCards) }
                if (readyEpisodes.isNotEmpty()) item(key = "ready-episodes") {
                    ContinueShelf(readyEpisodes, openVideo, title = "Your next episode is here",
                        subtitle = "From the series you were watching", compact = compactCards)
                }
                if (!me.isKid && !me.isGuest) item(key = "bip-moments") {
                    BipMoments(me.id, vm.recs.withoutHiddenShorts().map { MomentPick(it.video, it.reason) },
                        vm.continueItems, history.filter { it.durationMs > 0 && it.positionMs >= it.durationMs * .9 }.map { it.url }.toSet(),
                        openVideo = { openVideo(it.url) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                }
                if (possibleEpisodes.isNotEmpty()) item(key = "possible-episodes") {
                    ContinueShelf(possibleEpisodes, openVideo, title = "Possible next episodes",
                        subtitle = "Check the channel before watching", compact = compactCards)
                }
                items(suggestions, key = { "suggest:" + it.label }) { s -> SuggestionCard(s) }
                item(key = "picked-title") {
                    HomeSectionTitle("Picked for you")
                }
                if (vm.recs.isEmpty()) item(key = "feed-status") {
                    when {
                        vm.loading -> Loading()
                        vm.error != null -> ErrorMessage(vm.error!!) { vm.refresh(key to urls, urls) }
                        else -> Column(Modifier.padding(16.dp)) {
                            Text("Nothing new yet", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { vm.refresh(key to urls, urls) }) { Text("Refresh") }
                        }
                    }
                }
                // Mood chips: All · 😌 Chill · 🎓 Learn · ... (from the home server's feed)
                if (shelves.isNotEmpty()) item {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(selected = mood == null, onClick = { mood = null }, label = { Text("All") },
                            colors = activeChipColors())
                        shelves.forEach { s ->
                            val id = s.id.removePrefix("mood:")
                            FilterChip(selected = mood == id, onClick = { mood = if (mood == id) null else id },
                                label = { Text(s.title) }, colors = activeChipColors())
                        }
                    }
                }
                // Six picks, then the free & open shelf (legal sources), then the rest of the picks.
                val picks = vm.recs.withoutHiddenShorts().filter { mood == null || it.mood == mood }
                items(picks.take(6), key = { it.video.url }) { rec -> RecommendedRow(rec, openVideo, vm, compactCards) }
                item(key = "free-and-open") { FreeAndOpenShelf(openVideo) }
                items(picks.drop(6), key = { it.video.url }) { rec -> RecommendedRow(rec, openVideo, vm, compactCards) }
        }
    }
}

/**
 * "Something new for you": a topic the home server's model noticed in what you watch, as a 3D
 * card that floats and tilts gently, with a light sweep, a bouncing emoji and two stacked cards
 * behind it for depth. "Yes, I'm interested!" celebrates for a moment, then adds the topic.
 */
@Composable
private fun SuggestionCard(s: ServerClient.SuggestedInterest) {
    val scope = rememberCoroutineScope()
    var added by remember(s.label) { mutableStateOf(false) }
    val dismiss = {
        InterestStore.dismissSuggestion(s.label)
        Recommender.suggestions.value = Recommender.suggestions.value - s
    }
    val accept: () -> Unit = {
        if (!added) {
            added = true
            scope.launch {
                kotlinx.coroutines.delay(1_300) // let the celebration play
                InterestStore.addCustom(s.query)
                Recommender.suggestions.value = Recommender.suggestions.value - s
            }
        }
    }
    val topic = s.label.trim().replaceFirstChar { it.titlecase() }
    val (emoji, accent) = remember(s.label) { interestLook(s.label + " " + s.query) }

    // Gentle, endless motion: tilt, float, light sweep, emoji bounce.
    val motion = rememberInfiniteTransition(label = "card3d")
    val tiltY by motion.animateFloat(-5f, 5f, infiniteRepeatable(tween(3_600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "tiltY")
    val tiltX by motion.animateFloat(2.5f, -2.5f, infiniteRepeatable(tween(4_400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "tiltX")
    val float by motion.animateFloat(0f, -6f, infiniteRepeatable(tween(2_200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "float")
    val sweep by motion.animateFloat(-1f, 2f, infiniteRepeatable(tween(3_200, easing = LinearEasing)), label = "sweep")
    val bounce by motion.animateFloat(1f, 1.12f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bounce")
    // A press pushes the card in a little; "yes" makes it pop.
    val pop by animateFloatAsState(if (added) 1.04f else 1f, spring(dampingRatio = 0.4f, stiffness = 300f), label = "pop")
    val shape = RoundedCornerShape(30.dp)

    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp, bottom = 22.dp)) {
        // Two cards "behind" it: the stack gives depth.
        Box(Modifier.matchParentSize().padding(horizontal = 26.dp).offset(y = 16.dp)
            .clip(shape).background(accent.copy(alpha = 0.16f)))
        Box(Modifier.matchParentSize().padding(horizontal = 13.dp).offset(y = 8.dp)
            .clip(shape).background(accent.copy(alpha = 0.28f)))
        Box(
            Modifier.fillMaxWidth()
                .graphicsLayer {
                    rotationY = if (added) 0f else tiltY
                    rotationX = if (added) 0f else tiltX
                    translationY = float * density
                    scaleX = pop; scaleY = pop
                    cameraDistance = 14f * density
                }
                .shadow(22.dp, shape, ambientColor = accent, spotColor = accent)
                .clip(shape)
                .background(Brush.linearGradient(listOf(accent, Color(0xFF6A3FD9), Color(0xFF1A1340))))
                .drawWithContent {
                    drawContent()
                    // A soft band of light sliding across the card.
                    val x = size.width * sweep
                    drawRect(Brush.linearGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent),
                        start = Offset(x - size.width * 0.35f, 0f), end = Offset(x, size.height),
                    ))
                }
                .border(1.5.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = 0.7f), Color.White.copy(alpha = 0.05f))), shape),
        ) {
            // Big soft emoji in the corner: the topic's own picture.
            Text(emoji, fontSize = 150.sp, modifier = Modifier.align(Alignment.TopEnd)
                .offset(x = 26.dp, y = (-18).dp).alpha(0.22f))
            Column(Modifier.padding(start = 22.dp, end = 10.dp, top = 18.dp, bottom = 20.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Text("✨ SOMETHING NEW FOR YOU", style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold, color = Color.White,
                        letterSpacing = 1.2.sp, modifier = Modifier.weight(1f).padding(top = 12.dp))
                    IconButton(onClick = dismiss) {
                        Icon(Icons.Default.Close, contentDescription = "No thanks", tint = Color.White.copy(alpha = 0.8f))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(76.dp).graphicsLayer { scaleX = bounce; scaleY = bounce }
                            .shadow(12.dp, CircleShape, spotColor = Color.Black)
                            .clip(CircleShape)
                            .background(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.12f)))),
                        contentAlignment = Alignment.Center,
                    ) { Text(emoji, fontSize = 40.sp) }
                    Spacer(Modifier.width(16.dp))
                    Text(topic, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold,
                        color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp))
                }
                if (s.examples.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text("Because you enjoyed", style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.85f))
                    s.examples.take(2).forEach { title ->
                        Row(
                            Modifier.padding(top = 6.dp, end = 12.dp).fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.22f))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(title, style = MaterialTheme.typography.bodyMedium, color = Color.White,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = accept,
                    modifier = Modifier.fillMaxWidth().padding(end = 12.dp).height(56.dp)
                        .shadow(10.dp, RoundedCornerShape(28.dp), spotColor = Color.Black),
                    shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1A1340)),
                ) {
                    Text(if (added) "Added to your interests! 🎉" else "Yes, I'm interested! 😍",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                }
                if (!added) {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White.copy(alpha = 0.85f)),
                    ) { Text("Not for me", maxLines = 1) }
                }
            }
            // Celebration: a burst of emoji over the card.
            if (added) Confetti(emoji, Modifier.matchParentSize())
        }
    }
}

/** A short burst of emoji flying up and fading out (the "yes!" moment). */
@Composable
private fun Confetti(emoji: String, modifier: Modifier) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(1_200, easing = LinearOutSlowInEasing)) }
    val pieces = remember { listOf(emoji, "🎉", "✨", "💫", emoji, "⭐", "🎊", "✨", emoji, "💖") }
    Box(modifier) {
        pieces.forEachIndexed { i, e ->
            val angle = (i / pieces.size.toFloat()) * 2f * Math.PI.toFloat()
            val p = progress.value
            Text(
                e, fontSize = 28.sp,
                modifier = Modifier.align(Alignment.Center).graphicsLayer {
                    translationX = kotlin.math.cos(angle) * 160.dp.toPx() * p
                    translationY = kotlin.math.sin(angle) * 110.dp.toPx() * p - 60.dp.toPx() * p
                    alpha = 1f - p
                    scaleX = 0.6f + p; scaleY = 0.6f + p
                    rotationZ = 180f * p * (if (i % 2 == 0) 1 else -1)
                },
            )
        }
    }
}

/** Kids: this week's learning stars, and how to get the next one. */
@Composable
private fun KidStars() {
    val me by app.bipplay.data.Profiles.current.collectAsState()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(22.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFFFFB86B), Color(0xFFFF8FB1))))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⭐", fontSize = 34.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                when (me.stars) { 0 -> "Earn your first star!"; 1 -> "1 star this week!"; else -> "${me.stars} stars this week!" },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = Color(0xFF2B1238),
            )
            Text("Finish a science, maths, space or story video to earn another.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFF2B1238).copy(alpha = 0.8f))
        }
    }
}

/** An emoji and a warm accent colour for a topic, from words in its name. */
private fun interestLook(text: String): Pair<String, Color> {
    // Word starts ("physic" -> physics); "=war" means that exact word only (not "software").
    val words = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    fun has(vararg keys: String) = keys.any { k ->
        if (k.startsWith("=")) words.any { it == k.drop(1) } else words.any { it.startsWith(k) }
    }
    return when {
        has("music", "song", "guitar", "piano", "musique", "chanson", "=rap", "concert") -> "🎵" to Color(0xFFFF8FB1)
        has("cook", "recipe", "food", "cuisine", "recette", "baking", "chef") -> "🍳" to Color(0xFFFFB86B)
        has("game", "gaming", "minecraft", "fortnite", "=jeu", "=jeux", "zelda", "nintendo") -> "🎮" to Color(0xFFAB8BFF)
        has("space", "rocket", "nasa", "astro", "espace", "planet") -> "🚀" to Color(0xFF8FB4FF)
        has("science", "physic", "chemi", "biolog", "experiment") -> "🔬" to Color(0xFF4EE9FA)
        has("football", "soccer", "sport", "basket", "tennis", "fitness", "workout", "gym") -> "⚽" to Color(0xFF93E6C0)
        has("travel", "voyage", "trip", "=city", "country") -> "✈️" to Color(0xFF6BD3FF)
        has("history", "histoire", "=war", "ancient", "empire") -> "🏛️" to Color(0xFFFFD36B)
        has("=art", "=arts", "drawing", "paint", "dessin", "design", "craft") -> "🎨" to Color(0xFFFF9F7A)
        has("tech", "code", "coding", "program", "computer", "=ai", "android", "smartphone") -> "💻" to Color(0xFF7FE0FF)
        has("=car", "=cars", "=auto", "moto", "voiture", "=engine") -> "🚗" to Color(0xFFFF8A80)
        has("animal", "nature", "wildlife", "=dog", "=dogs", "=cat", "=cats", "bird", "ocean") -> "🐾" to Color(0xFF93E6C0)
        has("film", "movie", "cinema", "=series", "trailer") -> "🎬" to Color(0xFFFFB86B)
        has("money", "finance", "invest", "stock", "business", "crypto") -> "📈" to Color(0xFF93E6C0)
        has("=news", "politic", "actualit") -> "📰" to Color(0xFF8FB4FF)
        has("comedy", "humour", "funny", "humor") -> "😂" to Color(0xFFFFD36B)
        else -> "✨" to Color(0xFFFFB86B)
    }
}

/**
 * Big Like (left) and Dislike (right) under a "For you" video: the strongest signal for the feed
 * (synced to the home server, which learns from it). Dislike also removes the video from the list.
 */
@Composable
private fun RateBar(video: VideoItem, onDisliked: () -> Unit) {
    val likes by app.bipplay.data.LikeStore.likes.collectAsState()
    val rating = likes[video.url]?.rating ?: 0
    fun rate(r: Int) {
        app.bipplay.data.LikeStore.rate(
            video.url, video.title, video.uploader, video.uploaderUrl, video.thumbnail,
            if (rating == r) 0 else r, // same button again = undo
        )
        SyncManager.schedule(delayMs = 5_000)
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RateButton(
            icon = if (rating > 0) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
            label = if (rating > 0) "Liked" else "Like",
            active = rating > 0,
            onClick = { rate(1) },
        )
        RateButton(
            icon = if (rating < 0) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
            label = "Not for me",
            active = rating < 0,
            onClick = { rate(-1); if (rating >= 0) onDisliked() },
        )
    }
}

@Composable
private fun RateButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp),
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 2.dp))
}

private fun List<Recommendation>.withoutHiddenShorts(): List<Recommendation> {
    val keep = map { it.video }.withoutShortsIfHidden().map { it.url }.toSet()
    return filter { it.video.url in keep }
}

/** A recommendation card; long press: add to queue, not interested, don't recommend channel. */
@Composable
private fun RecommendedRow(rec: Recommendation, openVideo: (String) -> Unit, vm: ForYouViewModel, compactCards: Boolean) {
    var menu by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf(false) }
    if (save) SaveToPlaylistDialog(rec.video) { save = false }
    LaunchedEffect(rec.video.url) { RecEvents.shown(rec.video.url) }
    Box {
        Column {
            VideoRow(
                rec.video,
                onClick = { RecEvents.opened(rec.video.url); openVideo(rec.video.url) },
                onLongClick = { menu = true },
                reason = rec.reason,
                compact = compactCards,
            )
            RateBar(rec.video, onDisliked = { vm.hide(rec.video.url) })
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Add to queue") }, onClick = {
                menu = false; PlayerConnection.enqueue(rec.video)
            })
            DropdownMenuItem(text = { Text("Save to playlist") }, onClick = { menu = false; save = true })
            DropdownMenuItem(text = { Text("Not interested") }, onClick = {
                menu = false; InterestStore.notInterested(rec.video.url); vm.hide(rec.video.url)
            })
            DropdownMenuItem(text = { Text("Don’t recommend " + rec.video.uploader) }, onClick = {
                menu = false; InterestStore.blockChannel(rec.video.uploader); vm.hideChannel(rec.video.uploader)
            })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FollowingFeed(openVideo: (String) -> Unit, openSearch: () -> Unit, openChannels: () -> Unit, compactCards: Boolean, vm: FeedViewModel = viewModel()) {
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val urls = subs.map { it.url }
    LaunchedEffect(urls) { vm.refreshIfNeeded(urls) }

    if (subs.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.app_logo),
                contentDescription = null,
                modifier = Modifier.size(100.dp),
            )
            Spacer(Modifier.height(20.dp))
            Text("Your video space", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Discover videos, subscribe to channels, and build a feed that follows your interests.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = openSearch, modifier = Modifier.fillMaxWidth()) {
                Text("Explore videos")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = openChannels, modifier = Modifier.fillMaxWidth()) {
                Text("Add or import channels")
            }
        }
        return
    }

    PullToRefreshBox(
        isRefreshing = vm.refreshing,
        onRefresh = {
            vm.refresh(urls)
            SyncManager.schedule(delayMs = 0)
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        if (vm.videos.isEmpty() && !vm.refreshing) {
            EmptyMessage("No videos yet. Pull down to refresh.")
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = rememberRememberedListState("feed-latest")) {
                item {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                        Text("Following", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            subs.size.toString() + " subscribed channels",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(vm.videos.withoutShortsIfHidden(), key = { it.url }) { video ->
                    VideoRowWithMenu(
                        video,
                        onClick = { openVideo(video.url) },
                        compact = compactCards,
                    )
                }
            }
        }
    }
}

@Composable
fun SubscriptionsScreen(openChannel: (String) -> Unit) {
    val context = LocalContext.current
    val subs by SubscriptionStore.subscriptions.collectAsState()
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val count = importNewPipeSubscriptions(context, uri)
            Toast.makeText(context, "Imported $count channels", Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${subs.size} channels",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }) {
                Icon(Icons.Default.FileOpen, null)
                Spacer(Modifier.width(6.dp))
                Text("Import from NewPipe")
            }
        }
        if (subs.isEmpty()) {
            EmptyMessage(
                "No subscriptions yet.\n\nIn NewPipe: Subscriptions → ⋮ → Export to → File, " +
                    "then import that file here.",
            )
        } else {
            LazyColumn(state = rememberRememberedListState("subs")) {
                items(subs, key = { it.url }) { sub ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { openChannel(sub.url) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(sub.avatar, 44)
                        Spacer(Modifier.width(12.dp))
                        Text(sub.name, modifier = Modifier.weight(1f))
                        IconButton(onClick = { SubscriptionStore.toggle(sub) }) {
                            Icon(Icons.Default.Close, "Unsubscribe")
                        }
                    }
                }
            }
        }
    }
}

/** Reads NewPipe's subscription export: {"subscriptions":[{"service_id":0,"url":..,"name":..}]} */
private fun importNewPipeSubscriptions(context: Context, uri: Uri): Int = runCatching {
    val text = context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
    val arr = JSONObject(text).getJSONArray("subscriptions")
    val subs = (0 until arr.length()).map { arr.getJSONObject(it) }
        .filter { it.optInt("service_id", 0) == 0 } // 0 = YouTube
        .mapNotNull { o ->
            val url = o.optString("url")
            if (url.startsWith("https://")) Subscription(url, o.optString("name"), null) else null
        }
    SubscriptionStore.addAll(subs)
}.getOrDefault(0)
