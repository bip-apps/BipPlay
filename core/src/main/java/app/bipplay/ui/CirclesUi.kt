package app.bipplay.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.bipplay.data.CircleWords
import app.bipplay.data.Circles
import app.bipplay.data.FamilyInvite
import app.bipplay.data.FriendCircles
import app.bipplay.data.Pairing
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import app.bipplay.data.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Circles (public app only, Circles.ENABLED): "Who can see this?" on a playlist, "Shared outside the family"
 * in Settings, friends in the Family screen, and a friend's "Shared with you". The same words as the photo
 * app (BipPic). Every rule is the home server's: these screens only ask and say what it answered.
 */

private val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
private val StopRed = Color(0xFFE5484D)

private fun nowS() = System.currentTimeMillis() / 1000

private fun circleIcon(name: String): ImageVector = when (name) {
    "family" -> Icons.Default.FamilyRestroom
    "friends" -> Icons.Default.Group
    else -> Icons.Default.Public
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("BipPlay link", text))
}

private fun send(context: Context, text: String, title: String) {
    context.startActivity(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title,
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
private fun QrBox(text: String) {
    val qr = remember(text) { Pairing.qr(text) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.background(Color.White).padding(8.dp)) {
            Image(qr, contentDescription = "QR code", modifier = Modifier.size(220.dp))
        }
    }
}

/** Sharing with friends or Others: always confirmed by a parent (HIGH; the server checks the PIN again). */
@Composable
private fun WithParentPin(onDismiss: () -> Unit, then: @Composable (String?) -> Unit) {
    var pin by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.HIGH,
            "Sharing outside the family needs a parent", onCancel = onDismiss) { pin = it }
    }
    pin?.let { then(it.ifEmpty { null }) }
}

// ------------------------------------------------------------------ "Who can see this?" on a playlist

/** A gentle warning (never a block) when the shared title looks like it has a family member's name in it. */
@Composable
private fun TitleNameWarning(title: String) {
    val profiles by Profiles.all.collectAsState()
    val me by Profiles.current.collectAsState()
    val name = remember(title, profiles, me) { CircleWords.nameInTitle(title, (profiles + me).map { it.name }) } ?: return
    Text(CircleWords.nameWarning(name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
}

/** The playlist's "Who can see this?" button: only in the public app, with a home server. */
@Composable
fun WhoCanSeeThisButton(title: String, key: String, videos: List<VideoItem>) {
    if (!Circles.ENABLED || !Settings.serverConfigured || videos.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) {
        Icon(Icons.Default.Group, null)
        Text(" Who can see this?")
    }
    if (open) WhoCanSeeThisSheet(title, key, videos) { open = false }
}

@Composable
fun WhoCanSeeThisSheet(title: String, key: String, videos: List<VideoItem>, onDismiss: () -> Unit) {
    var circles by remember { mutableStateOf<List<Circles.Info>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var stage by remember { mutableStateOf("choose") }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { ServerClient.circles() } }
            .onSuccess { circles = it ?: emptyList(); if (it == null) error = "Your home server doesn't share outside the family." }
            .onFailure { error = it.message ?: "The home server can't be reached right now." }
    }
    when (stage) {
        "friends" -> WithParentPin(onDismiss) { pin -> FriendsShareDialog(title, key, videos, pin, onBack = { stage = "choose" }, onDone = onDismiss) }
        "others" -> WithParentPin(onDismiss) { pin ->
            OthersDialog(title, videos, circles?.firstOrNull { it.name == "others" }?.expiryChoices.orEmpty(), pin,
                onBack = { stage = "choose" }, onDone = onDismiss)
        }
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Who can see this?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("\"$title\" · ${CircleWords.videos(videos.size)}. Each circle has its own rules, applied by your " +
                        "home server.", style = MaterialTheme.typography.bodySmall, color = muted)
                    TitleNameWarning(title)
                    val list = circles
                    when {
                        error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                        list == null -> CircularProgressIndicator(Modifier.size(24.dp))
                        else -> list.forEach { c ->
                            val actionable = c.available && c.name != "family"
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable(enabled = actionable) { stage = c.name }.padding(12.dp)
                                .alpha(if (c.available) 1f else 0.6f),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(circleIcon(c.name), null, modifier = Modifier.size(28.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(c.label, style = MaterialTheme.typography.titleMedium)
                                    Text(c.summary.ifBlank { CircleWords.fallbackSummary[c.name].orEmpty() },
                                        style = MaterialTheme.typography.bodySmall, color = muted)
                                    if (!c.available) c.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary) }
                                    if (c.available) c.note?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        )
    }
}

@Composable
private fun FriendsShareDialog(title: String, key: String, videos: List<VideoItem>, parentPin: String?,
                               onBack: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var friends by remember { mutableStateOf<List<Circles.Friend>?>(null) }
    var current by remember { mutableStateOf<ServerClient.FriendsShare?>(null) }
    var everyone by remember { mutableStateOf(true) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var offline by remember { mutableStateOf(false) }
    var likes by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching { ServerClient.friends().first to ServerClient.friendsShare(key) }
        }.onSuccess { (list, share) ->
            friends = list
            current = share
            share?.let { everyone = it.everyone; chosen = it.to.toSet(); offline = it.offline; likes = it.likes }
        }.onFailure { error = it.message }
    }
    fun act(block: () -> Unit, done: String) {
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(block) }
                .onSuccess { android.widget.Toast.makeText(context, done, android.widget.Toast.LENGTH_SHORT).show(); onDone() }
                .onFailure { error = it.message; busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("Share with friends") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Friends see this playlist, read-only, with your first name. They play the videos with their own " +
                    "BipPlay. They never see your profiles, history, TV or kids' details.",
                    style = MaterialTheme.typography.bodySmall, color = muted)
                TitleNameWarning(title)
                val list = friends
                when {
                    list == null && error == null -> CircularProgressIndicator(Modifier.size(24.dp))
                    list != null && list.isEmpty() -> Text("No friends yet. Invite one: Settings → Family → Friends → " +
                        "Invite a friend.", style = MaterialTheme.typography.bodyMedium)
                    list != null -> {
                        Text("Who?", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = everyone, onClick = { everyone = true }, label = { Text("All friends") })
                            list.forEach { f ->
                                FilterChip(selected = !everyone && f.id in chosen, onClick = {
                                    everyone = false
                                    chosen = if (f.id in chosen) chosen - f.id else chosen + f.id
                                }, label = { Text(f.name) })
                            }
                        }
                        SwitchRow("Offline copies for friends", "Off: they stream the videos themselves. On: they may " +
                            "also play the copies your server downloaded.", offline) { offline = it }
                        SwitchRow("Friends can like it", null, likes) { likes = it }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            }
        },
        confirmButton = {
            val ready = !busy && !friends.isNullOrEmpty() && (everyone || chosen.isNotEmpty())
            Button(enabled = ready, onClick = {
                act({ ServerClient.shareWithFriends(key, title, videos, if (everyone) null else chosen.toList(), offline, likes, parentPin) },
                    if (current == null) "Shared with friends" else "Updated")
            }) { Text(if (current == null) "Share" else "Update") }
        },
        dismissButton = {
            Row {
                current?.let { s -> TextButton(enabled = !busy, onClick = { act({ ServerClient.stopFriendsShare(s.id) }, "Friends can't see it any more") }) {
                    Text("Stop sharing", color = StopRed) } }
                TextButton(enabled = !busy, onClick = onBack) { Text("Back") }
            }
        },
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
        }
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun OthersDialog(title: String, videos: List<VideoItem>, choices: List<Int>, parentPin: String?,
                         onBack: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val expiries = choices.ifEmpty { listOf(1, 7, 30) }
    var days by remember { mutableIntStateOf(if (7 in expiries) 7 else expiries.first()) }
    var limitViews by remember { mutableStateOf(false) }
    var views by remember { mutableIntStateOf(3) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var made by remember { mutableStateOf<Circles.Link?>(null) }
    val link = made
    if (link != null) {
        AlertDialog(
            onDismissRequest = onDone,
            title = { Text("Your link is ready") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    QrBox(link.link)
                    Text(link.link, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text("${CircleWords.videos(link.count)} · ${CircleWords.ends(link.expiresAt, nowS())}. Settings → Shared " +
                        "outside the family shows how often it was opened, and stops it.",
                        style = MaterialTheme.typography.bodySmall, color = muted)
                }
            },
            confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { copy(context, link.link) }) { Text("Copy") }
                    TextButton(onClick = { send(context, link.link, "Send the link") }) { Text("Send") }
                }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("Share with Others") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("A link to this playlist for anyone: a page with the video titles and links to their public pages. " +
                    "Nothing about your family. It ends by itself.", style = MaterialTheme.typography.bodySmall, color = muted)
                TitleNameWarning(title)
                Text("Works for", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    expiries.forEach { d -> FilterChip(selected = days == d, onClick = { days = d }, label = { Text(CircleWords.days(d)) }) }
                }
                SwitchRow("Limit how many times it opens", "Then it stops, even before it expires", limitViews) { limitViews = it }
                if (limitViews) Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { views = (views - 1).coerceAtLeast(1) }) { Text("−") }
                    Text(if (views == 1) "1 view" else "$views views")
                    TextButton(onClick = { views = (views + 1).coerceAtMost(1000) }) { Text("+") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { ServerClient.makeLink(title, videos, days, if (limitViews) views else null, parentPin) } }
                        .onSuccess { made = it }
                        .onFailure { error = it.message }
                    busy = false
                }
            }) { Text("Make the link") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onBack) { Text("Back") } },
    )
}

// ------------------------------------------------------------------ Settings → "Shared outside the family"

@Composable
fun SharedOutsideScreen() {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Circles.Outside>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    var stopOne by remember { mutableStateOf<Circles.Outside?>(null) }
    fun load() {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { ServerClient.outsideShares() } }
                .onSuccess { items = it; error = null }.onFailure { error = it.message }
        }
    }
    fun act(block: () -> Unit) {
        scope.launch { withContext(Dispatchers.IO) { runCatching(block) }.onFailure { error = it.message }; load() }
    }
    LaunchedEffect(Unit) { load() }
    if (Profiles.isKid) { EmptyMessage(CircleWords.ASK_A_PARENT); return }
    val list = items
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Shared outside the family", style = MaterialTheme.typography.headlineSmall)
        Text("Playlists your family shares with friends, and links for others. Friends see only the playlist and the " +
            "first name of who shared it; links show titles and links to the videos, nothing about your family.",
            style = MaterialTheme.typography.bodySmall, color = muted)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            list == null -> if (error == null) CircularProgressIndicator(Modifier.size(24.dp))
            list.isEmpty() -> Text("Nothing shared outside the family. To share, open a playlist or Liked videos → " +
                "Who can see this?", color = muted)
            else -> {
                val now = nowS()
                val friends = list.filter { it.kind == "friends" }
                val live = list.filter { it.kind == "link" && it.live }
                val ended = list.filter { it.kind == "link" && !it.live }
                if (friends.isNotEmpty()) Text("FRIENDS", style = MaterialTheme.typography.labelMedium, color = muted)
                friends.forEach { s ->
                    OutsideRow(s.title, "by ${s.by} · ${CircleWords.videos(s.count)}",
                        CircleWords.friendsStatus(s.everyone, s.to, s.seen, s.likes)) { stopOne = s }
                }
                if (live.isNotEmpty()) Text("LINKS", style = MaterialTheme.typography.labelMedium, color = muted)
                live.forEach { l ->
                    OutsideRow(l.title, "by ${l.by} · ${CircleWords.videos(l.count)}",
                        CircleWords.status(l.state, l.views, l.viewLimit, l.lastOpenedAt, l.expiresAt ?: now, now)) { stopOne = l }
                }
                if (ended.isNotEmpty()) Text("ENDED", style = MaterialTheme.typography.labelMedium, color = muted)
                ended.forEach { l ->
                    OutsideRow(l.title, "by ${l.by}", CircleWords.status(l.state, l.views, l.viewLimit, l.lastOpenedAt,
                        l.expiresAt ?: now, now), onStop = null)
                }
                if (friends.isNotEmpty() || live.isNotEmpty()) {
                    OutlinedButton(onClick = { confirmAll = true }) { Text("Stop all", color = StopRed) }
                }
            }
        }
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Stop all outside shares?") },
        text = { Text("Every link stops working now, and friends can't see any shared playlist any more. Your playlists " +
            "stay in BipPlay.") },
        confirmButton = { TextButton(onClick = { confirmAll = false; act { ServerClient.stopAllOutside() } }) { Text("Stop all", color = StopRed) } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
    )
    stopOne?.let { s ->
        AlertDialog(
            onDismissRequest = { stopOne = null },
            title = { Text(if (s.kind == "link") "Stop this link?" else "Stop sharing with friends?") },
            text = { Text(if (s.kind == "link") "It stops working now. The playlist stays in BipPlay."
                else "Friends can't see it any more; its views and likes are deleted from your server.") },
            confirmButton = { TextButton(onClick = {
                stopOne = null
                act { if (s.kind == "link") ServerClient.stopLink(s.id) else ServerClient.stopFriendsShare(s.id) }
            }) { Text("Stop", color = StopRed) } },
            dismissButton = { TextButton(onClick = { stopOne = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun OutsideRow(title: String, sub: String, status: String, onStop: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = muted)
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
        if (onStop != null) TextButton(onClick = onStop) { Text("Stop", color = StopRed) }
    }
}

/** The Settings row for [SharedOutsideScreen] (public app, adults, with a home server). */
@Composable
fun SharedOutsideRow(open: () -> Unit) {
    if (!Circles.ENABLED || !Settings.serverConfigured || Profiles.isKid) return
    TextButton(onClick = open) { Text("Shared outside the family") }
}

// ------------------------------------------------------------------ Family screen: friends

/** Friends, listed apart from the family, with Remove and "Invite a friend" (public app only). */
@Composable
fun FriendsSection(parentPin: String?) {
    if (!Circles.ENABLED) return
    val scope = rememberCoroutineScope()
    var friends by remember { mutableStateOf<List<Circles.Friend>?>(null) }
    var invites by remember { mutableStateOf<List<Circles.FriendInvite>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var inviting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Circles.Friend?>(null) }
    fun load() {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { ServerClient.friends() } }
                .onSuccess { friends = it.first; invites = it.second; error = null }
                .onFailure { error = it.message }
        }
    }
    LaunchedEffect(Unit) { load() }
    HorizontalDivider()
    Text("Friends", style = MaterialTheme.typography.titleMedium)
    Text("Not part of the family: friends only see the playlists you share with them (Who can see this?) and your " +
        "first name. No profiles, history, TV or kids' details.", style = MaterialTheme.typography.bodySmall, color = muted)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    friends?.forEach { f ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Group, null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, style = MaterialTheme.typography.titleSmall)
                Text("Friend · invited by ${f.by}" + if (f.devices == 1) " · 1 phone" else " · ${f.devices} phones",
                    style = MaterialTheme.typography.bodySmall, color = muted)
            }
            TextButton(onClick = { removing = f }) { Text("Remove", color = StopRed) }
        }
    }
    invites.forEach { i ->
        Text("${i.name}: invite waiting · ${CircleWords.ends(i.expiresAt, nowS())}", style = MaterialTheme.typography.bodySmall, color = muted)
    }
    var invitePin by remember { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = {
        // Friends' invites: always confirmed (HIGH).
        app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.HIGH,
            "Inviting a friend needs a parent") { invitePin = it; inviting = true }
    }) { Text("Invite a friend") }
    if (inviting) FriendInviteDialog(invitePin ?: parentPin) { inviting = false; load() }
    removing?.let { f ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${f.name}?") },
            text = { Text("Their phones stop seeing anything shared with friends, at once.") },
            confirmButton = { TextButton(onClick = {
                removing = null
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { ServerClient.removeFriend(f.id, parentPin) } }.onFailure { error = it.message }
                    load()
                }
            }) { Text("Remove", color = StopRed) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FriendInviteDialog(parentPin: String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var made by remember { mutableStateOf<Pair<String, String>?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (made == null) "Invite a friend" else "Invite ready") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val done = made
                if (done != null) {
                    QrBox(done.first)
                    Text("On their phone: BipPlay → Settings → Home server → Join a circle → Scan QR code. They join as " +
                        "a friend: one phone, 7 days.", style = MaterialTheme.typography.bodyMedium)
                    Text("No camera? Address ${Settings.serverUrl.trimEnd('/')} and this code:", style = MaterialTheme.typography.bodySmall)
                    Text(done.second, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                    return@Column
                }
                Text("A friend sees only the playlists you share with friends, and your first name.",
                    style = MaterialTheme.typography.bodySmall, color = muted)
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Their name") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            }
        },
        confirmButton = {
            val done = made
            if (done != null) Button(onClick = {
                send(context, "Join my friends circle on BipPlay (no ads): open this on your phone with BipPlay installed: ${done.first}",
                    "Send the invite")
            }) { Text("Send") }
            else Button(enabled = !busy && name.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { ServerClient.inviteFriend(name.trim(), parentPin) } }
                        .onSuccess { made = it }.onFailure { error = it.message }
                    busy = false
                }
            }) { Text("Make the invite") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(if (made == null) "Cancel" else "Done") } },
    )
}

// ------------------------------------------------------------------ a friend's phone

/** "Join <name>'s friends at <host>?" for a friend invite (it never touches this phone's family server). */
@Composable
fun FriendInviteConfirm(invite: FamilyInvite.Pending, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Join ${invite.friendOf}'s friends at ${invite.host}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!Circles.ENABLED) {
                    Text("This is a friend invite for the BipPlay app from GitHub. This app only joins family circles.")
                    return@Column
                }
                Text("You'll see the playlists ${invite.friendOf} shares with friends, and play them with BipPlay. " +
                    "Nothing from this phone is sent: no history, no likes, no profile.", style = MaterialTheme.typography.bodyMedium)
                Text("Only join people you know.", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            }
        },
        confirmButton = {
            if (Circles.ENABLED) Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { FriendCircles.join(invite, android.os.Build.MODEL ?: "phone") } }
                        .onSuccess { onClose() }.onFailure { error = it.message; busy = false }
                }
            }) { Text("Join") } else TextButton(onClick = onClose) { Text("OK") }
        },
        dismissButton = { if (Circles.ENABLED) TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } },
    )
}

/** "You're in" after joining as a friend; [openShared] opens "Shared with you". */
@Composable
fun FriendJoinedDialog(openShared: () -> Unit) {
    val joined by FriendCircles.joined.collectAsState()
    val c = joined ?: return
    AlertDialog(
        onDismissRequest = { FriendCircles.joined.value = null },
        title = { Text("You're in: ${c.from}'s friends") },
        text = { Text("What ${c.from} shares with friends is in Library → Shared with you.") },
        confirmButton = { Button(onClick = { FriendCircles.joined.value = null; openShared() }) { Text("Open") } },
        dismissButton = { TextButton(onClick = { FriendCircles.joined.value = null }) { Text("Later") } },
    )
}

/** A friend's simple home: the playlists shared with this phone, from every circle it joined. */
@Composable
fun SharedWithYouScreen(openVideo: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val circles by FriendCircles.circles.collectAsState()
    var lists by remember { mutableStateOf<List<FriendCircles.Playlist>?>(null) }
    var problems by remember { mutableStateOf<List<String>>(emptyList()) }
    var open by remember { mutableStateOf<FriendCircles.Playlist?>(null) }
    var videos by remember { mutableStateOf<List<VideoItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf<FriendCircles.Circle?>(null) }
    fun load() {
        scope.launch {
            val (l, p) = withContext(Dispatchers.IO) { FriendCircles.playlists() }
            lists = l; problems = p
        }
    }
    LaunchedEffect(circles) { load() }
    val playlist = open
    if (playlist != null) {
        LaunchedEffect(playlist) {
            videos = null
            withContext(Dispatchers.IO) { runCatching { FriendCircles.videos(playlist) } }
                .onSuccess { videos = it; error = null }.onFailure { error = it.message }
        }
        androidx.activity.compose.BackHandler { open = null }
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(playlist.title, style = MaterialTheme.typography.titleLarge)
                Text("Shared by ${playlist.from} · ${CircleWords.videos(playlist.count)}", style = MaterialTheme.typography.bodySmall, color = muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { open = null }) { Text("Back") }
                    if (playlist.likes) {
                        var liked by remember(playlist) { mutableStateOf(playlist.liked) }
                        TextButton(onClick = {
                            scope.launch { withContext(Dispatchers.IO) { runCatching { FriendCircles.like(playlist, !liked) } }.onSuccess { liked = it } }
                        }) { Text(if (liked) "Liked" else "Like") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            val v = videos
            if (v == null) { if (error == null) Loading() } else LazyColumn(Modifier.fillMaxSize()) {
                items(v, key = { it.url }) { item -> VideoRow(item, onClick = { openVideo(item.url) }, showUploader = false) }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Shared with you", style = MaterialTheme.typography.headlineSmall)
        Text("Playlists friends share with you. They play with BipPlay on this phone.",
            style = MaterialTheme.typography.bodySmall, color = muted)
        problems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val l = lists
        when {
            l == null -> CircularProgressIndicator(Modifier.size(24.dp))
            l.isEmpty() -> Text("Nothing shared with you yet.", color = muted)
            else -> l.forEach { p ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { open = p }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.titleMedium)
                        Text("from ${p.from} · ${CircleWords.videos(p.count)}", style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
            }
        }
        if (circles.isNotEmpty()) {
            HorizontalDivider()
            Text("Circles you joined", style = MaterialTheme.typography.labelLarge)
            circles.forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${c.from}'s friends · ${c.host}", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { leaving = c }) { Text("Leave", color = StopRed) }
                }
            }
        }
    }
    leaving?.let { c ->
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text("Leave ${c.from}'s friends?") },
            text = { Text("You won't see what they share any more. They can invite you again.") },
            confirmButton = { TextButton(onClick = {
                leaving = null
                scope.launch { withContext(Dispatchers.IO) { FriendCircles.leave(c) } }
            }) { Text("Leave", color = StopRed) } },
            dismissButton = { TextButton(onClick = { leaving = null }) { Text("Cancel") } },
        )
    }
}
