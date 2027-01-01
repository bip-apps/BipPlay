package app.bipplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.bipplay.data.JoinCircle
import app.bipplay.data.Pairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Join a circle" (a family's home server), for a phone that has BipPlay but no server yet (often the
 * app from GitHub): scan the QR code a family member's phone shows (an invite or "Connect another
 * device"), or type the server address and the code under it. The next step always asks
 * "Join the circle at <host>?" ([InviteConfirmDialog] / [PairingConfirmDialog]).
 */
@Composable
fun JoinCircleDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // A pasted link needs no address.
    val isLink = JoinCircle.kindOf(code) == JoinCircle.Kind.LINK
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Join a circle") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("A circle is a family's home server: your likes, history and suggestions follow you, " +
                    "and the family's TVs and phones work together.", style = MaterialTheme.typography.bodySmall)
                app.bipconnect.NearbyHomes(enabled = !busy)
                val scan = Pairing.scanner
                if (scan != null) {
                    Text("Ask someone in the family to show a QR code (Family → Invite someone, or Settings → " +
                        "Connect another device), then:", style = MaterialTheme.typography.bodyMedium)
                    Button(enabled = !busy, onClick = { onDismiss(); scan() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Scan QR code")
                    }
                    HorizontalDivider()
                }
                Text("Type a code", style = MaterialTheme.typography.labelLarge)
                Text("The server address and the code shown under the QR code (8 letters, or the longer invite " +
                    "code). At home without Tailscale, the home address works too, e.g. 192.168.1.20.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                RemoteTextField(
                    value = address, onValueChange = { address = it; error = null },
                    label = { Text(if (isLink) "Server address (not needed for a link)" else "Server address") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                RemoteTextField(
                    value = code, onValueChange = { code = it.take(600); error = null },
                    label = { Text("Code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && code.isNotBlank() && (isLink || address.isNotBlank()), onClick = {
                busy = true
                error = null
                scope.launch {
                    // A bare home address asks the server its name: off the main thread.
                    val r = withContext(Dispatchers.IO) { runCatching { JoinCircle.offerTyped(address, code) } }
                    busy = false
                    r.onSuccess { onDismiss() }.onFailure { error = it.friendly() }
                }
            }) { Text(if (busy) "Looking…" else "Next") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}
