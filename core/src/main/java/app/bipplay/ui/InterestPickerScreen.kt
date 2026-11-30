package app.bipplay.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.bipplay.data.ContentLanguage
import app.bipplay.data.InterestCatalog
import app.bipplay.data.InterestStore

/**
 * "What do you like?" — three short steps: topics, then the details of each topic (and
 * anything typed), then content languages. Feeds the "For you" recommendations.
 */
@Composable
fun InterestPickerScreen(onDone: () -> Unit, tvMode: Boolean = false) {
    val saved = remember { InterestStore.state.value }
    var step by remember { mutableIntStateOf(0) }
    val topics = remember {
        saved.subtopics.mapNotNull { InterestCatalog.topicOf(it)?.id }.distinct().toMutableStateList()
    }
    val subtopics = remember { saved.subtopics.toMutableStateList() }
    val custom = remember { saved.custom.toMutableStateList() }
    val languages = remember {
        mutableStateListOf<ContentLanguage>().apply { addAll(saved.languages) }
    }
    var typed by remember { mutableStateOf("") }
    val picks = subtopics.size + custom.size

    fun addTyped() {
        val t = typed.trim()
        if (t.isNotEmpty() && t !in custom) custom += t
        typed = ""
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Step ${step + 1} of 3", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                if (!saved.onboarded) InterestStore.skip()
                onDone()
            }) { Text(if (saved.onboarded) "Cancel" else "Skip") }
        }
        LinearProgressIndicator(
            progress = { (step + 1) / 3f },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            when (step) {
                0 -> {
                    Text("What do you like?", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Pick the areas you enjoy. BipPlay builds your “For you” feed from them.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (tvMode) Text("Use the arrows to choose, OK to select. Then choose Next.", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(18.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        InterestCatalog.topics.forEach { t ->
                            val on = t.id in topics
                            FilterChip(
                                modifier = interestRemoteFocus(tvMode),
                                colors = activeChipColors(),
                                selected = on,
                                onClick = {
                                    if (on) {
                                        topics -= t.id
                                        subtopics.removeAll { id -> t.subtopics.any { it.id == id } }
                                    } else {
                                        topics += t.id
                                    }
                                },
                                label = { Text("${t.emoji}  ${t.label}", style = MaterialTheme.typography.titleSmall) },
                            )
                        }
                    }
                }
                1 -> {
                    Text("Tell us more", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Choose what you like inside each area, or type your own (a hobby, an artist, a game…).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    InterestCatalog.topics.filter { it.id in topics }.forEach { t ->
                        Spacer(Modifier.height(16.dp))
                        Text("${t.emoji}  ${t.label}", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            t.subtopics.forEach { st ->
                                val on = st.id in subtopics
                                FilterChip(
                                    modifier = interestRemoteFocus(tvMode),
                                    colors = activeChipColors(),
                                    selected = on,
                                    onClick = { if (on) subtopics -= st.id else subtopics += st.id },
                                    label = { Text(st.label) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("Something else?", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RemoteTextField(
                            value = typed,
                            onValueChange = { typed = it },
                            placeholder = { Text("e.g. 3D printing, Idir, chess") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { addTyped() }),
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { addTyped() }) { Icon(Icons.Default.Add, "Add interest") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        custom.forEach { c ->
                            InputChip(
                                modifier = interestRemoteFocus(tvMode),
                                selected = true,
                                onClick = { custom -= c },
                                label = { Text(c) },
                                trailingIcon = { Icon(Icons.Default.Close, "Remove $c") },
                            )
                        }
                    }
                }
                else -> {
                    Text("Which languages?", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Recommendations are searched in each language you choose.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(18.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ContentLanguage.entries.forEach { lang ->
                            val on = lang in languages
                            FilterChip(
                                modifier = interestRemoteFocus(tvMode),
                                colors = activeChipColors(),
                                selected = on,
                                onClick = { if (on) languages -= lang else languages += lang },
                                label = { Text(lang.label, style = MaterialTheme.typography.titleSmall) },
                            )
                        }
                    }
                }
            }
        }

        val canContinue = when (step) {
            0 -> topics.isNotEmpty()
            1 -> picks >= 3
            else -> languages.isNotEmpty()
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            if (step == 1 && picks < 3) {
                Text(
                    "Pick at least 3 (${picks}/3)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (step > 0) {
                    OutlinedButton(onClick = { step-- }, modifier = Modifier.weight(1f)) { Text("Back") }
                }
                Button(
                    enabled = canContinue,
                    onClick = {
                        if (step < 2) step++ else {
                            InterestStore.save(subtopics.toSet(), custom.toList(), languages.toSet())
                            onDone()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(if (step < 2) "Next" else "Show my videos") }
            }
            Spacer(Modifier.width(1.dp))
        }
    }
}

/** Keep remote focus distinct from the saved selection on a television. */
@Composable
private fun interestRemoteFocus(enabled: Boolean): Modifier {
    if (!enabled) return Modifier
    var focused by remember { mutableStateOf(false) }
    return Modifier.onFocusChanged { focused = it.isFocused }
        .border(3.dp, if (focused) Color.White else Color.Transparent, RoundedCornerShape(10.dp))
        .padding(4.dp)
}
