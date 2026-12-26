package app.bipplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.bipplay.data.RemoteDevice
import app.bipplay.data.RemoteLink
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private fun cmd(type: String) = JSONObject().put("type", type)

/** The TVs that are online, refreshed every few seconds while shown. */
@Composable
private fun rememberTvs(everyMs: Long = 4_000, kind: String = "tv"): Pair<List<RemoteDevice>?, String?> {
    var tvs by remember { mutableStateOf<List<RemoteDevice>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { RemoteLink.devices(kind) }
                .onSuccess { tvs = it; error = null }
                .onFailure { error = it.friendly() }
            delay(everyMs)
        }
    }
    return tvs to error
}

/**
 * "Watch on…": sends this video, at the phone's position, to a TV or another phone (the phone
 * pauses), or adds it to a TV's Up next (watch together). A TV whose app is closed is opened by
 * the home server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayOnTvSheet(url: String, title: String, uploader: String, thumbnail: String?, onDismiss: () -> Unit) {
    val (tvs, error) = rememberTvs(kind = "all")
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var sending by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Watch on…", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
            Text("It continues where you are, or joins the TV's Up next.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            when {
                tvs == null && error == null -> Text("Looking for TVs…", Modifier.padding(20.dp))
                tvs.isNullOrEmpty() -> Text(
                    if (error != null && !app.bipplay.data.ServerClient.reachable)
                        "TVs and phones are reached through your home server, which this phone can't reach right now " +
                            "(away from home?). Try again at home."
                    else error ?: "No TV or phone found. Open BipPlay on it, then wait a few seconds.",
                    Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> tvs.forEach { tv ->
                    ListItem(
                        headlineContent = { Text(tv.name) },
                        supportingContent = { Text(
                            when {
                                !tv.online -> "BipPlay is closed: it will open"
                                else -> tv.nowPlaying?.let { "Playing: ${it.title}" } ?: "Ready"
                            },
                            maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(if (tv.kind == "phone") Icons.Default.PhoneAndroid else Icons.Default.Tv, null) },
                        trailingContent = {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                // Watch together: add to what the TV is playing, no interruption.
                                if (tv.kind == "tv" && tv.online && tv.nowPlaying != null) OutlinedButton(enabled = sending == null, onClick = {
                                    sending = tv.id
                                    scope.launch {
                                        runCatching { RemoteLink.sendEnqueue(tv.id, url, title, uploader, thumbnail) }
                                            .onSuccess {
                                                android.widget.Toast.makeText(context, "Added to Up next on ${tv.name}",
                                                    android.widget.Toast.LENGTH_SHORT).show()
                                                onDismiss()
                                            }.onFailure { failure = it.friendly() }
                                        sending = null
                                    }
                                }) { Text("Up next") }
                                Button(enabled = sending == null, onClick = {
                                    sending = tv.id
                                    failure = null
                                    scope.launch {
                                        val c = PlayerConnection.controller.value
                                        val position = c?.takeIf { it.currentMediaItem?.mediaId == url }?.currentPosition ?: 0L
                                        runCatching { RemoteLink.sendPlay(tv.id, url, title, uploader, thumbnail, position) }
                                            .onSuccess { waking ->
                                                if (waking) android.widget.Toast.makeText(context,
                                                    "Opening BipPlay on ${tv.name}…", android.widget.Toast.LENGTH_SHORT).show()
                                                c?.pause()
                                                onDismiss()
                                            }.onFailure { failure = it.friendly() }
                                        sending = null
                                    }
                                }) { Text(if (sending == tv.id) "Sending…" else "Play here") }
                            }
                        },
                    )
                }
            }
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp)) }
        }
    }
}

/**
 * Phone as a TV remote: arrows, OK, Back, play/pause, ±10 s, next, type text into the TV's
 * search, and "Take back here" to continue the TV's video on the phone.
 */
@Composable
fun RemoteScreen(openVideo: (String) -> Unit) {
    val (tvs, error) = rememberTvs(everyMs = 2_000)
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val tv = tvs?.firstOrNull { it.id == selectedId } ?: tvs?.firstOrNull()
    val scope = rememberCoroutineScope()
    var failure by remember { mutableStateOf<String?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var updateSending by remember { mutableStateOf(false) }
    var updateStatus by remember(tv?.id) { mutableStateOf<String?>(null) }

    fun send(command: JSONObject) {
        val target = tv ?: return
        scope.launch {
            runCatching { RemoteLink.send(target.id, command) }
                .onSuccess { failure = null }
                .onFailure { failure = it.friendly() }
        }
    }
    fun key(k: String) = send(cmd("key").put("key", k))

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("TV remote", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.fillMaxWidth())
        if (tvs.isNullOrEmpty()) {
            Text(
                when {
                    tvs == null && error == null -> "Looking for TVs…"
                    error != null -> error
                    else -> "No TV is online. Open BipPlay on the TV (it must be set up with this home server)."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
            )
            return@Column
        }
        val list = tvs
        if (list.size > 1) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            list.forEach { d ->
                FilterChip(selected = d.id == tv?.id, onClick = { selectedId = d.id }, label = { Text(d.name) },
                    leadingIcon = { Icon(Icons.Default.Tv, null) }, colors = activeChipColors())
            }
        } else Text(list.first().name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())

        // A request never sends a link or installs anything on the TV.
        if (!app.bipplay.data.Profiles.isKid && !app.bipplay.data.Profiles.isGuest) {
            tv?.let { target ->
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = target.online && target.supportsUpdate && !updateSending,
                    onClick = {
                        updateSending = true
                        updateStatus = null
                        scope.launch {
                            runCatching { RemoteLink.send(target.id, cmd("requestUpdate")) }
                                .onSuccess { updateStatus = "Request sent to ${target.name}. Confirm on the TV with its remote." }
                                .onFailure { updateStatus = "Couldn't send: ${it.friendly()}" }
                            updateSending = false
                        }
                    },
                ) { Text(if (updateSending) "Sending…" else "Check for update on ${target.name}") }
                if (!target.supportsUpdate) Text("Open the updated BipPlay TV app in an adult profile to use this.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                updateStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth()) }
            }
        }

        // What the TV plays + "Take back here".
        tv?.nowPlaying?.let { np ->
            Column(Modifier.fillMaxWidth()) {
                Text(np.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(np.uploader, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (np.durationMs > 0) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { (np.positionMs.toFloat() / np.durationMs).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("${remoteClock(np.positionMs)} / ${remoteClock(np.durationMs)}", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(onClick = {
                    RemoteLink.startAt(np.url, np.positionMs)
                    send(cmd("pause"))
                    openVideo(np.url)
                }, modifier = Modifier.padding(top = 6.dp)) {
                    Icon(Icons.Default.PhoneAndroid, null)
                    Spacer(Modifier.size(8.dp))
                    Text("Take back here")
                }
                // Move to another TV at the same second; this one stops.
                list.filter { it.id != tv.id }.forEach { other ->
                    OutlinedButton(onClick = {
                        scope.launch {
                            runCatching {
                                RemoteLink.sendPlay(other.id, np.url, np.title, np.uploader, np.thumbnail, np.positionMs)
                                RemoteLink.send(tv.id, cmd("stop"))
                            }.onSuccess { failure = null; selectedId = other.id }.onFailure { failure = it.friendly() }
                        }
                    }, modifier = Modifier.padding(top = 4.dp)) {
                        Icon(Icons.Default.Tv, null)
                        Spacer(Modifier.size(8.dp))
                        Text("Move to ${other.name}")
                    }
                }
                // Watch together: what's queued on the TV, and who added it.
                if (np.queue.isNotEmpty()) {
                    Text("Up next", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    np.queue.forEach { (t, by) ->
                        Text("• $t" + (by?.let { "  ($it)" } ?: ""), style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        // Name this TV ("Living room", "Bedroom"): shown on every device.
        tv?.let { current ->
            var renaming by remember(current.id) { mutableStateOf(false) }
            var newName by remember(current.id) { mutableStateOf(current.name) }
            if (!renaming) TextButton(onClick = { renaming = true }) { Text("Rename “${current.name}”") }
            else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(value = newName, onValueChange = { newName = it.take(60) }, singleLine = true,
                    label = { Text("TV name") }, modifier = Modifier.weight(1f))
                TextButton(enabled = newName.isNotBlank(), onClick = {
                    send(cmd("rename").put("name", newName.trim()))
                    renaming = false
                }) { Text("Save") }
            }
        }

        // D-pad
        RemoteKey(Icons.Default.KeyboardArrowUp, "Up") { key("up") }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RemoteKey(Icons.Default.KeyboardArrowLeft, "Left") { key("left") }
            FilledIconButton(onClick = { key("ok") }, modifier = Modifier.size(84.dp), shape = CircleShape) {
                Text("OK", style = MaterialTheme.typography.titleLarge)
            }
            RemoteKey(Icons.Default.KeyboardArrowRight, "Right") { key("right") }
        }
        RemoteKey(Icons.Default.KeyboardArrowDown, "Down") { key("down") }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RemoteKey(Icons.AutoMirrored.Filled.ArrowBack, "Back") { key("back") }
            RemoteKey(Icons.Default.SkipPrevious, "Previous") { send(cmd("previous")) }
            RemoteKey(Icons.Default.Replay10, "Back 10 seconds") { send(cmd("seekBy").put("deltaMs", -10_000)) }
            RemoteKey(if (tv?.nowPlaying?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause") {
                send(cmd(if (tv?.nowPlaying?.playing == true) "pause" else "resume"))
            }
            RemoteKey(Icons.Default.Forward10, "Forward 10 seconds") { send(cmd("seekBy").put("deltaMs", 10_000)) }
            RemoteKey(Icons.Default.SkipNext, "Next") { send(cmd("next")) }
        }
        TextButton(onClick = { send(cmd("stop")) }) {
            Icon(Icons.Default.Stop, null); Spacer(Modifier.size(6.dp)); Text("Stop video")
        }

        // Type on the phone, search on the TV.
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(200) },
            label = { Text("Search on the TV") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = {
                if (text.isNotBlank()) { send(cmd("text").put("text", text.trim())); text = "" }
            }),
            trailingIcon = {
                IconButton(enabled = text.isNotBlank(), onClick = { send(cmd("text").put("text", text.trim())); text = "" }) {
                    Icon(Icons.Default.Send, contentDescription = "Send to TV")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Box(Modifier.height(24.dp))
    }
}

@Composable
private fun RemoteKey(icon: ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(56.dp)) {
        Icon(icon, contentDescription = label)
    }
}

private fun remoteClock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
