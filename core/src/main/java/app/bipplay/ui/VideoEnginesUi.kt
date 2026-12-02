package app.bipplay.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.bipplay.data.Engine
import app.bipplay.data.EngineStats
import app.bipplay.data.Resolver
import app.bipplay.data.Settings
import app.bipplay.data.Defaults
import app.bipplay.data.EngineWords
import app.bipplay.engine.EngineRules

/**
 * Settings → Video engines: each engine's health in plain words, on/off, which one to try first
 * (or Automatic), and Reset (forget what this device learned). Phone and TV.
 */
@Composable
fun VideoEnginesSection() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) } // redraws the words after a change
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "BipPlay finds videos with up to three independent engines. It learns which works best " +
                "on this device, tries that one first, and switches to the next if it fails or is slow. " +
                "An engine that keeps failing rests for a few minutes.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Engine.entries.forEach { engine -> EngineRow(engine, tick) { tick++ } }
        EngineRulesRows(tick) { tick++ }

        Text("Try first", style = MaterialTheme.typography.bodyLarge)
        var preferred by remember { mutableStateOf(Settings.preferredEngine) }
        val choices = listOf<Engine?>(null) + Engine.entries.filter { EngineStats.enabled(it) || it == preferred }
        choices.forEach { choice ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = preferred == choice, role = Role.RadioButton) {
                        preferred = choice
                        Settings.preferredEngine = choice
                        tick++
                    }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = preferred == choice, onClick = null)
                Text(
                    if (choice == null) "Automatic (recommended)" else choice.label,
                    Modifier.padding(start = 8.dp),
                )
            }
        }
        val order = remember(tick) { runCatching { Resolver.plan(null) }.getOrDefault(emptyList()) }
        if (order.isNotEmpty()) {
            Text(
                "Right now: " + order.joinToString(", then ") { it.label },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = {
            EngineStats.reset()
            tick++
            Toast.makeText(context, "Engine health reset: BipPlay learns again from now", Toast.LENGTH_SHORT).show()
        }) { Text("Reset") }
    }
}

@Composable
private fun EngineRow(engine: Engine, tick: Int, changed: () -> Unit) {
    val context = LocalContext.current
    var checked by remember { mutableStateOf(Settings.engineEnabled(engine)) }
    val subtitle = remember(tick, checked) {
        when {
            engine == Engine.SERVER && !Settings.serverConfigured -> "Set up the home server above to use it"
            !checked -> "Turned off"
            else -> listOfNotNull(EngineStats.summary(engine), EngineStats.householdSummary(engine)).joinToString("\n")
        }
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
                changed()
            }
        })
    }
}

/**
 * The BipPlay engine's ways in (its sub-routes, from the engine rules) and the rules' status in plain
 * words: "Engine rules: up to date (from 2 Dec 2026)". Public build: the once-a-day GitHub check switch.
 */
@Composable
private fun EngineRulesRows(tick: Int, changed: () -> Unit) {
    val lines = remember(tick) {
        val now = System.currentTimeMillis()
        val rules = EngineRules.current(now)
        val book = EngineStats.ways
        rules.ways.map { way ->
            val words = when {
                !way.enabled -> "turned off by the engine rules"
                way.id !in book.keys -> "not used yet"
                else -> EngineWords.health(book.snapshot(way.id), now).replaceFirstChar { it.lowercase() }
            }
            "· ${way.label}: $words"
        }
    }
    Column(Modifier.padding(start = 8.dp)) {
        Text("${Engine.BIPPLAY.label}, ways in (tried in this order):", style = MaterialTheme.typography.bodySmall)
        lines.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Text(remember(tick) { EngineRules.status() }, style = MaterialTheme.typography.bodyMedium)
    if (Defaults.RULES_FROM_GITHUB) {
        var online by remember { mutableStateOf(Settings.engineRulesOnline) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check for engine rules online")
                Text(
                    "Once a day, from GitHub, when no home server is set up. GitHub sees your IP address, " +
                        "like any download. Rules are signed data, never code.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = online, onCheckedChange = {
                online = it
                Settings.engineRulesOnline = it
                changed()
            })
        }
    }
}
