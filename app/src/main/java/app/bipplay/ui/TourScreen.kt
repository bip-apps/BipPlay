package app.bipplay.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bipplay.R
import kotlinx.coroutines.launch

private data class TourPage(val icon: ImageVector, val tint: Color, val title: String, val text: String)

/** The texts use the app's own name (string resource), so the public build says its own name. */
@Composable
private fun tourPages(): List<TourPage> {
    val app = stringResource(R.string.app_name)
    val colors = MaterialTheme.colorScheme
    return listOf(
        TourPage(Icons.Default.PlayCircle, colors.primary, "Videos without ads",
            "Watch, search and follow channels with no ads. $app works on its own: no account and no server needed."),
        TourPage(Icons.Default.ChildCare, colors.tertiary, "Kids mode, safe by design",
            "Each kid gets a profile with only the channels a parent allows, a daily limit and a bedtime. " +
                "Want something new? The kid taps Ask a parent, and a parent decides."),
        TourPage(Icons.Default.Cast, colors.secondary, "Home server, if you want one",
            "A family home server is optional. To join a family circle, scan its invite QR code: " +
                "Settings > Home server > Join a circle. Then send videos to the TV with Watch on."),
    )
}

/**
 * The phone's first-use tour: full screen, Skip, swipe or Next, dots for where you are, Done on the
 * last page. Shown once ([app.bipplay.data.FirstRun]); Settings can show it again.
 */
@Composable
fun TourScreen(onDone: () -> Unit, onChoose: ((TourChoice) -> Unit)? = null) {
    val pages = tourPages()
    // After the three pages: "How will you use it?" (owner, 2026-12-04: an easy first start that leads somewhere).
    val count = pages.size + if (onChoose != null) 1 else 0
    val pager = rememberPagerState { count }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == count - 1
    val colors = MaterialTheme.colorScheme
    BackHandler { if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } else onDone() }
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!last) TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Skip", style = MaterialTheme.typography.titleMedium)
            }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { i ->
            if (i >= pages.size && onChoose != null) {
                ChoosePage(onChoose)
                return@HorizontalPager
            }
            val p = pages[i]
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
                Box(Modifier.size(120.dp).clip(CircleShape).background(p.tint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center) {
                    Icon(p.icon, contentDescription = null, tint = p.tint, modifier = Modifier.size(60.dp))
                }
                Text(p.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                    color = colors.onBackground, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
                Text(p.text, style = MaterialTheme.typography.bodyLarge, fontSize = 20.sp, lineHeight = 28.sp,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
        Row(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 20.dp)
            .clearAndSetSemantics { contentDescription = "Page ${pager.currentPage + 1} of $count" },
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(count) { i ->
                val on = i == pager.currentPage
                Box(Modifier.size(if (on) 12.dp else 8.dp).clip(CircleShape)
                    .background(if (on) colors.primary else colors.outline))
            }
        }
        if (last && onChoose != null) TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text("Not now, just look around", style = MaterialTheme.typography.titleMedium)
        } else Button(onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(if (last) "Done" else "Next", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** What the person picked on the last page of the tour. */
enum class TourChoice { JUST_ME, JOIN_FAMILY, KIDS, SETUP_HOME }

/** "How will you use it?": three big, plain choices, each one going straight to the right place. */
@Composable
private fun ChoosePage(onChoose: (TourChoice) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        Text("How will you use it?", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            color = colors.onBackground, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        Text("Pick one. You can change everything later in Settings.", style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        ChoiceCard("🙂", "Just me", "Pick a few things you like: your feed starts from there.") { onChoose(TourChoice.JUST_ME) }
        ChoiceCard("👨‍👩‍👧", "Join my family", "Scan the invite QR code from your family's home server.") { onChoose(TourChoice.JOIN_FAMILY) }
        ChoiceCard("🏠", "Set up a new home", "Check your own Linux computer using its secure setup code.") { onChoose(TourChoice.SETUP_HOME) }
        ChoiceCard("🧒", "For my kids", "Make a profile for each kid, with the channels you allow and a bedtime.") { onChoose(TourChoice.KIDS) }
    }
}

@Composable
private fun ChoiceCard(emoji: String, title: String, text: String, onClick: () -> Unit) {
    androidx.compose.material3.Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center) { Text(emoji, fontSize = 28.sp) }
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
