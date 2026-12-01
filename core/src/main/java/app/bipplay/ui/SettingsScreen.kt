package app.bipplay.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.bipplay.data.CrashLog
import app.bipplay.data.Diagnostics
import app.bipplay.data.Engine
import app.bipplay.data.EngineStats
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import app.bipplay.data.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(openFamily: (() -> Unit)? = null, openTour: (() -> Unit)? = null,
                   openSharedOutside: (() -> Unit)? = null) {
    // Kids can't change settings (server, engines...) without a parent.
    var parentOk by remember { mutableStateOf(!app.bipplay.data.Profiles.isKid) }
    if (!parentOk) {
        PinDialog(
            title = "Ask a parent",
            onDismiss = {},
            check = { pin -> app.bipplay.data.ServerClient.unlockProfile(app.bipplay.data.Profiles.currentId, pin) },
            onSuccess = { parentOk = true },
        )
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncStatus by SyncManager.status.collectAsState()

    var serverUrl by remember { mutableStateOf(Settings.serverUrl) }
    var token by remember { mutableStateOf(Settings.serverToken ?: "") }
    var serverStatus by remember { mutableStateOf<String?>(null) }
    var showPairQr by remember { mutableStateOf(false) }
    if (showPairQr) ConnectAnotherDeviceDialog(onDismiss = { showPairQr = false })
    var showJoin by remember { mutableStateOf(false) }
    if (showJoin) JoinCircleDialog(onDismiss = { showJoin = false })
    var crash by remember { mutableStateOf(CrashLog.last()) }
    var diag by remember { mutableStateOf<List<Diagnostics.Check>>(emptyList()) }
    var diagRunning by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Which build this is (VERSION + build number), e.g. for "is the TV up to date?".
        val appVersion = remember {
            runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                "BipPlay ${info.versionName} · build ${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)}"
            }.getOrDefault("BipPlay")
        }
        Text(appVersion, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Phone: the first-use tour again (three short pages on how the app works).
        if (openTour != null) OutlinedButton(onClick = openTour) { Text("Show the tour again") }
        if (app.bipplay.data.AppUpdate.supported && Settings.serverConfigured) {
            val updateOffer by app.bipplay.data.AppUpdate.offer.collectAsState()
            val updateMessage by app.bipplay.data.AppUpdate.message.collectAsState()
            if (updateOffer != null) UpdateBanner()
            else OutlinedButton(onClick = { scope.launch { app.bipplay.data.AppUpdate.check(force = true) } }) {
                Text("Check for updates")
            }
            if (updateOffer == null) updateMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Phone: open on "Who's watching?" (also switchable on that page).
        if (app.bipplay.data.AppUpdate.supported) Toggle(
            "Open on \"Who's watching?\"", "Pick a profile (or Guest) each time BipPlay opens",
            Settings.askProfileAtStart,
        ) { Settings.askProfileAtStart = it }
        if (openFamily != null) {
            Section("Family")
            Text("Profiles for each person, Kids mode with allowed channels, daily limit and bedtime.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = openFamily) { Text("Family profiles & Kids mode") }
            // Circles (public app only): what the family shares with friends and by link, with Stop / Stop all.
            if (openSharedOutside != null) SharedOutsideRow(openSharedOutside)
        }
        // "Living room TV", "Massi's phone": how this device appears in "Watch on…" elsewhere.
        if (Settings.serverConfigured) {
            var deviceName by remember { mutableStateOf(app.bipplay.data.RemoteLink.deviceName) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteTextField(value = deviceName, onValueChange = { deviceName = it.take(60) }, singleLine = true,
                    label = { Text("Name of this device") }, modifier = Modifier.weight(1f))
                TextButton(enabled = deviceName.isNotBlank() && deviceName != app.bipplay.data.RemoteLink.deviceName,
                    onClick = { app.bipplay.data.RemoteLink.deviceName = deviceName }) { Text("Save") }
            }
        }
        Section("Home server (backup engine + sync)")
        val invite by app.bipplay.data.FamilyInvite.pending.collectAsState()
        if (invite != null) {
            Text("Family invite saved: BipPlay joins the family by itself the first time this phone is on the " +
                "home Wi-Fi (or Tailscale). Until then everything works, without sync.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { app.bipplay.data.FamilyInvite.tryNow() }) { Text("Try now") }
                if (!app.bipplay.data.Profiles.isKid) {
                    TextButton(onClick = { app.bipplay.data.FamilyInvite.forget() }) { Text("Forget the invite") }
                }
            }
        }
        // Easiest: join a circle (scan the QR code a family member's phone shows: an invite or a
        // pairing code; or type the address and the code), or scan directly.
        val scan = app.bipplay.data.Pairing.scanner
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showJoin = true }) { Text("Join a circle") }
            if (scan != null) OutlinedButton(onClick = scan) { Text("Scan QR code") }
        }
        Text(
            "Or type your Tailscale HTTPS address, e.g. https://myserver.tail1234.ts.net, and the token " +
                "(or the 8-letter code shown under a QR code). On the home Wi-Fi without Tailscale (TV): " +
                "type the server's home address, e.g. 192.168.1.20, and the 8-letter code. A \"Home Wi-Fi only\" " +
                "server (no domain) is typed with its certificate's fingerprint: https://192.168.1.20:8443#fp=…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RemoteTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it },
            label = { Text("Server address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        RemoteTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("Token") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            // The token is hidden: show its length so a bad paste is easy to spot.
            supportingText = {
                val n = Settings.cleanToken(token).length
                if (n > 0) Text("$n characters (spaces, line breaks and quotes are removed)")
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val typed = serverUrl.trim()
                // "https://192.168.1.20:8443#fp=…": a "Home Wi-Fi only" server and its pinned certificate.
                val pinned = app.bipplay.data.Pairing.splitPinnedAddress(typed)
                if (pinned == null) {
                    serverStatus = "The fingerprint after #fp= must be 64 letters and digits (0-9, a-f)"
                    return@Button
                }
                val (url, fingerprint) = pinned
                // Home Wi-Fi without Tailscale (TVs): the server's home address + the 8-letter code.
                val homeIp = url.removePrefix("https://").substringBefore(':').substringBefore('/')
                if (app.bipplay.data.Pairing.isPrivateIpv4(homeIp) &&
                    app.bipplay.data.Pairing.looksLikeCode(token)
                ) {
                    serverStatus = "Connecting on the home Wi-Fi…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching { app.bipplay.data.Pairing.redeemOnHomeNetwork(typed, token) }
                        }
                        serverStatus = r.fold({
                            serverUrl = Settings.serverUrl; token = Settings.serverToken ?: ""
                            if (Settings.serverPin != null) "Connected (home, pinned certificate)"
                            else "Connected (home Wi-Fi ${Settings.serverLanAddress})"
                        }, { "Failed: ${it.friendly()}" })
                        if (r.isSuccess) SyncManager.syncNow()
                    }
                    return@Button
                }
                if (url.isNotEmpty() && !url.startsWith("https://")) {
                    serverStatus = "The address must start with https:// (use Tailscale serve)"
                    return@Button
                }
                // An 8-letter pairing code instead of the long token: trade it for the token.
                if (app.bipplay.data.Pairing.looksLikeCode(token)) {
                    serverStatus = "Connecting with the code…"
                    val offer = app.bipplay.data.Pairing.Offer(
                        url.trimEnd('/'), app.bipplay.data.Pairing.normalize(token),
                        Settings.serverLanAddress.takeIf { it.isNotBlank() }, fingerprint,
                    )
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { app.bipplay.data.Pairing.redeem(offer) } }
                        serverStatus = r.fold({ token = Settings.serverToken ?: ""; "Connected" }, { "Failed: ${it.friendly()}" })
                        if (r.isSuccess) SyncManager.syncNow()
                    }
                    return@Button
                }
                Settings.serverUrl = url
                Settings.serverToken = token
                // A typed fingerprint pins this server; a plain address keeps the pin only if it's the same server.
                val host = runCatching { java.net.URI(url).host }.getOrNull()
                if (fingerprint != null) Settings.setServerPin(host, fingerprint)
                else if (host == null || Settings.pinFor(host) == null) Settings.setServerPin(null, null)
                serverStatus = "Testing…"
                scope.launch {
                    serverStatus = withContext(Dispatchers.IO) {
                        runCatching { ServerClient.health(deep = true) }.getOrElse { "Failed: ${it.friendly()}" }
                    }
                    if (serverStatus?.startsWith("OK") == true) SyncManager.syncNow()
                }
            }) { Text("Save & test") }
            OutlinedButton(onClick = { scope.launch { SyncManager.syncNow() } }) { Text("Sync now") }
        }
        serverStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        // "Home Wi-Fi only" server: say plainly how this device trusts it, and let it be forgotten.
        var pin by remember { mutableStateOf(Settings.serverPin) }
        androidx.compose.runtime.LaunchedEffect(serverStatus) { pin = Settings.serverPin }
        pin?.let { fp ->
            Text("Connection: Home (pinned certificate)", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary)
            Text("BipPlay trusts only this server's own certificate, fingerprint ${fp.take(16)}…${fp.takeLast(8)}. " +
                "If the server gets a new certificate, scan its new QR code (or forget this one and pair again).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = {
                Settings.setServerPin(null, null)
                pin = null
                serverStatus = "Certificate forgotten: pair again to reach this server"
            }) { Text("Forget this certificate") }
        }
        Text(syncStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Toggle("Sync subscriptions & history", "Through your home server", Settings.syncEnabled) {
            Settings.syncEnabled = it
        }
        if (Settings.serverConfigured) {
            OutlinedButton(onClick = { showPairQr = true }) { Text("Connect another device (QR code)") }
            InstantPlayRow()
        }

        HorizontalDivider()
        Section("Engines")
        Text(
            "BipPlay finds videos with up to three independent engines. It tries the healthiest " +
                "first, and starts the next one if it's slow.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Engine.entries.forEach { engine -> EngineRow(engine) }

        HorizontalDivider()
        Section("Playback")
        Toggle("Resume where I left off", null, Settings.resumePlayback) { Settings.resumePlayback = it }
        Toggle("Hide Shorts", "In feed, search and channels", Settings.hideShorts) { Settings.hideShorts = it }
        // TV: grown-up profiles need the parent PIN (kids can't pick Dad's profile).
        val onTv = remember { context.getSystemService(android.app.UiModeManager::class.java)?.currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION }
        if (onTv) Toggle("Parent PIN for grown-ups on this TV", "Kids can't pick a grown-up's profile (no kids rules there)",
            Settings.tvGuardGrownUps) { Settings.tvGuardGrownUps = it }
        // Bip, the little robot companion (trial).
        var bip by remember { mutableStateOf(Settings.bipCompanion) }
        Toggle("Bip, the little robot", "Watches searches, cheers, and says kindly when something isn't for kids",
            bip != "off") { bip = if (it) "everyone" else "off"; Settings.bipCompanion = bip }
        if (bip != "off") {
            Toggle("Only on kids' profiles", "Off: Bip is there for everyone (quiet: no voice for adults)",
                bip == "kids") { bip = if (it) "kids" else "everyone"; Settings.bipCompanion = bip }
            Toggle("Bip talks", "Kids hear his lines in his own robot voice", Settings.bipTalks) { Settings.bipTalks = it }
        }
        Toggle("Autoplay", "When the queue ends, play a related video", Settings.autoplay) { Settings.autoplay = it }
        Toggle(
            "Picture-in-picture",
            "Pressing Home while a video plays keeps it in a small floating window",
            Settings.pictureInPicture,
        ) { Settings.pictureInPicture = it }
        Toggle("Keep watch history", "Stored on this phone (and your server if sync is on)", Settings.keepHistory) {
            Settings.keepHistory = it
        }

        HorizontalDivider()
        Section("Extras")
        Toggle(
            "SponsorBlock",
            "Skip sponsors, self-promo, intros/outros. Private: only a partial hash of the video ID is sent.",
            Settings.sponsorBlock,
        ) { Settings.sponsorBlock = it }
        Toggle(
            "Show dislikes",
            "From Return YouTube Dislike. Sends the video ID to returnyoutubedislikeapi.com.",
            Settings.showDislikes,
        ) { Settings.showDislikes = it }

        HorizontalDivider()
        Section("Diagnostics")
        Text(
            "Tests each engine (finding links and downloading), search and the feed from this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(enabled = !diagRunning, onClick = {
            diagRunning = true
            scope.launch {
                diag = Diagnostics.run()
                diagRunning = false
            }
        }) { Text(if (diagRunning) "Running…" else "Run diagnostics") }
        diag.forEach { c ->
            Text(
                (if (c.ok) "✓ " else "✗ ") + "${c.name}: ${c.detail}",
                style = MaterialTheme.typography.bodySmall,
                color = if (c.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }

        HorizontalDivider()
        Section("Crash reports")
        val report = crash
        if (report == null) {
            Text("No crashes recorded.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text(report.lineSequence().take(6).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    context.startActivity(Intent.createChooser(send, "Share crash report"))
                }) { Text("Share") }
                OutlinedButton(onClick = {
                    CrashLog.clear()
                    crash = null
                }) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun EngineRow(engine: Engine) {
    val context = LocalContext.current
    var checked by remember { mutableStateOf(Settings.engineEnabled(engine)) }
    val subtitle = when {
        engine == Engine.SERVER && !Settings.serverConfigured -> "Set up the home server above to use it"
        else -> listOfNotNull(EngineStats.summary(engine), EngineStats.householdSummary(engine)).joinToString("\n")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(engine.label)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = { on ->
            val othersOn = Engine.entries.any { it != engine && EngineStats.enabled(it) }
            if (!on && !othersOn) {
                Toast.makeText(context, "At least one engine must stay on", Toast.LENGTH_SHORT).show()
            } else {
                checked = on
                Settings.setEngineEnabled(engine, on)
            }
        })
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Toggle(title: String, subtitle: String?, initial: Boolean, onChange: (Boolean) -> Unit) {
    // Keyed on the saved value: a setting changed elsewhere (sync, profile switch) shows here too.
    var checked by remember(initial) { mutableStateOf(initial) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = {
            checked = it
            onChange(it)
        })
    }
}


/** Instant play: what the home server downloaded overnight, and a button to fill it now. */
@Composable
private fun InstantPlayRow() {
    val status by app.bipplay.data.HomeCache.status.collectAsState()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("Instant play", style = MaterialTheme.typography.bodyLarge)
        Text(
            status?.let { app.bipplay.data.HomeCache.summary(it) }
                ?: "The home server downloads what you'll likely watch next each night (next episodes, " +
                    "unfinished videos, top of For you). Those start at once.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!app.bipplay.data.Profiles.isKid && status?.enabled != false) {
            OutlinedButton(onClick = {
                message = "Starting…"
                scope.launch {
                    message = withContext(Dispatchers.IO) {
                        runCatching {
                            if (ServerClient.prefetchRun()) "Downloading now; videos become ready one by one"
                            else "Already downloading"
                        }.getOrElse { "Failed: ${it.friendly()}" }
                    }
                }
            }) { Text("Download now") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (app.bipplay.data.OfflineCopies.supported) TakeItWithYouRow()
    }
}

/** Copies of the home videos on this phone, refreshed while it charges on Wi-Fi. */
@Composable
private fun TakeItWithYouRow() {
    val st by app.bipplay.data.OfflineCopies.status.collectAsState()
    var on by remember { mutableStateOf(Settings.takeItWithYou) }
    var gb by remember { mutableStateOf(Settings.takeItWithYouGb) }
    val scope = rememberCoroutineScope()
    Toggle(
        "Take it with you",
        "While the phone charges on Wi-Fi, keep copies of the instant-play videos here, for the car " +
            "or the plane (no data needed).",
        on,
    ) { on = it; Settings.takeItWithYou = it }
    if (on) {
        Row(
            Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Up to", style = MaterialTheme.typography.bodySmall)
            listOf(2, 4, 8, 16).forEach { size ->
                androidx.compose.material3.FilterChip(
                    selected = gb == size, onClick = { gb = size; Settings.takeItWithYouGb = size },
                    label = { Text("$size GB", maxLines = 1, softWrap = false) }, colors = activeChipColors(),
                )
            }
        }
        val gbUsed = String.format(java.util.Locale.US, "%.1f", st.bytes / 1_073_741_824.0)
        Text(
            "${st.count} video${if (st.count == 1) "" else "s"} on this phone · $gbUsed GB" +
                (st.message?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !st.running, onClick = {
                scope.launch(Dispatchers.IO) { app.bipplay.data.OfflineCopies.sync() }
            }) { Text("Copy now") }
            if (st.count > 0) OutlinedButton(enabled = !st.running, onClick = {
                scope.launch(Dispatchers.IO) { app.bipplay.data.OfflineCopies.clear() }
            }) { Text("Remove all") }
        }
    }
}
