package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bipplay.data.HistoryEntry
import app.bipplay.data.ResumeRules
import app.bipplay.data.VideoItem
import app.bipplay.sources.LicenceKind

/** One card on a "Continue watching" shelf: a video started here, or the next episode the server found. */
data class ShelfCard(
    val url: String,
    val title: String,
    val thumbnail: String?,
    /** 0..1 watched, or null (not started yet, e.g. the next episode). */
    val progress: Float?,
    val label: String,
)

object HomeShelf {
    /**
     * Videos started on this device first (with how far you got), then the server's "resume / next episode"
     * picks that aren't already there. One shelf, newest first, never the same video twice.
     */
    fun continueCards(history: List<HistoryEntry>, fromServer: List<Pair<VideoItem, String>>, limit: Int = 12): List<ShelfCard> {
        val local = ResumeRules.shelf(history, limit).map { h ->
            ShelfCard(h.url, h.title, h.thumbnail,
                if (h.durationMs > 0) (h.positionMs.toFloat() / h.durationMs).coerceIn(0f, 1f) else null,
                "From " + ResumeRules.clock(h.positionMs))
        }
        val seen = local.map { it.url }.toHashSet()
        val server = fromServer.filter { seen.add(it.first.url) }.map { (v, reason) ->
            ShelfCard(v.url, v.title, v.thumbnail, null, reason)
        }
        return (local + server).take(limit)
    }

    /** Separate true resuming from episode offers: a possible match is never presented as confirmed. */
    fun resumeCards(history: List<HistoryEntry>, fromServer: List<Pair<VideoItem, String>>): List<ShelfCard> =
        continueCards(history, fromServer.filter { it.second.startsWith("Continue") })

    fun episodeCards(history: List<HistoryEntry>, fromServer: List<Pair<VideoItem, String>>, strong: Boolean): List<ShelfCard> {
        val seen = history.map { it.url }.toHashSet()
        return fromServer.filter { (v, reason) ->
            val isEpisode = reason.startsWith("Next episode") || reason.startsWith("Possible next episode")
            isEpisode && (reason.startsWith("Next episode available") == strong) && seen.add(v.url)
        }.take(4).map { (video, reason) ->
            ShelfCard(video.url, video.title, video.thumbnail, null,
                if (strong) reason.substringAfter(" · ", "Next episode") + " · " + video.uploader
                else video.uploader.ifBlank { "Check source" })
        }
    }

    /** "Good evening, Sam" (no name for the shared Home profile; a plain welcome for guests). */
    fun greeting(hour: Int, name: String?, guest: Boolean = false): String {
        val part = when (hour) {
            in 5..11 -> "Good morning"
            in 12..17 -> "Good afternoon"
            in 18..22 -> "Good evening"
            else -> "Hello"
        }
        if (guest) return "Welcome"
        val n = name?.trim().orEmpty()
        return if (n.isEmpty() || n.equals("Home", ignoreCase = true)) part else "$part, $n"
    }
}

/** A section title on Home: bigger and calmer than a list header, with an optional line under it. */
@Composable
fun HomeSectionTitle(title: String, subtitle: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}

/** The top of Home: a greeting, and one quiet button to change what you like. */
@Composable
fun HomeGreeting(subtitle: String?, onEdit: (() -> Unit)?) {
    val me by app.bipplay.data.Profiles.current.collectAsState()
    val text = remember(me.id) {
        HomeShelf.greeting(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), me.name, me.isGuest)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onEdit != null) TextButton(onClick = onEdit) { Text("My interests") }
    }
}

/** "Continue watching": big friendly cards in a row, with how far you got. */
@Composable
fun ContinueShelf(cards: List<ShelfCard>, openVideo: (String) -> Unit, title: String = "Continue watching",
                  subtitle: String? = null, compact: Boolean = false) {
    if (cards.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        HomeSectionTitle(title, subtitle)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(cards, key = { "shelf:" + it.url }) { c ->
                Column(
                    Modifier.width(if (compact) 164.dp else 240.dp).clip(RoundedCornerShape(if (compact) 12.dp else 22.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { openVideo(c.url) },
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        AsyncImage(bipThumbnail(c.thumbnail), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        // A round play badge: "tap to carry on".
                        Box(
                            Modifier.align(Alignment.Center).size(if (compact) 34.dp else 44.dp).clip(CircleShape).background(Color(0xCC0A1022)),
                            contentAlignment = Alignment.Center,
                        ) { Text("▶", color = Color.White, style = MaterialTheme.typography.titleMedium) }
                        if (c.progress != null) LinearProgressIndicator(
                            progress = { c.progress },
                            modifier = Modifier.fillMaxWidth().height(4.dp).align(Alignment.BottomCenter),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color(0x66000000),
                        )
                    }
                    Column(Modifier.padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 6.dp else 10.dp)) {
                        Text(c.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(5.dp))
                        Text(c.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

/**
 * "Free & open to watch" on Home (owner, 2026-12-04: "more content, legal content"): featured items from
 * the legal sources (NASA, Blender films, Internet Archive, Wikimedia Commons, PeerTube), each card saying
 * where it's from and its licence. Kids get only what the kids rules show. Kept 30 minutes per profile,
 * so Home doesn't ask the sources again on every visit.
 */
object FreeAndOpen {
    private const val KEEP_MS = 30 * 60_000L
    private val ids = listOf(
        app.bipplay.sources.SourceId.BLENDER, app.bipplay.sources.SourceId.NASA,
        app.bipplay.sources.SourceId.ARCHIVE, app.bipplay.sources.SourceId.COMMONS,
        app.bipplay.sources.SourceId.PEERTUBE,
    )
    @Volatile private var kept: Triple<String, Long, List<ShelfCard>>? = null

    /** "NASA · Public domain", "Blender open movies · CC BY 3.0", "PeerTube · Shared by its creator". */
    fun label(source: String, licence: app.bipplay.sources.Licence): String {
        val short = when (licence.kind) {
            LicenceKind.PUBLIC_DOMAIN -> "Public domain"
            LicenceKind.CC0 -> "CC0"
            LicenceKind.COLLECTION_PERMISSION -> "Free to watch"
            LicenceKind.CREATOR_PUBLISHED -> "Shared by its creator"
            LicenceKind.FAMILY_OWN -> "Your family"
            else -> licence.name.takeIf { it.length <= 16 } ?: licence.kind.name.replace('_', ' ')
        }
        return "$source · $short"
    }

    suspend fun cards(kid: Boolean, profileId: String): List<ShelfCard> {
        kept?.let { (who, at, list) -> if (who == profileId && System.currentTimeMillis() - at < KEEP_MS && list.isNotEmpty()) return list }
        val list = runCatching {
            val found = app.bipplay.sources.Sources.featured(ids, kids = kid)
            val shown = if (kid) app.bipplay.data.KidsSearch.judge(null, found, "browse")
                .verdicts.filter { it.second.shown }.map { it.first } else found
            shown.take(16).map { item ->
                ShelfCard(item.url, item.title, item.thumbnail, null, label(item.source.label, item.credit.licence))
            }
        }.getOrDefault(emptyList())
        if (list.isNotEmpty()) kept = Triple(profileId, System.currentTimeMillis(), list)
        return list
    }
}

/** The "Free & open to watch" shelf (loads by itself; nothing shown until there is something). */
@Composable
fun FreeAndOpenShelf(openVideo: (String) -> Unit) {
    val me by app.bipplay.data.Profiles.current.collectAsState()
    var cards by remember(me.id) { mutableStateOf<List<ShelfCard>>(emptyList()) }
    LaunchedEffect(me.id) { cards = FreeAndOpen.cards(me.isKid, me.id) }
    ContinueShelf(cards, openVideo, title = "Free & open to watch",
        subtitle = "Films, space and science anyone may watch: public domain or open licences")
}
