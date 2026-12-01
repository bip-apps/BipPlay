package app.bipplay.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.bipplay.data.FamilyInvite
import app.bipplay.data.FamilyProfile
import app.bipplay.data.Pairing
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Parents: "Invite someone to BipPlay". Picks who it is for (a profile, or someone new), asks the
 * home server for an invite (7 days, one phone) and shows it as a big QR code: the app link, scanned in
 * BipPlay → Settings → Home server → Join a circle (no family page needed). "Send" opens Android's
 * share sheet (WhatsApp, SMS…) for someone who isn't there.
 */
@Composable
fun InviteDialog(parentPin: String?, onDismiss: () -> Unit) {
    val profiles by Profiles.all.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var who by remember { mutableStateOf<FamilyProfile?>(null) }   // null = someone new
    var name by remember { mutableStateOf("") }
    var kid by remember { mutableStateOf(false) }
    var age by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var link by remember { mutableStateOf<ServerClient.Invite?>(null) }
    // "Also invite to photos": offered when the home server is linked to the family photo app (BipPic).
    var canPhotos by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        canPhotos = withContext(Dispatchers.IO) { runCatching { ServerClient.circleInvites() }.getOrDefault(false) }
    }

    fun share(invite: ServerClient.Invite, forName: String) {
        // With the family page: its link installs the app. Without it: the app link, and how to type it.
        val text = if (invite.circle) {
            "Hi $forName! Here are our family's photos (BipPic) and videos (BipPlay, no ads). Open this link on your " +
                "phone to install them: ${invite.shareUrl}\nPhotos: one phone, 2 days. Videos: one phone, 7 days."
        } else if (invite.pageUrl != null) {
            "Hi $forName! Here is BipPlay, our family's video app (no ads). Open this link on your phone " +
                "to install it: ${invite.pageUrl}\nIt works for one phone, for 7 days."
        } else {
            val typed = invite.code?.let {
                "\nOr in BipPlay → Settings → Home server → Join a circle → Type a code: " +
                    "address ${Settings.serverUrl.trimEnd('/')}, code $it"
            } ?: ""
            "Hi $forName! Join our family on BipPlay (no ads). With BipPlay installed, open this link on your phone: " +
                "${invite.shareUrl}$typed\nIt works for one phone, for 7 days."
        }
        context.startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send the invite",
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (link == null) "Invite someone to BipPlay" else "Invite ready") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val done = link
                if (done != null) {
                    // Photos and videos: one QR code, the photo app's invite page (it offers both apps).
                    if (done.circle) done.qrLink?.let { page ->
                        val qr = remember(page) { Pairing.qr(page) }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.background(Color.White).padding(8.dp)) {
                                Image(qr, contentDescription = "Invite QR code", modifier = Modifier.size(240.dp))
                            }
                        }
                        Text("Photos and videos in one code. With their camera: a page with BipPic (photos) and BipPlay " +
                            "(videos), to download or open each. Scanning it in BipPlay or BipPic works too.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("Or send this link (WhatsApp, SMS…):", style = MaterialTheme.typography.bodySmall)
                        Text(done.shareUrl, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        return@Column
                    }
                    // Face to face: the other phone scans this (BipPlay → Settings → Home server → Join a circle).
                    done.appLink?.let { app ->
                        val qr = remember(app) { Pairing.qr(app) }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.background(Color.White).padding(8.dp)) {
                                Image(qr, contentDescription = "Invite QR code", modifier = Modifier.size(240.dp))
                            }
                        }
                        Text("On the other phone: BipPlay → Settings → Home server → Join a circle → Scan QR code.",
                            style = MaterialTheme.typography.bodyMedium)
                        done.code?.let { code ->
                            Text("No camera? Type a code: address ${Settings.serverUrl.trimEnd('/')} and this code:",
                                style = MaterialTheme.typography.bodySmall)
                            Text(code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Text(
                        if (done.pageUrl != null) "Or send this link (WhatsApp, SMS…). It opens a page to install BipPlay; the " +
                            "phone joins the family by itself the first time it is on the home Wi-Fi."
                        else "Or send the invite (WhatsApp, SMS…) to someone who already has BipPlay.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(done.shareUrl, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    return@Column
                }
                Text("Who is it for?", style = MaterialTheme.typography.labelLarge)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    profiles.filter { it.id != FamilyProfile.HOME.id }.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { p ->
                                FilterChip(selected = who?.id == p.id, onClick = { who = p },
                                    label = { Text(p.name + if (p.isKid) " (kid)" else "") }, colors = activeChipColors())
                            }
                        }
                    }
                    FilterChip(selected = who == null, onClick = { who = null }, label = { Text("Someone new") },
                        colors = activeChipColors())
                }
                if (who == null) {
                    OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("Name") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !kid, onClick = { kid = false }, label = { Text("Adult") }, colors = activeChipColors())
                        FilterChip(selected = kid, onClick = { kid = true }, label = { Text("Kid") }, colors = activeChipColors())
                    }
                    if (kid) {
                        Text("Age (sets how strict BipPlay is; change it later in Family)", style = MaterialTheme.typography.bodySmall)
                        listOf(3..6, 7..10, 11..14).forEach { range ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                range.forEach { a ->
                                    FilterChip(selected = age == a, onClick = { age = a }, label = { Text("$a") },
                                        colors = activeChipColors())
                                }
                            }
                        }
                    }
                }
                if (canPhotos) {
                    FilterChip(selected = photos, onClick = { photos = !photos }, label = { Text("Also invite to photos") },
                        colors = activeChipColors())
                    if (photos) Text("One QR code for BipPlay and the family photos (BipPic). The family admin approves " +
                        "them in BipPic.", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    if (who?.isKid == true || (who == null && kid)) "This phone will open on the kid's profile, with the kids rules."
                    else "This phone will open on this profile.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val done = link
            if (done != null) {
                Button(onClick = { share(done, who?.name ?: name.trim()) }) { Text("Send") }
            } else {
                Button(enabled = !busy && (who != null || name.isNotBlank()), onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val target = who
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val alsoPhotos = canPhotos && photos
                                if (target != null) ServerClient.createInvite(target.id, null, parentPin, alsoPhotos)
                                else ServerClient.createInvite(null, FamilyProfile(
                                    id = "", name = name.trim(), kind = if (kid) "kid" else "adult",
                                    languages = Profiles.current.value.languages, age = if (kid) age else null,
                                ), parentPin, alsoPhotos)
                            }
                        }.onSuccess { invite ->
                            link = invite
                            Profiles.refresh()
                            // The QR code shows first; "Send" shares it when the person isn't here.
                            if (invite.appLink == null) share(invite, target?.name ?: name.trim())
                        }.onFailure { error = it.friendly() }
                        busy = false
                    }
                }) { Text(if (busy) "Creating…" else "Create invite") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(if (link == null) "Cancel" else "Done") } },
    )
}

/** On the invited phone: the invite is waiting for the home Wi-Fi, it worked, or it can't work. */
@Composable
fun FamilyInviteDialogs() {
    val joined by FamilyInvite.joined.collectAsState()
    val problem by FamilyInvite.problem.collectAsState()
    joined?.let { p ->
        AlertDialog(
            onDismissRequest = { FamilyInvite.joined.value = null },
            title = { Text(if (p.id != FamilyProfile.HOME.id) "You're in: profile ${p.name}" else "You're in the family circle!") },
            text = { Text("BipPlay is now connected to the family's home server: your likes and history follow you, " +
                "with suggestions made for you.") },
            confirmButton = { Button(onClick = { FamilyInvite.joined.value = null }) { Text("Let's go") } },
        )
    }
    problem?.let { msg ->
        AlertDialog(
            onDismissRequest = { FamilyInvite.problem.value = null },
            title = { Text("The family invite didn't work") },
            text = { Text("$msg BipPlay still works on this phone; ask for a new invite to join the family.") },
            confirmButton = { Button(onClick = { FamilyInvite.problem.value = null }) { Text("OK") } },
        )
    }
}

/**
 * "Join the circle at <host>?" for an invite that was scanned, opened or typed (Join a circle). On OK
 * it is kept and tried at once: joined -> the "You're in: profile …" dialog; refused -> why; the
 * server not reachable from here -> kept, it joins by itself on the home Wi-Fi (or Tailscale).
 */
@Composable
fun InviteConfirmDialog() {
    val offer by FamilyInvite.offered.collectAsState()
    val current = offer ?: return
    // A friend invite (circles, public app): its own dialog; it never touches the family server settings.
    if (current.forFriend) { FriendInviteConfirm(current) { FamilyInvite.offered.value = null }; return }
    val scope = rememberCoroutineScope()
    var busy by remember(current) { mutableStateOf(false) }
    var waiting by remember(current) { mutableStateOf(false) }   // kept, not reachable yet
    fun close() { FamilyInvite.offered.value = null }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (waiting) "Invite saved" else "Join the circle at ${current.host}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (waiting) {
                    Text("The family's home server can't be reached from here right now. BipPlay works meanwhile; " +
                        "it joins the circle by itself the first time this phone is on the home Wi-Fi (or Tailscale), " +
                        "within 7 days. Settings → Home server → Try now.", style = MaterialTheme.typography.bodyMedium)
                    return@Column
                }
                if (current.forKid) Text("This will be ${current.kidName}'s phone, with the kids rules.",
                    style = MaterialTheme.typography.bodyMedium)
                current.fingerprint?.let { fp ->
                    Text("Home (pinned certificate) · ${fp.take(16)}…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                Text("BipPlay will use this family's home server for sync, suggestions and the TV remote. " +
                    "Only join a circle you know.", style = MaterialTheme.typography.bodySmall)
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            }
        },
        confirmButton = {
            if (waiting) {
                Button(onClick = { close() }) { Text("OK") }
            } else {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val joined = withContext(Dispatchers.IO) { runCatching { FamilyInvite.join(current) }.getOrDefault(false) }
                        busy = false
                        // Joined: the "You're in" dialog shows. Refused: the "didn't work" dialog says why.
                        if (joined || FamilyInvite.problem.value != null) close() else waiting = true
                    }
                }) { Text("Join") }
            }
        },
        dismissButton = {
            if (!waiting) TextButton(enabled = !busy, onClick = { close() }) { Text("Cancel") }
        },
    )
}
