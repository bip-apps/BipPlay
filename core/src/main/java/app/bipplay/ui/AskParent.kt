package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import app.bipplay.data.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Ask a parent" (kid profiles): a video the home server held back (a reason to doubt it, never
 * "not made for kids") can be requested; a parent allows it (this video or the whole channel) or
 * says no, from their phone. The answer appears here by itself.
 */
object KidsAsks {
    /** url -> "pending" / "allowed" / "refused" (this kid's requests). */
    val status = MutableStateFlow<Map<String, String>>(emptyMap())
    private var refreshedAt = 0L

    suspend fun ask(url: String, title: String? = null, uploader: String? = null, uploaderUrl: String? = null,
                    thumbnail: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val a = ServerClient.kidsAsk(url, title, uploader, uploaderUrl, thumbnail)
            status.value = status.value + (a.url to a.status)
        }
    }

    /** The kid's requests and answers (at most every 10 s). */
    suspend fun refresh(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!Profiles.isKid) return@withContext
        if (!force && System.currentTimeMillis() - refreshedAt < 10_000) return@withContext
        refreshedAt = System.currentTimeMillis()
        runCatching { ServerClient.kidsAsks() }.onSuccess { list ->
            val before = status.value
            val now = list.associate { it.url to it.status }
            status.value = now
            // Bip tells the kid as soon as a parent answers.
            now.entries.firstOrNull { (url, st) -> before[url] == "pending" && st != "pending" }?.let { (_, st) ->
                withContext(Dispatchers.Main) { Bip.parentSaid(st == "allowed") }
            }
        }
    }
}

/** Waits for a parent's answer while a request is pending (checks every 20 s). */
@Composable
private fun rememberAskStatus(url: String): String? {
    val all by KidsAsks.status.collectAsState()
    val s = all[url]
    LaunchedEffect(url, s) {
        KidsAsks.refresh()
        while (KidsAsks.status.value[url] == "pending") {
            delay(20_000)
            KidsAsks.refresh(force = true)
        }
    }
    return s
}

/** A held-back search result: blurred picture, title, and Ask a parent (or the answer). */
@Composable
fun HeldVideoRow(video: VideoItem, onOpen: () -> Unit) {
    val status = rememberAskStatus(video.url)
    if (status == "allowed") {
        VideoRow(video.copy(held = false), onClick = onOpen)
        return
    }
    if (status == "refused") return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(18.dp)).background(Color(0xFF111A32)),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = video.thumbnail, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(28.dp),
            )
            Box(Modifier.fillMaxSize().background(Color(0x99000000)))
            AskParentButton(video.url, video.title, video.uploader, video.uploaderUrl, video.thumbnail, status)
        }
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 12.dp)) {
            Text(video.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(5.dp))
            Text(video.uploader, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                color = MaterialTheme.colorScheme.secondary)
        }
    }
}

/** Shown instead of the video when the home server held it back (player / video page). */
@Composable
fun AskParentPanel(url: String, onAllowed: () -> Unit) {
    val status = rememberAskStatus(url)
    LaunchedEffect(status) { if (status == "allowed") onAllowed() }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            when (status) {
                "refused" -> "A parent said no to this one. Let's find another video!"
                else -> "A parent needs to say OK before you watch this one."
            },
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
        )
        if (status != "refused") AskParentButton(url, null, null, null, null, status)
    }
}

@Composable
private fun AskParentButton(url: String, title: String?, uploader: String?, uploaderUrl: String?, thumbnail: String?,
                            status: String?) {
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (status == "pending") {
            OutlinedButton(onClick = {}, enabled = false) { Text("Asked ✓ · waiting for a parent") }
        } else {
            Button(enabled = !sending, onClick = {
                sending = true
                scope.launch {
                    KidsAsks.ask(url, title, uploader, uploaderUrl, thumbnail).onFailure { error = it.friendly() }
                    sending = false
                }
            }) { Text(if (sending) "Asking…" else "🙋 Ask a parent") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

/** True when a kid's video was held back by the home server (a parent can allow it). */
fun Throwable.asksParent(): Boolean {
    var t: Throwable? = this
    while (t != null) {
        if (t is ServerClient.ServerException && t.askParent) return true
        if (t is app.bipplay.data.KidsGuard.NotForKids && t.askParent) return true
        t = t.cause
    }
    return false
}
