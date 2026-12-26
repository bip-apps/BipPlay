package app.bipplay.ui

import app.bipplay.data.ParentPolicy as P
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings as SettingsGear
import kotlinx.coroutines.delay
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bipplay.data.FamilyProfile
import app.bipplay.data.KidsCatalog
import app.bipplay.data.Profiles
import app.bipplay.data.ResultItem
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import app.bipplay.data.SubscriptionStore
import app.bipplay.data.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Profile pictures to choose from (one emoji each). */
private val ProfileEmojis = listOf(
    "🦊", "🐼", "🦁", "🐯", "🐨", "🐸", "🦄", "🐬", "🦖", "🐙", "🦋", "🐝",
    "🚀", "⚽", "🎨", "🎸", "🎮", "📚", "🌈", "⭐", "🍕", "🌻", "👑", "🤖",
)

private val ProfileColors = listOf("#4EE9FA", "#AB8BFF", "#93E6C0", "#FFB86B", "#FF6B9A", "#6BA8FF")

private fun parseColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFF4EE9FA))

/** A coloured circle with the profile's initial. */
@Composable
fun ProfileAvatar(profile: FamilyProfile, size: Dp = 48.dp, highlighted: Boolean = false) {
    Box(
        Modifier.size(size).clip(CircleShape).background(parseColor(profile.color))
            .border(if (highlighted) 4.dp else 0.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (!profile.avatar.isNullOrBlank() && !profile.isGuest) {
            Text(profile.avatar, fontSize = (size.value * 0.52f).sp)
        } else if (profile.isGuest) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.Person, contentDescription = null,
                tint = Color(0xFF071526), modifier = Modifier.size(size * 0.55f))
        } else {
            Text(profile.initial, color = Color(0xFF071526), fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.45f).sp)
        }
    }
}

/**
 * PIN entry with big digit buttons: works with a TV remote (arrows + OK) and with touch.
 * [check] runs off the main thread and returns true if the PIN is right.
 */
@Composable
fun PinDialog(title: String, onDismiss: () -> Unit, check: suspend (String) -> Boolean, onSuccess: (String) -> Unit,
              /** One plain line: why it's asked ("Changing Sam's bedtime needs a parent"). */
              reason: String? = null,
              /** On a parent's phone: "Use fingerprint" instead of typing (null: not offered). */
              onFingerprint: (() -> Unit)? = null) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(app.bipplay.data.ParentAccess.rateLimit.message()) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit() {
        if (pin.length < 4 || busy) return
        // 5 wrong tries: a minute's wait, growing (the home server slows down wrong PINs too).
        app.bipplay.data.ParentAccess.rateLimit.message()?.let { error = it; pin = ""; return }
        val submitted = pin
        busy = true
        scope.launch {
            val ok = try { withContext(Dispatchers.IO) { check(submitted) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) {
                error = if (e is app.bipplay.data.OfflineProfileAccess.Unavailable)
                    e.message else e.friendly()
                null
            }
            busy = false
            when (ok) {
                true -> { app.bipplay.data.ParentAccess.rateLimit.succeeded(); onSuccess(submitted) }
                false -> {
                    app.bipplay.data.ParentAccess.wrongPin()
                    error = app.bipplay.data.ParentAccess.rateLimit.message() ?: "Wrong PIN"; pin = ""
                }
                null -> Unit
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp)) }
                Text(if (pin.isEmpty()) "Enter PIN" else "•".repeat(pin.length), fontSize = 28.sp,
                    modifier = Modifier.padding(bottom = 8.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "OK"))
                    .forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(4.dp)) {
                            row.forEach { key ->
                                PinKey(key) {
                                    if (busy) return@PinKey
                                    error = null
                                    when (key) {
                                        "⌫" -> pin = pin.dropLast(1)
                                        "OK" -> submit()
                                        else -> if (pin.length < 8) pin += key
                                    }
                                }
                            }
                        }
                    }
            }
        },
        confirmButton = { onFingerprint?.let { TextButton(onClick = it) { Text("Use fingerprint") } } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PinKey(label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.size(64.dp).clip(RoundedCornerShape(14.dp))
            .background(if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 22.sp, color = if (focused) Color(0xFF071526) else MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * "Who's watching?": the page BipPlay opens on. Everyone's profile, a Guest (fresh and nothing
 * kept), Add profile and Settings. A profile with a PIN asks for it; leaving a kid profile needs
 * a parent PIN (Guest too, so a kid can't step out of their rules).
 */
@Composable
fun WhoIsWatching(
    onDone: () -> Unit,
    onCancel: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    onAddProfile: (() -> Unit)? = null,
    /** Phone: the "Open BipPlay on this page" switch. */
    showStartToggle: Boolean = false,
) {
    val profiles by Profiles.all.collectAsState()
    val current by Profiles.current.collectAsState()
    var askAtStart by remember { mutableStateOf(Settings.askProfileAtStart) }
    LaunchedEffect(Unit) { Profiles.refresh() }
    val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    val greeting = when (hour) {
        in 5..11 -> "Good morning ☀️"
        in 12..17 -> "Good afternoon 🌤️"
        in 18..21 -> "Good evening 🌆"
        else -> "Good night 🌙"
    }
    // On a TV with kids in the family, a grown-up's profile needs the parent PIN (owner, 2026-11-30:
    // kids picked Dad's profile on the TV, where no kids rules apply). Phones are personal: unchanged.
    val context = androidx.compose.ui.platform.LocalContext.current
    val onTv = remember { context.getSystemService(android.app.UiModeManager::class.java)?.currentModeType ==
        android.content.res.Configuration.UI_MODE_TYPE_TELEVISION }
    val parentPin by Profiles.parentPinSet.collectAsState()
    val away by ServerClient.away.collectAsState()
    val everyoneNow by Profiles.all.collectAsState()
    fun guarded(p: FamilyProfile) = onTv && Settings.tvGuardGrownUps && parentPin && !p.isKid &&
        everyoneNow.any { it.isKid }
    fun pick(p: FamilyProfile) {
        val leavingKid = current.isKid && p.id != current.id
        when {
            leavingKid || guarded(p) -> app.bipplay.data.ParentAccess.askProfile(
                p.id, if (leavingKid) "Leaving ${current.name}'s profile needs a parent"
                else "Grown-ups' and Guest profiles on this TV need a parent", parentOnly = true) {
                Profiles.switchTo(p); onDone()
            }
            p.hasPin -> app.bipplay.data.ParentAccess.askProfile(
                p.id, "Opening ${p.name}'s profile needs its PIN") {
                Profiles.switchTo(p); onDone()
            }
            else -> { Profiles.switchTo(p); onDone() }
        }
    }

    val ambientAccent = parseColor(current.color)
    val ambient = remember(current.id) { Animatable(0f) }
    LaunchedEffect(ambient) { ambient.animateTo(1f, tween(1700, easing = FastOutSlowInEasing)) }
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF101A35), Color(0xFF11172E), Color(0xFF080E1C))))
            .drawBehind {
                val pulse = ambient.value
                drawRect(Brush.radialGradient(
                    listOf(ambientAccent.copy(alpha = .12f + .08f * pulse), Color.Transparent),
                    center = Offset(size.width * (.25f + .25f * pulse), size.height * .20f),
                    radius = size.minDimension.coerceAtLeast(1f) * .90f))
            }
            // The page covers the app: taps on empty space must not reach what is behind it.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = if (onTv) 40.dp else 16.dp, vertical = if (onTv) 32.dp else 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = if (onTv) Arrangement.Center else Arrangement.Top,
        ) {
            Text("BipPlay", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold,
                color = BipColors.Cyan, letterSpacing = 1.8.sp)
            Spacer(Modifier.height(if (onTv) 14.dp else 12.dp))
            Text(greeting, style = MaterialTheme.typography.titleMedium,
                color = Color(0xFFBCC8E2), textAlign = TextAlign.Center)
            Spacer(Modifier.height(3.dp))
            Text("Who's watching?", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.ExtraBold,
                color = Color.White, textAlign = TextAlign.Center)
            if (!current.isKid) UpdateBanner(Modifier.padding(top = 12.dp))
            Spacer(Modifier.height(if (onTv) 24.dp else 22.dp))
            // Real tiles, not small avatar buttons. Keep the full touch/focus target on every device.
            BoxWithConstraints(Modifier.widthIn(max = if (onTv) 1240.dp else 840.dp).fillMaxWidth(),
                contentAlignment = Alignment.Center) {
                val spec = ProfileTileLayout.calculate(maxWidth.value, onTv, LocalDensity.current.fontScale)
                val gap = spec.gap.dp
                val realProfiles = profiles.filter { !it.isGuest }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(gap),
                    maxItemsInEachRow = spec.columns,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    realProfiles.forEachIndexed { index, p ->
                        key(p.id) {
                            val subtitle = when {
                                p.isKid -> (if (p.stars > 0) "⭐ ${p.stars} · " else "") + "Kids" + (p.age?.let { " · $it" } ?: "")
                                p.hasPin -> "🔒 PIN"
                                else -> null
                            }
                            ProfileTile(p, p.name, subtitle, p.id == current.id, index,
                                spec.width.dp, onTv, onClick = { pick(p) })
                        }
                    }
                    ProfileTile(FamilyProfile.GUEST, "Guest", "Private", current.isGuest, realProfiles.size,
                        spec.width.dp, onTv, onClick = { pick(FamilyProfile.GUEST) })
                    if (onAddProfile != null && !current.isKid && Settings.serverConfigured) {
                        ProfileTile(null, "Add profile", null, false, realProfiles.size + 1,
                            spec.width.dp, onTv, onClick = onAddProfile)
                    }
                }
            }
            if (Settings.serverConfigured && away) {
                Text("Home server unavailable · use profiles already verified on this device",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 12.dp))
            }
            if (!Settings.serverConfigured) {
                Spacer(Modifier.height(24.dp))
                Text("Standalone mode · search and watch without a home server. Connect one for family sharing and sync.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                // Phones: a family member can bring this phone into the circle with one scan or a code.
                if (!onTv && app.bipplay.data.FamilyInvite.pending.collectAsState().value == null) {
                    var joining by remember { mutableStateOf(false) }
                    if (joining) JoinCircleDialog(onDismiss = { joining = false })
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { joining = true }) { Text("Join a circle") }
                }
            }
            Spacer(Modifier.height(if (onTv) 24.dp else 18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                // Settings can change rules, so a kid profile doesn't get the button here.
                if (onSettings != null && !current.isKid) {
                    OutlinedButton(onClick = onSettings) {
                        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.SettingsGear, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Settings")
                    }
                }
                onCancel?.let { OutlinedButton(onClick = it) { Text("Cancel") } }
            }
            if (showStartToggle) {
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ask who’s watching at startup", modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    androidx.compose.material3.Switch(checked = askAtStart, onCheckedChange = {
                        askAtStart = it
                        Settings.askProfileAtStart = it
                    })
                }
            }
        }
    }

}

/** A large, animated, profile-colored tile with one accessible touch/remote target. */
@Composable
private fun ProfileTile(
    profile: FamilyProfile?,
    name: String,
    subtitle: String?,
    isCurrent: Boolean,
    order: Int,
    width: Dp,
    onTv: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when { pressed -> .975f; focused && onTv -> 1.035f; else -> 1f },
        animationSpec = tween(180, easing = FastOutSlowInEasing), label = "profileFocus",
    )
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        // One quiet entrance; no perpetual movement or delayed access to the tile.
        entrance.animateTo(1f, tween(320, delayMillis = (order.coerceAtMost(6) * 38), easing = FastOutSlowInEasing))
    }
    val accent = if (profile == null) BipColors.Violet else parseColor(profile.color)
    val shape = RoundedCornerShape(if (onTv) 25.dp else 24.dp)
    val artSize = (width.value * .55f).coerceIn(62f, if (onTv) 110f else 100f).dp
    val minHeight = (width.value * 1.10f).coerceAtLeast(if (onTv) 224f else 198f).dp
    val top = lerp(Color(0xFF17253B), accent, if (isCurrent || focused) .29f else .16f)
    val bottom = lerp(Color(0xFF101A2B), accent, .055f)
    val line = when { focused -> BipColors.RemoteFocus; isCurrent -> accent; else -> accent.copy(alpha = .36f) }
    Box(
        Modifier.width(width).heightIn(min = minHeight)
            .graphicsLayer {
                scaleX = scale; scaleY = scale
                alpha = .65f + entrance.value * .35f
                translationY = (1f - entrance.value) * 10.dp.toPx()
            }
            .clip(shape)
            .background(Brush.verticalGradient(listOf(top, bottom)))
            .border(if (focused || isCurrent) 3.dp else 1.dp, line, shape)
            .onFocusChanged { focused = it.isFocused }
            .semantics { selected = isCurrent }
            .clickable(interactionSource = interaction, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val artShape = RoundedCornerShape(if (onTv) 26.dp else 22.dp)
            Box(
                Modifier.size(artSize).graphicsLayer {
                    if (profile?.isKid == true) {
                        val lift = kotlin.math.sin(entrance.value * Math.PI).toFloat()
                        translationY = -5.dp.toPx() * lift
                        rotationZ = 4f * lift
                    }
                }.clip(artShape)
                    .background(if (profile == null)
                        Brush.verticalGradient(listOf(lerp(top, accent, .24f), bottom))
                    else Brush.linearGradient(listOf(lerp(accent, Color.White, .25f), accent)))
                    .border(if (profile == null) 2.dp else 1.dp, Color.White.copy(alpha = .42f), artShape),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    profile == null -> Text("+", fontSize = (artSize.value * .55f).sp,
                        fontWeight = FontWeight.Medium, color = accent)
                    profile.isGuest -> androidx.compose.material3.Icon(
                        androidx.compose.material.icons.Icons.Default.Person, contentDescription = null,
                        tint = Color(0xFF071526), modifier = Modifier.size(artSize * .55f))
                    !profile.avatar.isNullOrBlank() -> Text(profile.avatar, fontSize = (artSize.value * .50f).sp)
                    else -> Text(profile.initial, fontWeight = FontWeight.ExtraBold,
                        fontSize = (artSize.value * .45f).sp, color = Color(0xFF071526))
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(name, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 2,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFD5E2F8), maxLines = 2, textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis)
            }
            if (isCurrent) {
                Spacer(Modifier.height(5.dp))
                Text("✓ Last here", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                    color = Color(0xFF071526), textAlign = TextAlign.Center,
                    modifier = Modifier.background(accent, RoundedCornerShape(20.dp)).padding(horizontal = 9.dp, vertical = 4.dp))
            }
        }
    }
}

/**
 * A short "Welcome, <name>!" after someone picks their profile: their avatar, their name and a
 * greeting for the time of day (kids: a playful line, in French for a French-only profile).
 * Goes away by itself after a moment, or with a tap. Put it on top of the whole app.
 */
@Composable
fun WelcomeOverlay() {
    val who by Profiles.welcome.collectAsState()
    var shown by remember { mutableStateOf<FamilyProfile?>(null) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(who) {
        val p = who ?: return@LaunchedEffect
        shown = p
        visible = true
        delay(2600)
        visible = false
        delay(400)
        Profiles.welcome.value = null
    }
    val p = shown ?: return
    val (title, line) = remember(p) { welcomeText(p) }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(300)) + scaleIn(tween(400), initialScale = 0.85f),
        exit = fadeOut(tween(350)),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color(0xEB070C18))
                .pointerInput(Unit) { detectTapGestures { visible = false } },
            contentAlignment = Alignment.Center,
        ) {
            Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ProfileAvatar(p, 128.dp, highlighted = true)
                Spacer(Modifier.height(24.dp))
                Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                    color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Text(line, style = MaterialTheme.typography.titleMedium, color = Color(0xFFB8C4D9),
                    textAlign = TextAlign.Center)
            }
        }
    }
}

private fun welcomeText(p: FamilyProfile): Pair<String, String> {
    val name = p.name.trim()
    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    val french = p.languages.isNotEmpty() && p.languages.all { it.equals("FR", ignoreCase = true) }
    if (p.isGuest) return "Welcome! 👋" to "Guest mode · nothing you watch is saved"
    if (p.isKid) {
        val topic = p.topics.randomOrNull()?.let { KidsCatalog.topicLabel(it, french).lowercase() }
        return if (french) {
            (if (name.isEmpty()) "Salut ! 👋" else "Salut $name ! 👋") to when {
                hour >= 19 -> "Un petit moment avant de dormir ? 🌙"
                topic != null -> "Prêt pour un peu de $topic ? 🚀"
                else -> "C'est parti pour découvrir des choses ! 🚀"
            }
        } else {
            (if (name.isEmpty()) "Hi there! 👋" else "Hi $name! 👋") to when {
                hour >= 19 -> "Something fun before bed? 🌙"
                topic != null -> "Ready for some $topic? 🚀"
                else -> "Let's discover something fun! 🚀"
            }
        }
    }
    val greeting = when (hour) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
    // The original "home" profile is often renamed (it is someone's): greet by name unless it is still "Home".
    val title = if (name.isEmpty() || name.equals("Home", ignoreCase = true)) "Welcome back!" else "Welcome back, $name"
    return title to "$greeting · For you is ready"
}

/** Full-screen stop for kids (bedtime / time used up). A parent can unlock with the PIN. */
@Composable
fun KidLockScreen(reason: String) {
    val profiles by Profiles.all.collectAsState()
    Column(
        Modifier.fillMaxSize().background(Color(0xFF070C18)).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (Bip.enabled) {
            // Bip says goodbye (a yawn at bedtime, a wave when today's time is used up).
            LaunchedEffect(reason) { Bip.timeUp(bedtime = reason.contains("Bedtime", ignoreCase = true)) }
            BipCompanion(size = 150)
        } else Text("🌙", fontSize = 72.sp)
        Spacer(Modifier.height(16.dp))
        Text(reason, style = MaterialTheme.typography.headlineSmall, color = Color.White, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        OutlinedButton(onClick = {
            app.bipplay.data.ParentAccess.askProfile("home", "Unlocking BipPlay now needs a parent",
                parentOnly = true) {
                Profiles.kidLock.value = null
                profiles.firstOrNull { it.id == "home" }?.let(Profiles::switchTo)
            }
        }) { Text("Parent") }
    }
    // The kid's lock covers the app: the PIN pad shows here, above it.
    ParentGateHost()
}


// ------------------------------------------------------------------ Settings → Family

/** Family profiles and Kids mode settings (parents). */
@Composable
fun FamilyScreen() {
    val profiles by Profiles.all.collectAsState()
    val pinSet by Profiles.parentPinSet.collectAsState()
    var parentPin by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<FamilyProfile?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { Profiles.refresh() }

    if (!Settings.serverConfigured) {
        // Not a dead end (owner, 2026-12-04): say why, and offer the one step that fixes it.
        var join by remember { mutableStateOf(false) }
        if (join) JoinCircleDialog(onDismiss = { join = false })
        FriendlyState("🏠", "Kids profiles need the family's home server",
            "That's where each kid's channels, daily time and bedtime are kept, so every phone and TV follows " +
                "the same rules. Join it with the invite QR code from the person who set it up.") {
            androidx.compose.material3.Button(onClick = { join = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Join my family's server")
            }
        }
        return
    }
    var declined by remember { mutableStateOf(false) }
    if (parentPin == null) {
        // Smart PIN: once per trusted session (none on a parent's phone that just confirmed).
        LaunchedEffect(declined) {
            if (!declined) app.bipplay.data.ParentAccess.ask(P.Risk.MEDIUM, "Family profiles and kids rules need a parent",
                onCancel = { declined = true }) { parentPin = it }
        }
        if (declined) Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Family profiles and kids rules need a parent.")
            OutlinedButton(onClick = { declined = false }) { Text("Enter the parent PIN") }
        }
        return
    }
    editing?.let { p ->
        ProfileEditor(p, parentPin, onClose = { saved ->
            editing = null
            if (saved != null) message = "Saved ${saved.name}."
        })
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Family", style = MaterialTheme.typography.headlineSmall)
        Text("Each person has their own likes, history, interests and recommendations. " +
            "Kids can search and watch what's fine for them; anything doubtful waits for your OK " +
            "(Ask a parent). Channels you add always play. Daily limit and bedtime are set here.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!pinSet) Text("Tip: give your own profile a PIN so kids can't change these settings.",
            color = MaterialTheme.colorScheme.primary)
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        profiles.forEach { p ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable { editing = p }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(p, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium)
                    Text(buildString {
                        append(if (p.isKid) "Kid" else "Adult")
                        if (p.hasPin) append(" · PIN")
                        if (p.isKid) {
                            p.age?.let { append(" · age $it") }
                            append(" · ${p.allowedChannels.size} channels")
                            KidsCatalog.picks(p).size.takeIf { it > 0 }?.let { append(" + $it picks") }
                            if (p.dailyMinutes > 0) append(" · ${p.dailyMinutes} min/day")
                            if (p.bedtimeFrom != null) append(" · bedtime ${p.bedtimeFrom}")
                        }
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Edit", color = MaterialTheme.colorScheme.primary)
            }
        }
        Button(onClick = { editing = FamilyProfile(id = "", name = "", kind = "kid", color = ProfileColors[profiles.size % ProfileColors.size]) }) {
            Text("Add a profile")
        }
        var inviting by remember { mutableStateOf(false) }
        var invitePin by remember { mutableStateOf<String?>(null) }
        OutlinedButton(onClick = {
            // Inviting someone in is always confirmed (HIGH).
            app.bipplay.data.ParentAccess.ask(P.Risk.HIGH, "Inviting someone into the family needs a parent") {
                invitePin = it; inviting = true
            }
        }) { Text("Invite someone to BipPlay") }
        Text("A link to install BipPlay on their phone (WhatsApp, SMS…). It works at once, anywhere; it joins " +
            "the family by itself the first time it's on the home Wi-Fi.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (inviting) InviteDialog(invitePin ?: parentPin) { inviting = false }
        // Others (owner, 2026-11-30): the app with no link to this home; they can set up their own server.
        ShareWithFriendButton()
        // Circles (public app only): friends, listed apart from the family, with Remove.
        FriendsSection(parentPin)
    }
}

/** "Share BipPlay with a friend": a link to the public download page (no invite, no access to this home). */
@Composable
fun ShareWithFriendButton() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    OutlinedButton(onClick = {
        scope.launch {
            val url = withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { ServerClient.friendsPage() }.getOrNull()?.also { Settings.friendsPage = it }
            } ?: Settings.friendsPage.takeIf { it.isNotBlank() }
            if (url == null) {
                android.widget.Toast.makeText(context, "Needs the home server once (home Wi-Fi), then it works anywhere.",
                    android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            context.startActivity(android.content.Intent.createChooser(
                android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT,
                    "BipPlay: videos with no ads, a safe kids mode and offline copies, for Android phones and Fire TV. " +
                        "Free, no account, no tracking: $url"),
                "Share BipPlay"))
        }
    }) { Text("Share BipPlay with a friend") }
    Text("For people outside the family: the app on its own, with no access to this home. They can set up " +
        "their own server later for the extras.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ProfileEditor(original: FamilyProfile, parentPin: String?, onClose: (FamilyProfile?) -> Unit) {
    var p by remember { mutableStateOf(original) }
    var newPin by remember { mutableStateOf("") }
    var confirmRemovePin by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isHome = original.id == "home"

    /** [pinChange]: null keeps the PIN, "" removes it, digits set a new one. */
    fun saveWith(pin: String?, pinChange: String? = newPin.ifEmpty { null }, lastParentPin: Boolean = false) {
        busy = true
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val saved = ServerClient.saveFamilyProfile(p, pin, pinChange)
                    // A PIN changed or removed: the one this phone keeps for "parent's phone" may no longer work.
                    if (pinChange != null) app.bipplay.data.ParentAccess.recheckStored(lastParentPin)
                    saved
                }
            }.onSuccess { saved ->
                Profiles.refresh()
                onClose(saved)
            }.onFailure { error = it.friendly() }
            busy = false
        }
    }

    fun save() {
        if (p.name.isBlank()) { error = "Please enter a name"; return }
        if (newPin.isNotEmpty() && (newPin.length !in 4..8 || !newPin.all(Char::isDigit))) { error = "PIN: 4 to 8 digits"; return }
        val name = original.name.ifBlank { p.name }
        // HIGH changes are always confirmed; the rest was confirmed when the family page opened.
        if (P.profileChange(original, p, newPin.isNotEmpty()) == P.Risk.HIGH) {
            val why = when {
                newPin.isNotEmpty() -> "Changing a PIN needs a parent"
                original.isKid && !p.isKid -> "Turning off kids mode for $name needs a parent"
                else -> "Removing $name's limits needs a parent"
            }
            app.bipplay.data.ParentAccess.ask(P.Risk.HIGH, why) { saveWith(it) }
        } else saveWith(parentPin)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(p, 56.dp)
            Spacer(Modifier.width(12.dp))
            Text(if (original.id.isEmpty()) "New profile" else "Edit ${original.name}", style = MaterialTheme.typography.headlineSmall)
        }
        RemoteTextField(value = p.name, onValueChange = { p = p.copy(name = it.take(40)) }, label = { Text("Name") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        if (!isHome) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !p.isKid, onClick = { p = p.copy(kind = "adult") }, label = { Text("Adult") }, colors = activeChipColors())
            FilterChip(selected = p.isKid, onClick = { p = p.copy(kind = "kid") }, label = { Text("Kid") }, colors = activeChipColors())
        }
        Text(if (p.isKid) "Kids’ app theme" else "Profile colour", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ProfileColors.forEach { c ->
                Box(Modifier.size(38.dp).clip(CircleShape).background(parseColor(c))
                    .border(if (p.color == c) 3.dp else 0.dp, Color.White, CircleShape)
                    .clickable { p = p.copy(color = c) }, contentAlignment = Alignment.Center) {
                    if (p.color == c) Text("✓", color = Color(0xFF04222A), fontWeight = FontWeight.Bold)
                }
            }
        }
        if (p.isKid) {
            val preview = BipColors.scheme(false, p.color)
            Surface(color = preview.surfaceContainer, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(BipColors.kidThemeName(p.color), color = preview.onSurface, fontWeight = FontWeight.Bold)
                        Text("Applies on phone and TV", color = preview.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Box(Modifier.clip(MaterialTheme.shapes.small).background(preview.primary).padding(10.dp)) {
                        Text("✓ Selected", color = preview.onPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Text("Picture", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The initial on the colour, or one emoji (kids love choosing theirs).
            Box(Modifier.size(44.dp).clip(CircleShape).background(parseColor(p.color))
                .border(if (p.avatar == null) 3.dp else 0.dp, Color.White, CircleShape)
                .clickable { p = p.copy(avatar = null) }, contentAlignment = Alignment.Center) {
                Text(p.initial, color = Color(0xFF071526), fontWeight = FontWeight.Bold)
            }
            ProfileEmojis.forEach { e ->
                Box(Modifier.size(44.dp).clip(CircleShape).background(parseColor(p.color).copy(alpha = 0.35f))
                    .border(if (p.avatar == e) 3.dp else 0.dp, Color.White, CircleShape)
                    .clickable { p = p.copy(avatar = e) }, contentAlignment = Alignment.Center) {
                    Text(e, fontSize = 22.sp)
                }
            }
        }
        Text("Languages of the videos", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("EN" to "English", "FR" to "Français", "AR" to "العربية", "KAB" to "Taqbaylit").forEach { (code, label) ->
                val on = code in p.languages
                FilterChip(selected = on, colors = activeChipColors(), label = { Text(label) }, onClick = {
                    p = p.copy(languages = if (on) p.languages - code else p.languages + code)
                })
            }
        }
        RemoteTextField(
            value = newPin, onValueChange = { newPin = it.filter(Char::isDigit).take(8) },
            label = { Text(if (original.hasPin) "New PIN (leave empty to keep)" else "PIN (optional, 4–8 digits)") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        if (original.hasPin && newPin.isEmpty()) TextButton(onClick = { confirmRemovePin = true }) {
            Text("Remove ${original.name}'s PIN", color = MaterialTheme.colorScheme.error)
        }
        if (p.isKid) KidRulesEditor(p) { p = it }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = ::save, enabled = !busy) { Text(if (busy) "Saving…" else "Save") }
            OutlinedButton(onClick = { onClose(null) }) { Text("Cancel") }
            if (!isHome && original.id.isNotEmpty()) TextButton(onClick = { confirmDelete = true }) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirmRemovePin) {
        val everyone by Profiles.all.collectAsState()
        val lastParentPin = !original.isKid && everyone.none { it.id != original.id && !it.isKid && !it.isGuest && it.hasPin }
        val kids = everyone.any { it.isKid }
        AlertDialog(
            onDismissRequest = { confirmRemovePin = false },
            title = { Text("Remove ${original.name}'s PIN?") },
            text = { Text(when {
                lastParentPin && kids -> "This is the family's only parent PIN. Without it, BipPlay can't protect the " +
                    "kids' rules: anyone could change them, turn kids mode off or leave a kid's profile. You can set a " +
                    "new PIN here any time."
                lastParentPin -> "This is the family's only parent PIN: nothing will ask for a PIN any more. You can set " +
                    "a new one here any time."
                else -> "${original.name}'s profile opens without a PIN. The other parent PINs still protect the kids' rules."
            }) },
            confirmButton = {
                Button(onClick = {
                    confirmRemovePin = false
                    app.bipplay.data.ParentAccess.ask(P.Risk.HIGH, "Removing a PIN needs a parent") {
                        saveWith(it, pinChange = "", lastParentPin = lastParentPin)
                    }
                }) { Text("Remove PIN") }
            },
            dismissButton = { TextButton(onClick = { confirmRemovePin = false }) { Text("Keep it") } },
        )
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${original.name}?") },
        text = { Text("Their likes, history and recommendations on the home server are no longer used.") },
        confirmButton = {
            Button(onClick = {
                confirmDelete = false
                app.bipplay.data.ParentAccess.ask(P.Risk.HIGH, "Deleting ${original.name}'s profile needs a parent") { pin ->
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { ServerClient.deleteFamilyProfile(original.id, pin) } }
                            .onSuccess { Profiles.refresh(); onClose(null) }
                            .onFailure { error = it.friendly() }
                    }
                }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/** How strict BipPlay is with videos from channels nobody added (the home server decides). */
@Composable
private fun KidLevelEditor(p: FamilyProfile, onChange: (FamilyProfile) -> Unit) {
    val byAge = when (val a = p.age) { null -> "kid"; in 0..6 -> "little"; in 7..12 -> "kid"; else -> "older" }
    val level = p.level ?: byAge
    Text("Other videos", style = MaterialTheme.typography.labelLarge)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = p.level == null, onClick = { onChange(p.copy(level = null)) },
                label = { Text("From the age") }, colors = activeChipColors())
            FilterChip(selected = p.level == "little", onClick = { onChange(p.copy(level = "little")) },
                label = { Text("Little (3-6)") }, colors = activeChipColors())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = p.level == "kid", onClick = { onChange(p.copy(level = "kid")) },
                label = { Text("Kid (7-12)") }, colors = activeChipColors())
            FilterChip(selected = p.level == "older", onClick = { onChange(p.copy(level = "older")) },
                label = { Text("Older (13+)") }, colors = activeChipColors())
        }
    }
    Text(
        when (level) {
            "little" -> "Only videos clearly made for young kids play at once. Anything else: Ask a parent."
            "older" -> "Most videos play. Only clearly doubtful ones wait for your OK."
            else -> "Videos play unless there's a reason to doubt them (a scary or violent title, a bad thumbnail…); those wait for your OK."
        } + " Adult content and horror are always refused.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Age, BipPlay picks for that age, and the topics the kid likes. */
@Composable
private fun KidSuggestionsEditor(p: FamilyProfile, onChange: (FamilyProfile) -> Unit) {
    var ageOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Age", style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { ageOpen = true }) { Text(p.age?.let { "$it years" } ?: "Not set") }
            DropdownMenu(expanded = ageOpen, onDismissRequest = { ageOpen = false }) {
                DropdownMenuItem(text = { Text("Not set") }, onClick = { ageOpen = false; onChange(p.copy(age = null)) })
                (3..17).forEach { a ->
                    DropdownMenuItem(text = { Text("$a years") }, onClick = { ageOpen = false; onChange(p.copy(age = a)) })
                }
            }
        }
    }
    KidLevelEditor(p, onChange)
    val age = p.age
    if (age == null) {
        Text("Set the age and BipPlay suggests kid-safe channels for it (science, animals, drawing, " +
            "stories…), in the languages chosen above. You can remove any of them.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = p.suggestions, onCheckedChange = { onChange(p.copy(suggestions = it)) })
        Text("BipPlay picks for age $age", Modifier.clickable { onChange(p.copy(suggestions = !p.suggestions)) })
    }
    if (p.suggestions) {
        val forAge = KidsCatalog.forAge(age, p.languages)
        val on = forAge.count { it.url !in p.blockedPicks }
        Text("$on of ${forAge.size} picked — untick a channel to remove it. Every pick was checked by hand; " +
            "age-restricted videos are always refused.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (forAge.isEmpty()) Text("No picks for this age in the chosen languages yet.")
        forAge.forEach { c ->
            val picked = c.url !in p.blockedPicks
            fun flip() = onChange(p.copy(blockedPicks = if (picked) p.blockedPicks + c.url else p.blockedPicks - c.url))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { flip() }) {
                Checkbox(checked = picked, onCheckedChange = { flip() })
                Column {
                    Text(c.name)
                    Text(c.topics.joinToString(" · ") { KidsCatalog.topicLabel(it) } + " · " + c.lang,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Text("What they like", style = MaterialTheme.typography.labelLarge)
    Text("Their videos come first in For you. BipPlay also learns from what they watch and like.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KidsCatalog.topicIds.forEach { t ->
            val on = t in p.topics
            FilterChip(selected = on, colors = activeChipColors(), label = { Text(KidsCatalog.topicLabel(t)) },
                onClick = { onChange(p.copy(topics = if (on) p.topics - t else p.topics + t)) })
        }
    }
}

private val minuteChoices = listOf(0, 30, 45, 60, 90, 120, 180)
private val times = (0 until 48).map { "%02d:%02d".format(it / 2, (it % 2) * 30) }

@Composable
private fun KidRulesEditor(p: FamilyProfile, onChange: (FamilyProfile) -> Unit) {
    val subs by SubscriptionStore.subscriptions.collectAsState()
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun has(url: String) = p.allowedChannels.any { it.first == url }
    fun toggle(url: String, name: String) = onChange(p.copy(allowedChannels =
        if (has(url)) p.allowedChannels.filterNot { it.first == url } else p.allowedChannels + (url to name)))

    HorizontalDivider()
    Text("Kids mode", style = MaterialTheme.typography.titleMedium)
    KidSuggestionsEditor(p, onChange)
    Text("Channels you added (${p.allowedChannels.size}) — these and the picks above are all they can watch and search.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    p.allowedChannels.forEach { (url, name) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f))
            TextButton(onClick = { toggle(url, name) }) { Text("Remove") }
        }
    }
    if (subs.isNotEmpty()) {
        Text("From your subscriptions", style = MaterialTheme.typography.labelLarge)
        subs.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { toggle(s.url, s.name) }) {
                Checkbox(checked = has(s.url), onCheckedChange = { toggle(s.url, s.name) })
                Text(s.name)
            }
        }
    }
    Text("Find a channel", style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically) {
        RemoteTextField(value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("e.g. Bluey, Numberblocks") }, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                searching = true
                scope.launch {
                    found = runCatching { YouTube.search(query.trim()).items.filterIsInstance<ResultItem.Channel>()
                        .map { it.item.url to it.item.name } }.getOrDefault(emptyList())
                    searching = false
                }
            }))
    }
    if (searching) Text("Searching…")
    found.take(8).forEach { (url, name) ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { toggle(url, name) }) {
            Checkbox(checked = has(url), onCheckedChange = { toggle(url, name) })
            Text(name)
        }
    }
    Text("Daily limit", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        minuteChoices.forEach { m ->
            FilterChip(selected = p.dailyMinutes == m, colors = activeChipColors(), onClick = { onChange(p.copy(dailyMinutes = m)) },
                label = { Text(if (m == 0) "No limit" else if (m < 60) "$m min" else "${m / 60}h${if (m % 60 > 0) "${m % 60}" else ""}") })
        }
    }
    Text("Bedtime", style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = p.bedtimeFrom == null, colors = activeChipColors(), label = { Text("None") },
            onClick = { onChange(p.copy(bedtimeFrom = null, bedtimeTo = null)) })
        TimePick("From", p.bedtimeFrom ?: "20:30") { onChange(p.copy(bedtimeFrom = it, bedtimeTo = p.bedtimeTo ?: "07:00")) }
        TimePick("To", p.bedtimeTo ?: "07:00") { onChange(p.copy(bedtimeTo = it, bedtimeFrom = p.bedtimeFrom ?: "20:30")) }
    }
}

@Composable
private fun TimePick(label: String, value: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label $value") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            times.forEach { t -> DropdownMenuItem(text = { Text(t) }, onClick = { open = false; onPick(t) }) }
        }
    }
}


/**
 * "BipPlay 0.8.0 is ready · Update": the home server has a newer build than this phone. One tap
 * downloads it from the server and opens Android's installer (phone app only).
 */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val offer by app.bipplay.data.AppUpdate.offer.collectAsState()
    val progress by app.bipplay.data.AppUpdate.progress.collectAsState()
    val message by app.bipplay.data.AppUpdate.message.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { app.bipplay.data.AppUpdate.check() }
    val o = offer ?: return
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFF0E4A57), Color(0xFF3A2A7A))))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✨", fontSize = 22.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("BipPlay ${o.version} is ready", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold, color = Color.White)
                Text("Build ${o.build} · ${o.size / 1_000_000} MB from your home server",
                    style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f))
            }
            Button(onClick = { scope.launch { app.bipplay.data.AppUpdate.downloadAndInstall(context) } },
                enabled = progress == null) {
                Text(if (progress != null) "${((progress ?: 0f) * 100).toInt()}%" else "Update")
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.85f)) }
    }
}
