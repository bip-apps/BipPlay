package app.bipplay.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.bipplay.data.Profiles
import app.bipplay.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Bip, the family's little robot, as a companion in BipPlay (owner, 2026-11-25): a small 3D
 * robot at the top of the app that watches a kid's search, thinks while it runs, cheers at
 * results, and shakes his head (and says so, kindly) when a search isn't for kids.
 *
 * The robot is the family's own Bip model, recorded once as short transparent animations
 * (assets/bip/bip_<move>.webp), so it looks 3D but costs almost nothing to show, even on a Fire TV.
 * His voice: short clips in assets/bip/voice/<lang>_<moment><n>.ogg (see THIRD_PARTY_NOTICES.md);
 * a line without a clip is shown as text only.
 */
object Bip {
    enum class Move(val file: String, val loop: Boolean, val ms: Long) {
        IDLE("idle", true, 0), WATCH("watch", true, 4_000), THINK("think", true, 15_000),
        NO("no", false, 2_400), HAPPY("celebrate", false, 2_200), WAVE("wave", false, 2_600),
        HMM("hmm", false, 2_600), YAWN("yawn", false, 3_200), NOD("nod", false, 2_200),
    }

    val move = MutableStateFlow(Move.IDLE)
    val bubble = MutableStateFlow<String?>(null)
    /** Bumped on every reaction, so the same move twice plays twice. */
    val beat = MutableStateFlow(0)
    /** true while Bip has something to say during a video (time left, bedtime, a star): he pops
     *  into the corner of the player for a few seconds, then leaves. */
    val overVideo = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var back: Job? = null
    private var appContext: Context? = null
    private var player: android.media.MediaPlayer? = null
    /** When Bip started thinking: the answer waits until he has visibly thought (searches are fast). */
    private var thinkingSince = 0L
    private const val THINK_AT_LEAST_MS = 1_400L

    /** "kids" (default), "everyone" or "off" (Settings). */
    val enabled: Boolean
        get() = when (Settings.bipCompanion) {
            "off" -> false
            "everyone" -> !Profiles.current.value.isGuest
            else -> Profiles.isKid
        } && Settings.bipHiddenOn != LocalDate.now().toString()

    private val lang: Int get() = when (Profiles.current.value.languages.firstOrNull()) { "FR" -> 1; "AR" -> 2; else -> 0 }

    // ---- what Bip says: assets/bip/lines.json (several ways for each moment, so he doesn't repeat) ----
    private class Moment(val voice: Boolean, val lines: List<List<String>>, val search: List<String>)
    private var moments: Map<String, Moment> = emptyMap()
    private val lastPick = HashMap<String, Int>()

    private fun loadLines(ctx: Context) {
        if (moments.isNotEmpty()) return
        moments = runCatching {
            val o = org.json.JSONObject(ctx.assets.open("bip/lines.json").bufferedReader().use { it.readText() })
            o.keys().asSequence().filter { !it.startsWith("_") }.associateWith { k ->
                val m = o.getJSONObject(k)
                val arr = m.getJSONArray("lines")
                val s = m.optJSONArray("search")
                Moment(m.optBoolean("voice"), (0 until arr.length()).map { i ->
                    val l = arr.getJSONArray(i); (0 until l.length()).map { l.getString(it) }
                }, s?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty())
            }
        }.getOrDefault(emptyMap())
    }

    /** What tapping Bip's bubble does now (a suggestion: search for it), or null. */
    val action = MutableStateFlow<(() -> Unit)?>(null)

    /** Bip reacts to [moment]: [m] his move, a line from lines.json (a different one than last time).
     *  [extra]: a second line in the bubble (e.g. the video's title). */
    fun say(moment: String, m: Move, overVideo: Boolean = false, extra: String? = null, onTap: (() -> Unit)? = null) {
        val spec = moments[moment]
        if (spec == null || spec.lines.isEmpty()) { react(m, extra, overVideo = overVideo); return }
        var n = (spec.lines.indices).random()
        if (spec.lines.size > 1 && n == lastPick[moment]) n = (n + 1) % spec.lines.size
        lastPick[moment] = n
        val text = (spec.lines[n].getOrNull(lang) ?: spec.lines[n][0]) + (extra?.let { "\n“$it”" } ?: "")
        action.value = onTap
        react(m, text, if (spec.voice) "$moment${n + 1}" else null, overVideo)
    }

    /** [voice]: the recorded line to say (kids, when Bip talks), e.g. "no2" -> voice/en_no2.ogg. */
    fun react(m: Move, text: String? = null, voice: String? = null, overVideo: Boolean = false) {
        if (!enabled) return
        back?.cancel()
        back = scope.launch {
            // An answer right after "thinking" waits a moment, so the thinking is seen.
            if (m != Move.THINK && move.value == Move.THINK) {
                val wait = THINK_AT_LEAST_MS - (System.currentTimeMillis() - thinkingSince)
                if (wait > 0) delay(wait)
            }
            if (m == Move.THINK) thinkingSince = System.currentTimeMillis()
            this@Bip.overVideo.value = overVideo
            move.value = m
            beat.value++
            bubble.value = text
            if (voice != null && Profiles.isKid && Settings.bipTalks) speak(voice)
            delay(m.ms.coerceAtLeast(1_200))
            if (m != Move.IDLE) move.value = Move.IDLE
            if (text != null) { delay(if (m == Move.THINK) 0 else if (action.value != null) 6_000 else 2_500); bubble.value = null }
            action.value = null
            this@Bip.overVideo.value = false
        }
    }

    // ---- search ----
    fun typing() { if (move.value != Move.WATCH) react(Move.WATCH) }
    fun searching() = say("think", Move.THINK)
    /**
     * The search is back. Bip reads it like a parent would (owner, 2026-11-25: "kill people" got
     * "Here you go!" while the videos waited for a parent): a kid's doubtful search, or results that
     * need a parent, never get a cheer.
     */
    fun found(query: String, count: Int, held: Int) {
        val kid = Profiles.isKid
        when {
            kid && app.bipplay.data.KidsWords.soft(query) != null -> say("doubt", Move.NO)
            count == 0 -> say("nothing", Move.HMM)
            kid && held * 2 >= count -> say("parents", Move.NO)
            kid && held > 0 -> say("someheld", Move.HMM)
            else -> say("found", Move.HAPPY)
        }
    }
    fun refused() = say("no", Move.NO)

    // ---- Ask a parent ----
    fun askedParent() = say("ask", Move.HMM)
    fun parentSaid(yes: Boolean) = if (yes) say("yes", Move.NOD) else say("refused", Move.HMM)

    // ---- time (during a video too) ----
    fun fiveMinutesLeft() = say("fivemin", Move.WAVE, overVideo = true)
    fun timeUp(bedtime: Boolean) = if (bedtime) say("bedtime", Move.YAWN, overVideo = true) else say("timeup", Move.WAVE, overVideo = true)
    fun star() = say("star", Move.HAPPY, overVideo = true)

    // ---- suggestions (from the kid's favourite topics) ----
    /** "Want to see some amazing animals?": a topic the kid likes (or any), and the search to run if
     *  the kid taps the bubble ([search] gets it, in the kid's language). Kids only. */
    fun suggest(search: ((String) -> Unit)?) {
        if (!Profiles.isKid) return
        val liked = Profiles.current.value.topics.map { "suggest_$it" }.filter { it in moments }
        val key = (liked.ifEmpty { moments.keys.filter { it.startsWith("suggest_") } }).randomOrNull() ?: return
        val q = moments[key]?.search?.let { it.getOrNull(lang) ?: it.firstOrNull() }
        say(key, Move.WAVE, onTap = if (search != null && q != null) ({ search(q) }) else null)
    }

    /** The TV or app opens and there's an unfinished video: "Want to continue where you stopped?" */
    fun continueVideo(title: String) = say("continue", Move.WAVE, extra = title)

    // ---- hello ----
    fun hello() = say("hello", Move.WAVE)
    /** Once a day per profile, when BipPlay opens: good morning / afternoon / evening. */
    fun greetToday(): Boolean {
        val p = Profiles.current.value
        val key = "${p.id}:${LocalDate.now()}"
        if (!enabled || Settings.bipGreeted == key) return false
        Settings.bipGreeted = key
        val h = java.time.LocalTime.now(Settings.kidsZone).hour
        say(when (h) { in 4..11 -> "morning"; in 12..17 -> "afternoon"; else -> "evening" }, Move.WAVE)
        return true
    }

    fun hideForToday() { Settings.bipHiddenOn = LocalDate.now().toString(); bubble.value = null; beat.value++ }

    fun init(context: Context) {
        appContext = context.applicationContext
        loadLines(context.applicationContext)
    }

    /** Plays Bip's recorded line (English, French or Arabic). */
    private fun speak(key: String) {
        val ctx = appContext ?: return
        val l = when (lang) { 1 -> "fr"; 2 -> "ar"; else -> "en" }
        runCatching {
            player?.release()
            player = android.media.MediaPlayer().apply {
                ctx.assets.openFd("bip/voice/${l}_$key.ogg").use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setOnCompletionListener { it.release(); if (player === it) player = null }
                prepare(); start()
            }
        }
    }
}

/** Bip at the top of the screen, with his speech bubble. Tap: hello. Long press: hide for today. */
@Composable
fun BipCompanion(modifier: Modifier = Modifier, size: Int = 72, tv: Boolean = false, greet: Boolean = !tv) {
    val context = LocalContext.current
    val move by Bip.move.collectAsState()
    val bubble by Bip.bubble.collectAsState()
    val beat by Bip.beat.collectAsState()
    val action by Bip.action.collectAsState()
    LaunchedEffect(Unit) { Bip.init(context) }
    // The phone greets here; the TV decides itself (hello, or "continue your video?").
    LaunchedEffect(Profiles.current.collectAsState().value.id) { if (greet) { delay(1_200); Bip.greetToday() } }
    if (!remember(beat, Profiles.current.collectAsState().value.id) { Bip.enabled }) return
    val drawable = remember { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(move, beat) {
        val d = withContext(Dispatchers.IO) {
            runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.assets, "bip/bip_${move.file}.webp")) }.getOrNull()
        }
        (d as? AnimatedImageDrawable)?.apply {
            repeatCount = if (move.loop) AnimatedImageDrawable.REPEAT_INFINITE else 0
            start()
        }
        drawable.value = d
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(bubble != null, enter = fadeIn() + scaleIn(initialScale = .8f), exit = fadeOut() + scaleOut(targetScale = .9f)) {
            Text(
                bubble.orEmpty() + (if (action != null && !tv) "  ›" else ""),
                style = if (tv) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.widthIn(max = if (tv) 420.dp else if (size <= 40) 112.dp else 230.dp).shadow(4.dp, RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                    .then(if (action != null) Modifier.pointerInput(action) {
                        detectTapGestures(onTap = { val a = Bip.action.value; Bip.action.value = null; Bip.bubble.value = null; a?.invoke() })
                    } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        // A little bounce on each reaction.
        val pop = remember { androidx.compose.animation.core.Animatable(1f) }
        LaunchedEffect(beat) {
            if (move != Bip.Move.IDLE && move != Bip.Move.WATCH) {
                pop.snapTo(.86f)
                pop.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = .45f, stiffness = 500f))
            }
        }
        Box(
            Modifier.size(size.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.pointerInput(Unit) {
                detectTapGestures(onTap = { Bip.hello() }, onLongPress = { Bip.hideForToday() })
            },
        ) {
            AndroidView(
                factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "Bip" } },
                update = { it.setImageDrawable(drawable.value) },
                modifier = Modifier.size(size.dp),
            )
        }
    }
}
