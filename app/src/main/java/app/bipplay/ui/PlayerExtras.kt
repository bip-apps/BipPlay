package app.bipplay.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import app.bipplay.data.Settings
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.delay

fun speedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}×" else "${speed}×"

@Composable
private fun SpeedMenu(expanded: Boolean, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        Settings.speedChoices.forEach { s ->
            DropdownMenuItem(
                text = { Text(if (s == 1f) "Normal (1×)" else speedLabel(s)) },
                onClick = { PlayerConnection.setSpeed(s); onDismiss() },
            )
        }
    }
}

/** Playback speed chip for the video details row. */
@Composable
fun SpeedChip() {
    val speed by PlayerConnection.speed.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            colors = activeChipColors(),
            selected = speed != 1f,
            onClick = { open = true },
            label = { Text(if (speed == 1f) "Speed" else speedLabel(speed)) },
            leadingIcon = { Icon(Icons.Default.Speed, null) },
        )
        SpeedMenu(open) { open = false }
    }
}

/** Speed button for the fullscreen control bar. */
@Composable
fun SpeedButton(onInteract: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true; onInteract() }) {
            Icon(Icons.Default.Speed, contentDescription = "Playback speed", tint = Color.White)
        }
        SpeedMenu(open) { open = false; onInteract() }
    }
}

/** Sleep timer chip: shows the remaining minutes while it runs. */
@Composable
fun SleepTimerChip() {
    val timer by PlayerConnection.sleepTimer.collectAsState()
    var open by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timer) {
        while (timer != null) { now = System.currentTimeMillis(); delay(15_000) }
    }
    val label = when {
        timer == null -> "Sleep timer"
        timer!!.endOfVideo -> "Stops after this video"
        else -> "Sleep in ${((timer!!.endsAtMs - now) / 60_000L + 1).coerceAtLeast(1)} min"
    }
    Box {
        FilterChip(
            colors = activeChipColors(),
            selected = timer != null,
            onClick = { open = true },
            label = { Text(label) },
            leadingIcon = { Icon(Icons.Default.Timer, null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(15, 30, 45, 60, 90).forEach { m ->
                DropdownMenuItem(text = { Text("$m minutes") }, onClick = {
                    PlayerConnection.setSleepTimer(m); open = false
                })
            }
            DropdownMenuItem(text = { Text("End of this video") }, onClick = {
                PlayerConnection.setSleepTimer(0); open = false
            })
            if (timer != null) {
                DropdownMenuItem(text = { Text("Turn off") }, onClick = {
                    PlayerConnection.setSleepTimer(null); open = false
                })
            }
        }
    }
}
