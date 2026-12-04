package app.bipplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Family report (from the home server): per person, watch time per day, top channels and videos,
 * and channels that are new this week. Needs the parent PIN once one is set.
 */
@Composable
fun ReportScreen(openVideo: (String) -> Unit) {
    val pinSet by Profiles.parentPinSet.collectAsState()
    var pin by remember { mutableStateOf<String?>(null) }
    var days by remember { mutableIntStateOf(7) }
    var refresh by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    var cancelled by remember { mutableStateOf(false) }
    // Viewing the report is LOW: no question on a parent's phone (Settings -> Parents), else the PIN once.
    LaunchedEffect(pinSet, cancelled) {
        if (pin == null && !cancelled) app.bipplay.data.ParentAccess.ask(
            app.bipplay.data.ParentPolicy.Risk.LOW, "The family report is for parents",
            onCancel = { cancelled = true; error = "The family report needs the parent PIN." }) { pin = it }
    }
    LaunchedEffect(days, pin, refresh) {
        if (pin == null) return@LaunchedEffect
        error = null
        withContext(Dispatchers.IO) { runCatching { ServerClient.familyReport(days, pin?.ifEmpty { null }) } }
            .onSuccess { report = it }
            .onFailure {
                // A PIN kept on this phone that was changed elsewhere: forget it and ask again.
                if (it is ServerClient.ServerException && it.message?.contains("PIN", ignoreCase = true) == true && pinSet) {
                    app.bipplay.data.ParentAccess.forget(); pin = null; cancelled = false
                } else error = it.friendly()
            }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Family report", style = MaterialTheme.typography.headlineSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1 to "Today", 7 to "This week", 30 to "30 days").forEach { (d, label) ->
                        FilterChip(selected = days == d, onClick = { days = d }, label = { Text(label) },
                            colors = activeChipColors())
                    }
                }
                report?.let {
                    Text("Everyone together: ${hours(it.optInt("totalMinutes"))} · ${it.optString("from")} to ${it.optString("to")}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val e = error
        when {
            e != null && report == null -> item { Text(e, color = MaterialTheme.colorScheme.error) }
            report == null -> item { Text("Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else -> {
                item(key = "asks") { KidRequests(pin, refresh, openVideo) { refresh++ } }
                val profiles = report!!.optJSONArray("profiles") ?: JSONArray()
                items((0 until profiles.length()).map { profiles.getJSONObject(it) }, key = { it.optString("id") }) { p ->
                    PersonCard(p, openVideo, pin, onChanged = { refresh++ })
                }
                item(key = "blocked") { BlockedForKids(pin, refresh) { refresh++ } }
            }
        }
    }
}

@Composable
private fun PersonCard(p: JSONObject, openVideo: (String) -> Unit, pin: String?, onChanged: () -> Unit) {
    val total = p.optInt("totalMinutes")
    val limit = if (p.isNull("dailyLimitMinutes")) 0 else p.optInt("dailyLimitMinutes")
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.optString("name"), style = MaterialTheme.typography.titleLarge)
                    Text(if (p.optString("kind") == "kid") "Kid profile" + (if (limit > 0) " · limit ${limit} min a day" else "")
                        else "Adult", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(hours(total), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text("${p.optInt("videos")} videos", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DayBars(p.optJSONArray("days") ?: JSONArray(), limit)
            val themes = p.optJSONArray("themes") ?: JSONArray()
            if (themes.length() > 0) {
                Label("Watched mostly")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (i in 0 until themes.length()) {
                        val t = themes.getJSONObject(i)
                        Text("${t.optString("label").replaceFirstChar { it.uppercase() }} ${t.optInt("share")}%",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
            }
            val channels = p.optJSONArray("topChannels") ?: JSONArray()
            if (channels.length() > 0) {
                Label("Top channels")
                for (i in 0 until channels.length()) {
                    val c = channels.getJSONObject(i)
                    Row { Text(c.optString("name"), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${c.optInt("minutes")} min", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            val videos = p.optJSONArray("topVideos") ?: JSONArray()
            if (videos.length() > 0) {
                Label("Most watched")
                for (i in 0 until minOf(3, videos.length())) {
                    val v = videos.getJSONObject(i)
                    Text("${v.optString("title")} · ${v.optInt("minutes")} min",
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                            .clickable { openVideo(v.optString("url")) }.padding(vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            val recent = p.optJSONArray("recentVideos") ?: JSONArray()
            if (recent.length() > 0) {
                Label("Watched lately · tap Not OK to keep it away")
                for (i in 0 until recent.length()) NotOkRow(recent.getJSONObject(i), openVideo, pin, onChanged)
            }
            val searches = p.optJSONArray("searches") ?: JSONArray()
            if (searches.length() > 0) {
                Label("Searches · ⛔ refused  ✋ needed a parent  〰 near the line")
                for (i in 0 until minOf(15, searches.length())) {
                    val s = searches.getJSONObject(i)
                    val near = s.optJSONArray("near")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                    val mark = when (s.optString("outcome")) {
                        "refused" -> "⛔ "; "doubtful" -> "✋ "
                        else -> if (near.isNotEmpty()) "〰 " else ""
                    }
                    val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(s.optLong("at") * 1000))
                    Row {
                        Text(mark + "“" + s.optString("q") + "”", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (s.optString("outcome") == "refused") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        Text(time, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    // Results close to the line (held, shown with a note, or hidden for a weak reason): titles only.
                    if (near.isNotEmpty()) {
                        Text("   " + near.joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            val fresh = p.optJSONArray("newChannels") ?: JSONArray()
            if (fresh.length() > 0) {
                Label("New this period")
                Text((0 until fresh.length()).joinToString(" · ") { fresh.getString(it) },
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (total == 0 && searches.length() == 0) Text("Nothing watched in this period.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A video a kid watched, with "Not OK" (this video, or the whole channel). */
@Composable
private fun NotOkRow(v: JSONObject, openVideo: (String) -> Unit, pin: String?, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).clickable { openVideo(v.optString("url")) }.padding(vertical = 4.dp)) {
            Text(v.optString("title"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(done ?: v.optString("uploader"), maxLines = 1, style = MaterialTheme.typography.bodySmall,
                color = if (done != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (done == null) TextButton(onClick = { ask = true }) { Text("Not OK", color = MaterialTheme.colorScheme.error) }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Not OK for kids") },
        text = { Text("“${v.optString("title")}” won't be shown to kids again, and BipPlay learns from it.") },
        confirmButton = {
            TextButton(onClick = {
                ask = false
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { ServerClient.kidsBlock(v, "channel", pin) } }
                        .onSuccess { done = "Whole channel blocked for kids"; onChanged() }.onFailure { done = it.friendly() }
                }
            }) { Text("Block the whole channel") }
        },
        dismissButton = {
            TextButton(onClick = {
                ask = false
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { ServerClient.kidsBlock(v, "video", pin) } }
                        .onSuccess { done = "Blocked for kids"; onChanged() }.onFailure { done = it.friendly() }
                }
            }) { Text("Only this video") }
        },
    )
}

/** "Ask a parent": videos kids asked to watch, with Allow (this video / the whole channel) or No. */
@Composable
private fun KidRequests(pin: String?, refresh: Int, openVideo: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<ServerClient.KidAsk>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pin, refresh) {
        items = withContext(Dispatchers.IO) { runCatching { ServerClient.kidsAsks() }.getOrDefault(emptyList()) }
    }
    if (items.isEmpty()) return
    fun answer(a: ServerClient.KidAsk, decision: String) {
        val send = { p: String? ->
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { ServerClient.kidsAnswer(a.id, decision, p?.ifEmpty { null }) } }
                    .onSuccess { items = items - a; error = null; onChanged() }
                    .onFailure { error = it.friendly() }
            }
        }
        // Saying yes to what a kid asked: MEDIUM (once per trusted session). Saying no needs nothing more.
        if (decision == "no") send(pin)
        else app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.MEDIUM,
            "Allowing what ${a.name} asked for needs a parent") { send(it.ifEmpty { pin }) }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Kids are asking", style = MaterialTheme.typography.titleMedium)
            Text("BipPlay had a doubt about these. Tap a title to check it first.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            items.forEach { a ->
                Column(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { openVideo(a.url) }.padding(vertical = 4.dp)) {
                        Text("${a.name}: ${a.title.ifBlank { a.url }}", maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(a.uploader, maxLines = 1, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { answer(a, "video") }) { Text("Allow") }
                        if (a.uploader.isNotBlank()) TextButton(onClick = { answer(a, "channel") }) { Text("Allow the channel") }
                        TextButton(onClick = { answer(a, "no") }) { Text("No", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Everything blocked for kids, with Allow again. */
@Composable
private fun BlockedForKids(pin: String?, refresh: Int, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    LaunchedEffect(pin, refresh) {
        items = withContext(Dispatchers.IO) { runCatching { ServerClient.kidsBlocked(pin) }.getOrDefault(emptyList()) }
    }
    if (items.isEmpty()) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Blocked for kids", style = MaterialTheme.typography.titleMedium)
            items.forEach { (key, kind, label) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(if (kind == "channel") "Whole channel" else "Video", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = {
                        app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.MEDIUM,
                            "Allowing this again for kids needs a parent") { p ->
                            scope.launch { runCatching { withContext(Dispatchers.IO) { ServerClient.kidsUnblock(key, p.ifEmpty { pin }) } }; onChanged() }
                        }
                    }) { Text("Allow again") }
                }
            }
        }
    }
}

/** One bar per day; the kid's daily limit as a line when there is one. */
@Composable
private fun DayBars(days: JSONArray, limit: Int) {
    val values = (0 until days.length()).map { days.getJSONObject(it).optInt("minutes") }
    if (values.isEmpty()) return
    val max = maxOf(values.max(), limit, 1)
    val showLabels = values.size <= 7
    Column {
        Box(Modifier.fillMaxWidth().height(90.dp)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(if (showLabels) 8.dp else 2.dp),
                verticalAlignment = Alignment.Bottom) {
                values.forEach { v ->
                    val over = limit > 0 && v > limit
                    Box(Modifier.weight(1f).fillMaxHeight((v.toFloat() / max).coerceAtLeast(0.02f))
                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                        .background(if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary))
                }
            }
            if (limit > 0) {
                Column(Modifier.fillMaxSize()) {
                    Spacer(Modifier.weight((1f - limit.toFloat() / max).coerceAtLeast(0.001f)))
                    Box(Modifier.fillMaxWidth().height(2.dp).background(MaterialTheme.colorScheme.tertiary))
                    Spacer(Modifier.weight((limit.toFloat() / max).coerceAtLeast(0.001f)))
                }
            }
        }
        if (showLabels) Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (0 until days.length()).forEach { i ->
                val date = days.getJSONObject(i).optString("date")
                val dow = runCatching { java.time.LocalDate.parse(date).dayOfWeek.getDisplayName(
                    java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) }.getOrDefault("")
                Text(dow, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

private fun hours(min: Int): String = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
