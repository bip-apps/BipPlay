package app.bipplay.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bipplay.data.Pairing
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import app.bipplay.data.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Join the circle at <server>?" after scanning a QR code, opening a pairing link or typing a code. */
@Composable
fun PairingConfirmDialog() {
    val offer by Pairing.pending.collectAsState()
    val current = offer ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(current) { mutableStateOf(false) }
    var error by remember(current) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) Pairing.pending.value = null },
        title = { Text("Join the circle at ${current.host}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(current.host, fontWeight = FontWeight.SemiBold)
                // "Home Wi-Fi only" server: only its own certificate (from the QR code) will be trusted.
                current.fingerprint?.let { fp ->
                    Text("Home (pinned certificate) · ${fp.take(16)}…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    "BipPlay will use this server for sync, the backup engine, instant play and the TV remote. " +
                        "Only connect to your own server.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { Pairing.redeem(current) } }
                    busy = false
                    result.onSuccess {
                        Pairing.pending.value = null
                        // Say which profile this device is on now (the family's profiles come with the circle).
                        runCatching { Profiles.refresh() }
                        Toast.makeText(context, "You're in: profile ${Profiles.current.value.name}", Toast.LENGTH_LONG).show()
                        SyncManager.syncNow()
                    }.onFailure { error = it.friendly() }
                }
            }) { Text("Join") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { Pairing.pending.value = null }) { Text("Cancel") }
        },
    )
}

/** Shows a QR code (one-time, 10 minutes) that another phone scans to join this server. */
@Composable
fun ConnectAnotherDeviceDialog(onDismiss: () -> Unit) {
    val pinSet by Profiles.parentPinSet.collectAsState()
    var pair by remember { mutableStateOf<ServerClient.PairCode?>(null) }
    val code = pair?.code
    var error by remember { mutableStateOf<String?>(null) }
    var askPin by remember { mutableStateOf(pinSet) }

    if (askPin) {
        PinDialog(
            title = "Parent PIN",
            onDismiss = onDismiss,
            check = { pin ->
                try {
                    pair = ServerClient.pairCode(pin)
                    true
                } catch (e: ServerClient.ServerException) {
                    if (e.message?.contains("PIN", ignoreCase = true) == true) false else throw e
                }
            },
            onSuccess = { askPin = false },
        )
        return
    }
    LaunchedEffect(Unit) {
        if (pair == null) {
            withContext(Dispatchers.IO) { runCatching { ServerClient.pairCode(null) } }
                .onSuccess { pair = it }
                .onFailure { error = it.friendly() }
        }
    }
    var secondsLeft by remember { mutableIntStateOf(600) }
    LaunchedEffect(code) {
        if (code == null) return@LaunchedEffect
        secondsLeft = 600
        while (secondsLeft > 0) { delay(1000); secondsLeft-- }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect another device") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val c = code
                when {
                    error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                    c == null -> CircularProgressIndicator()
                    secondsLeft == 0 -> Text("This code expired. Close and open again for a new one.")
                    else -> {
                        val qr = remember(c) { Pairing.qr(Pairing.link(c)) }
                        Box(Modifier.background(Color.White).padding(8.dp)) {
                            Image(qr, contentDescription = "Pairing QR code", modifier = Modifier.size(240.dp))
                        }
                        Text(
                            "On the other phone: open the camera and point it at this code " +
                                "(or BipPlay → Settings → Scan QR code).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val home = pair?.homeAddress
                        Text(
                            if (home != null) "TV on the home Wi-Fi (no Tailscale needed): in Settings → Home server, " +
                                "type $home as the address and this code as the token:"
                            else "TV or no camera: in Settings → Home server, type the server address and this code as the token:",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(Pairing.pretty(c), fontSize = 26.sp, fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold)
                        Text("Works once · ${secondsLeft / 60}:${"%02d".format(secondsLeft % 60)} left",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
