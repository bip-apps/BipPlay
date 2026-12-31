package app.bipplay.ui

import app.bipplay.data.ParentPolicy
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.bipplay.data.CrashLog
import app.bipplay.data.Diagnostics
import app.bipplay.data.Checkup.Fix as CheckFix
import app.bipplay.data.Checkup.State as CheckState
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import app.bipplay.data.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings (owner, 2026-12-04: "make it easy to use"): a search box and six short pages instead of one
 * long list. Each page groups a few options in cards; every option of the old list is still here.
 */
private enum class SettingsPage(val title: String, val icon: ImageVector) {
    FAMILY("Family & parents", Icons.Default.FamilyRestroom),
    PRIVACY("Privacy", Icons.Default.Lock),
    PLAYBACK("Playback", Icons.Default.PlayCircle),
    SERVER("Home server & devices", Icons.Default.Router),
    ENGINES("Video engines", Icons.Default.Tune),
    HELP("Help & check-up", Icons.Default.Info),
}

/** What the settings search finds: the option's name, more words people may type, and its page. */
private class SettingsEntry(val label: String, val words: String, val page: SettingsPage)

private val SETTINGS_INDEX = listOf(
    SettingsEntry("Family profiles & Kids mode", "profile kids child limit bedtime channels time", SettingsPage.FAMILY),
    SettingsEntry("Ask for the PIN: Smart or Always", "pin code parent password lock smart always", SettingsPage.FAMILY),
    SettingsEntry("This is a parent's phone", "pin parent phone trusted", SettingsPage.FAMILY),
    SettingsEntry("Use fingerprint", "fingerprint face biometric unlock pin", SettingsPage.FAMILY),
    SettingsEntry("Open on \"Who's watching?\"", "profile start open pick choose", SettingsPage.FAMILY),
    SettingsEntry("Parent PIN for grown-ups on this TV", "tv pin grown-up adult guard", SettingsPage.FAMILY),
    SettingsEntry("Shared outside the family", "share friends circles others link stop", SettingsPage.FAMILY),
    SettingsEntry("Save my searches", "search history privacy keep save", SettingsPage.PRIVACY),
    SettingsEntry("Clear search history", "search history delete clear erase", SettingsPage.PRIVACY),
    SettingsEntry("Keep watch history", "watch history watched privacy", SettingsPage.PRIVACY),
    SettingsEntry("Resume where I left off", "resume continue position", SettingsPage.PLAYBACK),
    SettingsEntry("Large video tiles", "appearance feed compact list layout thumbnails cards", SettingsPage.PLAYBACK),
    SettingsEntry("Hide Shorts", "shorts short videos hide", SettingsPage.PLAYBACK),
    SettingsEntry("Ask before videos marked for viewer discretion", "age warning mature discretion", SettingsPage.PLAYBACK),
    SettingsEntry("Autoplay", "autoplay next related queue", SettingsPage.PLAYBACK),
    SettingsEntry("Picture-in-picture", "pip floating window small", SettingsPage.PLAYBACK),
    SettingsEntry("Bip, the little robot", "bip robot companion voice talk", SettingsPage.PLAYBACK),
    SettingsEntry("SponsorBlock", "sponsor skip ads intro outro", SettingsPage.PLAYBACK),
    SettingsEntry("Show dislikes", "dislike thumbs", SettingsPage.PLAYBACK),
    SettingsEntry("Server address and token", "server home tailscale address token connect https", SettingsPage.SERVER),
    SettingsEntry("Join a circle / Scan QR code", "join circle qr scan invite code family", SettingsPage.SERVER),
    SettingsEntry("Sync subscriptions & history", "sync server subscriptions", SettingsPage.SERVER),
    SettingsEntry("Connect another device (QR code)", "tv tablet pair connect qr device", SettingsPage.SERVER),
    SettingsEntry("Name of this device", "device name watch on", SettingsPage.SERVER),
    SettingsEntry("Instant play", "instant download overnight prefetch", SettingsPage.SERVER),
    SettingsEntry("Take it with you", "offline copies car plane download", SettingsPage.SERVER),
    SettingsEntry("Video engines", "engine newpipe innertube yt-dlp source", SettingsPage.ENGINES),
    SettingsEntry("Check for updates", "update version new", SettingsPage.HELP),
    SettingsEntry("Show the tour again", "tour help intro how", SettingsPage.HELP),
    SettingsEntry("Check everything", "check diagnostics test problem not working broken help fix", SettingsPage.HELP),
    SettingsEntry("Crash reports", "crash bug report error", SettingsPage.HELP),
    SettingsEntry("Send crash reports to my home server", "crash report send server problem", SettingsPage.PRIVACY),
)

private fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "")

/** Every typed word must start a word of the option's name or extra words ("fing" finds "Use fingerprint"). */
private fun searchSettings(query: String, onTv: Boolean, phone: Boolean): List<SettingsEntry> {
    val typed = fold(query).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    if (typed.isEmpty()) return emptyList()
    return SETTINGS_INDEX.filter { e ->
        if (e.label.contains("this TV") && !onTv) return@filter false
        if (e.label == "Large video tiles" && onTv) return@filter false
        if ((e.label.startsWith("Open on") || e.label.startsWith("Show the tour")) && !phone) return@filter false
        val words = fold(e.label + " " + e.words + " " + e.page.title).split(Regex("[^\\p{L}\\p{N}]+"))
        typed.all { t -> words.any { it.startsWith(t) } }
    }
}

@Composable
fun SettingsScreen(openFamily: (() -> Unit)? = null, openTour: (() -> Unit)? = null,
                   openSharedOutside: (() -> Unit)? = null,
                   /** "help": open straight on Help & check-up and run Check everything (from a problem screen). */
                   start: String? = null, openProvision: (() -> Unit)? = null) {
    // Kids can't change settings (server, engines...) without a parent.
    var parentOk by remember { mutableStateOf(!app.bipplay.data.Profiles.isKid) }
    if (!parentOk) {
        // A kid's profile: always asked (the PIN; on a parent's phone also the parent's fingerprint).
        var declined by remember { mutableStateOf(false) }
        LaunchedEffect(declined) {
            if (!declined) app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.HIGH,
                "Settings need a parent", checkProfile = app.bipplay.data.Profiles.currentId,
                onCancel = { declined = true }) { parentOk = true }
        }
        if (declined) Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Settings need a parent.")
            OutlinedButton(onClick = { declined = false }) { Text("Ask a parent") }
        }
        return
    }
    val context = LocalContext.current
    val onTv = remember { isTelevision(context) }
    var pageName by rememberSaveable { mutableStateOf<String?>(if (start == "help") SettingsPage.HELP.name else null) }
    val page = pageName?.let { n -> SettingsPage.entries.firstOrNull { it.name == n } }
    BackHandler(enabled = page != null) { pageName = null }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (page == null) SettingsHome(onTv = onTv, phone = openTour != null, open = { pageName = it.name })
        else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { pageName = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Settings")
                }
                Spacer(Modifier.width(4.dp))
                Text(page.title, style = MaterialTheme.typography.headlineSmall)
            }
            when (page) {
                SettingsPage.FAMILY -> FamilyPage(openFamily, openSharedOutside, onTv)
                SettingsPage.PRIVACY -> PrivacyPage()
                SettingsPage.PLAYBACK -> PlaybackPage(onTv)
                SettingsPage.SERVER -> ServerPage(openProvision)
                SettingsPage.ENGINES -> Group(null) { VideoEnginesSection() }
                SettingsPage.HELP -> HelpPage(openTour, autoCheck = start == "help", openPage = { pageName = it.name })
            }
        }
    }
}

/** The first page: the search box, then one card per page with what's set there now. */
@Composable
private fun SettingsHome(onTv: Boolean, phone: Boolean, open: (SettingsPage) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    Text("Settings", style = MaterialTheme.typography.headlineMedium)
    if (app.bipplay.data.AppUpdate.supported && Settings.serverConfigured) {
        val offer by app.bipplay.data.AppUpdate.offer.collectAsState()
        if (offer != null) UpdateBanner()
    }
    RemoteTextField(
        value = query, onValueChange = { query = it.take(40) }, singleLine = true,
        placeholder = { Text("Search settings (PIN, history, server…)") },
        modifier = Modifier.fillMaxWidth(),
    )
    if (query.isNotBlank()) {
        val found = searchSettings(query, onTv, phone)
        if (found.isEmpty()) Text("Nothing called \"$query\". Try another word, or open the pages below.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Group(null) {
            found.forEach { e ->
                NavRow(icon = Icons.Default.Search, title = e.label, subtitle = "In ${e.page.title}") { query = ""; open(e.page) }
            }
        }
    }
    val me by app.bipplay.data.Profiles.current.collectAsState()
    val pinSet by app.bipplay.data.Profiles.parentPinSet.collectAsState()
    val sync by SyncManager.status.collectAsState()
    val searches by app.bipplay.data.SearchHistoryStore.entries.collectAsState()
    val access = app.bipplay.data.ParentAccess
    Group(null) {
        SettingsPage.entries.forEach { p ->
            val summary = when (p) {
                SettingsPage.FAMILY -> if (pinSet && !me.isGuest) listOfNotNull(
                    "Parent PIN: " + if (access.mode == ParentPolicy.Mode.SMART) "Smart" else "Always",
                    "this is a parent's phone".takeIf { access.parentPhone },
                    "fingerprint on".takeIf { access.parentPhone && access.biometricWanted && access.biometricAvailable },
                ).joinToString(" · ") else "Profiles, kids mode, parent PIN"
                SettingsPage.PRIVACY -> listOf(
                    if (me.isGuest) "Guest searches are never saved"
                    else if (app.bipplay.data.SearchHistoryStore.saving) "Searches saved here (${searches.size})"
                    else "Searches not saved",
                    if (Settings.keepHistory) "watch history kept" else "no watch history",
                ).joinToString(" · ")
                SettingsPage.PLAYBACK -> listOfNotNull(
                    "Shorts hidden".takeIf { Settings.hideShorts },
                    "autoplay".takeIf { Settings.autoplay },
                    "picture-in-picture".takeIf { Settings.pictureInPicture },
                    "Bip".takeIf { Settings.bipCompanion != "off" },
                ).joinToString(" · ").ifEmpty { "Resume, Shorts, autoplay, Bip" }
                SettingsPage.SERVER -> if (Settings.serverConfigured) sync.ifBlank { "Connected" }
                    else "Not connected: BipPlay works without it"
                SettingsPage.ENGINES -> "How videos are found and played"
                SettingsPage.HELP -> appVersionLabel()
            }
            NavRow(icon = p.icon, title = p.title, subtitle = summary) { open(p) }
        }
    }
}

@Composable
private fun appVersionLabel(): String {
    val context = LocalContext.current
    return remember {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "BipPlay ${info.versionName} · build ${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)}"
        }.getOrDefault("BipPlay")
    }
}

// ------------------------------------------------------------------ pages

@Composable
private fun FamilyPage(openFamily: (() -> Unit)?, openSharedOutside: (() -> Unit)?, onTv: Boolean) {
    if (openFamily != null) Group("Family") {
        NavRow(icon = Icons.Default.FamilyRestroom, title = "Family profiles & Kids mode",
            subtitle = "A profile for each person; for kids: allowed channels, daily time and bedtime", onClick = openFamily)
        // Circles (public app only): what the family shares with friends and by link, with Stop / Stop all.
        if (openSharedOutside != null) SharedOutsideRow(openSharedOutside)
        // Phone: open on "Who's watching?" (also switchable on that page).
        if (app.bipplay.data.AppUpdate.supported) Toggle(
            "Open on \"Who's watching?\"", "Pick a profile (or Guest) each time BipPlay opens",
            Settings.askProfileAtStart,
        ) { Settings.askProfileAtStart = it }
        // TV: grown-up profiles need the parent PIN (kids can't pick Dad's profile).
        if (onTv) Toggle("Parent PIN for grown-ups on this TV", "Kids can't pick a grown-up's profile (no kids rules there)",
            Settings.tvGuardGrownUps) { Settings.tvGuardGrownUps = it }
    }
    ParentsSection()
}

@Composable
private fun PrivacyPage() {
    SearchPrivacySection()
    Group("Watching") {
        Toggle("Keep watch history", "Stored on this phone (and your server if sync is on)", Settings.keepHistory) {
            Settings.keepHistory = it
        }
    }
    if (Settings.serverConfigured) Group("Problems") {
        Toggle("Send crash reports to my home server",
            "If BipPlay closes unexpectedly: versions, device model and the error. No videos, no searches, no names.",
            Settings.sendCrashReports) { Settings.sendCrashReports = it }
    }
    Text("SponsorBlock and dislikes (in Playback) say there what they send.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PlaybackPage(onTv: Boolean) {
    if (!onTv) Group("Appearance") {
        Toggle("Large video tiles", "Full-width pictures and big resume cards. Turn off for a compact feed.",
            Settings.largeFeedTiles) { Settings.largeFeedTiles = it }
    }
    Group("Videos") {
        Toggle("Resume where I left off", null, Settings.resumePlayback) { Settings.resumePlayback = it }
        Toggle("Hide Shorts", "In feed, search and channels", Settings.hideShorts) { Settings.hideShorts = it }
        Toggle("Autoplay", "When the queue ends, play a related video", Settings.autoplay) { Settings.autoplay = it }
        Toggle("Picture-in-picture", "Pressing Home while a video plays keeps it in a small floating window",
            Settings.pictureInPicture) { Settings.pictureInPicture = it }
        Toggle("Ask before videos marked for viewer discretion",
            "Grown-ups choose Play or Cancel first. Kids never see these videos.",
            Settings.askViewerDiscretion) { Settings.askViewerDiscretion = it }
    }
    // Bip, the little robot companion (trial).
    var bip by remember { mutableStateOf(Settings.bipCompanion) }
    Group("Bip, the little robot") {
        Toggle("Bip is here", "Watches searches, cheers, and says kindly when something isn't for kids",
            bip != "off") { bip = if (it) "everyone" else "off"; Settings.bipCompanion = bip }
        if (bip != "off") {
            Toggle("Only on kids' profiles", "Off: Bip is there for everyone (quiet: no voice for adults)",
                bip == "kids") { bip = if (it) "kids" else "everyone"; Settings.bipCompanion = bip }
            Toggle("Bip talks", "Kids hear his lines in his own robot voice", Settings.bipTalks) { Settings.bipTalks = it }
        }
    }
    Group("Extras") {
        Toggle("SponsorBlock", "Skip sponsors, self-promo, intros/outros. Private: only a partial hash of the video ID is sent.",
            Settings.sponsorBlock) { Settings.sponsorBlock = it }
        Toggle("Show dislikes", "From Return YouTube Dislike. Sends the video ID to returnyoutubedislikeapi.com.",
            Settings.showDislikes) { Settings.showDislikes = it }
    }
}

@Composable
private fun ServerPage(openProvision: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val syncStatus by SyncManager.status.collectAsState()
    var serverUrl by remember { mutableStateOf(Settings.serverUrl) }
    var token by remember { mutableStateOf(Settings.serverToken ?: "") }
    var serverStatus by remember { mutableStateOf<String?>(null) }
    var showPairQr by remember { mutableStateOf(false) }
    if (showPairQr) ConnectAnotherDeviceDialog(onDismiss = { showPairQr = false })
    var showJoin by remember { mutableStateOf(false) }
    if (showJoin) JoinCircleDialog(onDismiss = { showJoin = false })

    val invite by app.bipplay.data.FamilyInvite.pending.collectAsState()
    if (invite != null) Group(null) {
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

    Group("Connection") {
        if (openProvision != null && !app.bipplay.data.Profiles.isKid) {
            OutlinedButton(onClick = openProvision, modifier = Modifier.fillMaxWidth()) { Text("Set up a new Bip Home") }
        }
        Text(if (Settings.serverConfigured) syncStatus.ifBlank { "Connected" } else "Not connected. BipPlay works without a home server.",
            style = MaterialTheme.typography.bodyMedium)
        // Easiest: join a circle (scan the QR code a family member's phone shows: an invite or a
        // pairing code; or type the address and the code), or scan directly.
        val scan = app.bipplay.data.Pairing.scanner
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showJoin = true }) { Text("Join a circle") }
            if (scan != null) OutlinedButton(onClick = scan) { Text("Scan QR code") }
        }
        Toggle("Sync subscriptions & history", "Through your home server", Settings.syncEnabled) {
            Settings.syncEnabled = it
        }
        if (Settings.serverConfigured) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scope.launch { SyncManager.syncNow() } }) { Text("Sync now") }
            OutlinedButton(onClick = { showPairQr = true }) { Text("Connect another device") }
        }
    }

    // "Living room TV", "Massi's phone": how this device appears in "Watch on…" elsewhere.
    if (Settings.serverConfigured) Group("This device") {
        var deviceName by remember { mutableStateOf(app.bipplay.data.RemoteLink.deviceName) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RemoteTextField(value = deviceName, onValueChange = { deviceName = it.take(60) }, singleLine = true,
                label = { Text("Name of this device") }, modifier = Modifier.weight(1f))
            TextButton(enabled = deviceName.isNotBlank() && deviceName != app.bipplay.data.RemoteLink.deviceName,
                onClick = { app.bipplay.data.RemoteLink.deviceName = deviceName }) { Text("Save") }
        }
        InstantPlayRow()
    }

    var typing by rememberSaveable { mutableStateOf(!Settings.serverConfigured) }
    Group("Type the address yourself") {
        if (!typing) {
            NavRow(icon = Icons.Default.Router, title = "Server address and token",
                subtitle = Settings.serverUrl.ifBlank { "Only needed without a QR code" }) { typing = true }
            return@Group
        }
        Text(
            "Type your Tailscale HTTPS address, e.g. https://myserver.tail1234.ts.net, and the token " +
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
        serverStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        // "Home Wi-Fi only" server: say plainly how this device trusts it, and let it be forgotten.
        var pin by remember { mutableStateOf(Settings.serverPin) }
        LaunchedEffect(serverStatus) { pin = Settings.serverPin }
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
    }
}

@Composable
private fun HelpPage(openTour: (() -> Unit)?, autoCheck: Boolean = false, openPage: (SettingsPage) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var crash by remember { mutableStateOf(CrashLog.last()) }
    var diag by remember { mutableStateOf<List<Diagnostics.Check>>(emptyList()) }
    var diagRunning by remember { mutableStateOf(false) }
    var checkup by remember { mutableStateOf<List<app.bipplay.data.Checkup.Item>>(emptyList()) }
    var checking by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    fun runCheck() {
        if (checking) return
        checking = true
        scope.launch {
            checkup = app.bipplay.data.Checkup.run()
            crash = CrashLog.last()
            checking = false
        }
    }
    LaunchedEffect(Unit) { if (autoCheck) runCheck() }
    CheckEverything(checkup, checking, onRun = ::runCheck) { fix ->
        when (fix) {
            app.bipplay.data.Checkup.Fix.SERVER -> openPage(SettingsPage.SERVER)
            app.bipplay.data.Checkup.Fix.ENGINES -> openPage(SettingsPage.ENGINES)
            app.bipplay.data.Checkup.Fix.FAMILY -> openPage(SettingsPage.FAMILY)
            app.bipplay.data.Checkup.Fix.UPDATE ->
                scope.launch { app.bipplay.data.AppUpdate.downloadAndInstall(context) }
            app.bipplay.data.Checkup.Fix.RETRY -> runCheck()
            else -> {}
        }
    }
    Group("About") {
        // Which build this is (VERSION + build number), e.g. for "is the TV up to date?".
        Text(appVersionLabel(), style = MaterialTheme.typography.bodyLarge)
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
        // Phone: the first-use tour again (three short pages on how the app works).
        if (openTour != null) OutlinedButton(onClick = openTour) { Text("Show the tour again") }
    }
    // The engine-by-engine test stays, folded away: for whoever looks after the server.
    Group("Technical test") {
        TextButton(onClick = { showDetails = !showDetails }) {
            Text(if (showDetails) "Hide the test of each engine" else "Test each engine (technical)")
        }
        if (showDetails) Text("Tests each engine (finding links and downloading), search and the feed from this device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (showDetails) OutlinedButton(enabled = !diagRunning, onClick = {
            diagRunning = true
            scope.launch {
                diag = Diagnostics.run()
                diagRunning = false
            }
        }) { Text(if (diagRunning) "Running…" else "Run diagnostics") }
        if (showDetails) diag.forEach { c ->
            Text(
                (if (c.ok) "✓ " else if (c.skipped) "– " else "✗ ") + "${c.name}: ${c.detail}",
                style = MaterialTheme.typography.bodySmall,
                color = if (c.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }
    }
    Group("Crash reports") {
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
                    checkup = checkup.filter { it.fix != app.bipplay.data.Checkup.Fix.CRASH }
                }) { Text("Delete") }
            }
        }
    }
}

/** "Check everything": one button, then one plain line per part, green or with "Fix it". */
@Composable
private fun CheckEverything(
    items: List<app.bipplay.data.Checkup.Item>,
    running: Boolean,
    onRun: () -> Unit,
    onFix: (app.bipplay.data.Checkup.Fix) -> Unit,
) {
    Group("Something not working?") {
        if (items.isEmpty()) Text(
            "Checks the internet, the home server, playing videos, search, updates and the parent PIN, in a few seconds.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        ) else Text(
            app.bipplay.data.Checkup.headline(items),
            style = MaterialTheme.typography.titleMedium,
            color = if (items.any { it.state == CheckState.PROBLEM }) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
        )
        Button(enabled = !running, onClick = onRun, modifier = Modifier.fillMaxWidth()) {
            if (running) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Checking…")
            } else Text(if (items.isEmpty()) "Check everything" else "Check again")
        }
        items.forEach { item ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(item.emoji, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall)
                    Text(item.detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                val fixable = item.fix != CheckFix.NONE && item.fix != CheckFix.CRASH
                when {
                    item.state == CheckState.OK -> Text("✓", style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.primary)
                    fixable -> OutlinedButton(onClick = { onFix(item.fix) }) {
                        Text(when (item.fix) {
                            CheckFix.RETRY -> "Again"
                            CheckFix.UPDATE -> "Install"
                            CheckFix.SERVER -> if (item.state == CheckState.SKIPPED) "Set up" else "Fix it"
                            else -> "Fix it"
                        })
                    }
                    item.state == CheckState.SKIPPED -> Text("–", style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Text("!", style = MaterialTheme.typography.titleLarge,
                        color = if (item.state == CheckState.PROBLEM) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.tertiary)
                }
            }
        }
    }
}

/**
 * Settings -> Parents (owner, 2026-12-03): when the parent PIN is asked. Only with a parent PIN set,
 * and only on a grown-up's profile.
 */
@Composable
private fun ParentsSection() {
    val pinSet by app.bipplay.data.Profiles.parentPinSet.collectAsState()
    val me by app.bipplay.data.Profiles.current.collectAsState()
    if (me.isKid || me.isGuest) return
    if (!pinSet) {
        Group("Parent PIN") {
            Text("No parent PIN yet. Set one in Family profiles & Kids mode: then kids can't change their own rules.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val access = app.bipplay.data.ParentAccess
    var mode by remember { mutableStateOf(access.mode) }
    var parentPhone by remember { mutableStateOf(access.parentPhone) }
    var biometric by remember { mutableStateOf(access.biometricWanted) }
    Group("When to ask for the parent PIN") {
        ChoiceRow(
            selected = mode == ParentPolicy.Mode.SMART, title = "Smart (recommended)",
            subtitle = "Only when it matters. Kids' rules: once, then not again for 10 minutes. Removing limits, " +
                "deleting a profile, PINs and invites: every time.",
        ) {
            if (mode != ParentPolicy.Mode.SMART) access.ask(ParentPolicy.Risk.HIGH, "Asking for the PIN less often needs a parent") {
                access.mode = ParentPolicy.Mode.SMART; mode = ParentPolicy.Mode.SMART
            }
        }
        ChoiceRow(selected = mode == ParentPolicy.Mode.ALWAYS, title = "Always",
            subtitle = "Every time something parental is done.") {
            access.mode = ParentPolicy.Mode.ALWAYS; mode = ParentPolicy.Mode.ALWAYS; access.session.end()
        }
        Text("Kids' and guests' profiles are always asked.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp))
    }
    if (!access.sharedDevice) Group("This phone") {
        SwitchRow("This is a parent's phone",
            "The PIN is kept here, encrypted, so you're asked less. Not on a kid's phone or a shared tablet.",
            checked = parentPhone,
        ) { on ->
            if (on) access.ask(ParentPolicy.Risk.HIGH, "Making this a parent's phone needs the parent PIN") { pin ->
                if (pin.isNotEmpty()) { access.setParentPhone(pin); parentPhone = access.parentPhone }
            } else { access.setParentPhone(null); parentPhone = false }
        }
        if (parentPhone) {
            val available = remember { access.biometricAvailable }
            SwitchRow("Use fingerprint",
                if (available) "Your fingerprint or face instead of typing the PIN, also to leave a kid's profile on this phone."
                else "No fingerprint or screen lock set up on this phone: the PIN is used.",
                checked = biometric && available, enabled = available,
            ) { access.biometricWanted = it; biometric = it }
        }
    }
}

/** Settings -> Privacy: "Save my searches" (per profile, on this device only). */
@Composable
private fun SearchPrivacySection() {
    val store = app.bipplay.data.SearchHistoryStore
    val me by app.bipplay.data.Profiles.current.collectAsState()
    val entries by store.entries.collectAsState()
    var saving by remember(me.id) { mutableStateOf(store.saving) }
    var offerClear by remember { mutableStateOf(false) }
    Group("Searches") {
        if (me.isGuest) {
            Text("Guest searches are never saved.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Group
        }
        val kid = app.bipplay.data.SearchHistoryRules.needsParent(me)
        SwitchRow("Save my searches", "On this device only, for ${me.name}. Never sent anywhere.", checked = saving) { on ->
            val apply = { parentOk: Boolean ->
                store.setSaving(on, parentOk); saving = on
                if (!on && store.entries.value.isNotEmpty()) offerClear = true
            }
            if (!on && kid) app.bipplay.data.ParentAccess.ask(ParentPolicy.Risk.MEDIUM,
                "Turning off ${me.name}'s search history needs a parent") { apply(true) }
            else apply(false)
        }
        if (entries.isNotEmpty()) TextButton(onClick = { offerClear = true }) { Text("Clear search history (${entries.size})") }
        if (offerClear) androidx.compose.material3.AlertDialog(
            onDismissRequest = { offerClear = false },
            title = { Text(if (saving) "Clear the saved searches?" else "Clear the saved searches too?") },
            text = { Text(if (saving) "The ${entries.size} saved searches go now." else
                "New searches won't be saved. The ${entries.size} saved ones can stay for suggestions, or go now.") },
            confirmButton = { TextButton(onClick = {
                offerClear = false
                if (kid) app.bipplay.data.ParentAccess.ask(ParentPolicy.Risk.MEDIUM,
                    "Clearing ${me.name}'s searches needs a parent") { store.clearAll(parentOk = true) }
                else store.clearAll()
            }) { Text("Clear them") } },
            dismissButton = { TextButton(onClick = { offerClear = false }) { Text("Keep them") } },
        )
    }
}

// ------------------------------------------------------------------ building blocks

/** A titled card holding a few rows. */
@Composable
private fun Group(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        title?.let {
            Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        }
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content)
        }
    }
}

/** Rows light up when the TV remote is on them. */
@Composable
private fun Modifier.rowFocus(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this.clip(RoundedCornerShape(14.dp))
        .background(if (focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent)
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
}

/** A row that opens something: icon, title, one line of what's set now, and an arrow. */
@Composable
private fun NavRow(icon: ImageVector, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().rowFocus().clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** An on/off row: the whole row is the switch (easy to hit, one stop for the TV remote). */
@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().rowFocus()
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** One of a few choices (a radio button row). */
@Composable
private fun ChoiceRow(selected: Boolean, title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().rowFocus().selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        .padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Toggle(title: String, subtitle: String?, initial: Boolean, onChange: (Boolean) -> Unit) {
    // Keyed on the saved value: a setting changed elsewhere (sync, profile switch) shows here too.
    var checked by remember(initial) { mutableStateOf(initial) }
    SwitchRow(title, subtitle, checked) { checked = it; onChange(it) }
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
        Text(
            app.bipplay.data.Defaults.AUTO_COPIES_NOTE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
