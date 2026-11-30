package app.bipplay.ui

import android.content.Intent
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
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Parents: "Invite someone to BipPlay". Picks who it is for (a profile, or someone new), asks the
 * home server for a link (7 days, one phone) and opens Android's share sheet (WhatsApp, SMS…).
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
    var link by remember { mutableStateOf<String?>(null) }

    fun share(url: String, forName: String) {
        val text = "Hi $forName! Here is BipPlay, our family's video app (no ads). Open this link on your phone " +
            "to install it: $url\nIt works for one phone, for 7 days."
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
                    Text("Send this link (WhatsApp, SMS…). It opens a page to install BipPlay; the phone joins the family " +
                        "by itself the first time it is on the home Wi-Fi.", style = MaterialTheme.typography.bodyMedium)
                    Text(done, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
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
                Button(onClick = { share(done, who?.name ?: name.trim()) }) { Text("Send again") }
            } else {
                Button(enabled = !busy && (who != null || name.isNotBlank()), onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val target = who
                        withContext(Dispatchers.IO) {
                            runCatching {
                                if (target != null) ServerClient.createInvite(target.id, null, parentPin)
                                else ServerClient.createInvite(null, FamilyProfile(
                                    id = "", name = name.trim(), kind = if (kid) "kid" else "adult",
                                    languages = Profiles.current.value.languages, age = if (kid) age else null,
                                ), parentPin)
                            }
                        }.onSuccess { url ->
                            link = url
                            Profiles.refresh()
                            share(url, target?.name ?: name.trim())
                        }.onFailure { error = it.friendly() }
                        busy = false
                    }
                }) { Text(if (busy) "Creating…" else "Create and send") }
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
            title = { Text("Welcome to the family${if (p.id != FamilyProfile.HOME.id) ", ${p.name}" else ""}!") },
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
