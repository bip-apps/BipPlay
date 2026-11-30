package app.bipplay.data

import android.content.Context
import android.util.Log
import app.bipplay.engine.BipPlayEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds playable streams for a video using three independent engines:
 *
 *  - NewPipe engine (NewPipeExtractor, on the phone)
 *  - BipPlay engine (our own InnerTube client, on the phone)
 *  - Home server (yt-dlp)
 *
 * Engines are tried best-first, ranked by their recent success rate. If the current engine
 * is slow, the next one starts in parallel ("racing") and the first good answer wins.
 */
object Resolver {
    private const val TAG = "Resolver"
    private const val FRESH_MS = 2 * 60 * 60 * 1000L // YouTube stream links last ~6h
    private const val HEAD_START_MS = 2_500L
    private val cache = ConcurrentHashMap<String, Resolved>()

    /**
     * Until then, the link to the home server is too slow for its fixed-quality videos (e.g. the
     * phone is away from home on a weak network): YouTube's own streams, which adapt their
     * quality, are tried first. Set by the player after repeated stalls.
     */
    @Volatile private var slowHomeUntil = 0L

    val slowHome: Boolean get() = System.currentTimeMillis() < slowHomeUntil

    fun homeLinkSlow() {
        slowHomeUntil = System.currentTimeMillis() + 30 * 60_000L
    }
    // Owned by the app rather than a video screen: a second consumer joins the same
    // network lookup even if the original view is re-created on rotation.
    private val lookupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<Resolved>>()

    fun cached(url: String): Resolved? = cache[url]

    fun resolveBlocking(url: String, force: Boolean = false, exclude: Set<Engine> = emptySet()): Resolved =
        runBlocking { resolve(url, force, exclude) }

    /**
     * @param force ignore cached links (they expire).
     * @param exclude engines to skip, e.g. the one whose links just failed to play.
     */
    suspend fun resolve(url: String, force: Boolean = false, exclude: Set<Engine> = emptySet()): Resolved {
        if (!Profiles.isKid) return resolveAny(url, force, exclude)
        val r = try {
            resolveAny(url, force, exclude)
        } catch (e: IOException) {
            // Kids play through the home server. If it just went away, the phone's engines take
            // over, with the same rules checked here (KidsGuard).
            if (e is KidsGuard.NotForKids || !KidsGuard.serverDown) throw e
            resolveAny(url, force = true, exclude = exclude + Engine.SERVER)
        }
        return KidsGuard.check(r)
    }

    private suspend fun resolveAny(url: String, force: Boolean, exclude: Set<Engine>): Resolved {
        // Copied onto this phone (Take it with you): plays with no network at all.
        if (Engine.SERVER !in exclude) OfflineCopies.resolved(url)?.let { cache[url] = it; return it }
        if (!force) {
            cache[url]?.let { if (System.currentTimeMillis() - it.fetchedAt < FRESH_MS) return it }
        }
        val ranked = EngineStats.ranked().let { order ->
            val slow = slowHome && !Profiles.isKid
            when {
                Engine.SERVER !in order -> order
                // Downloaded at home overnight, in a quality that fits now (720p away from home or
                // on a slow link): the home server answers with the home copy, ask it first.
                HomeCache.isReady(url) -> listOf(Engine.SERVER) + (order - Engine.SERVER)
                // The home link is slow right now: adaptive YouTube streams first, the server last.
                slow -> (order - Engine.SERVER) + Engine.SERVER
                else -> order
            }
        }
        val engines = (ranked - exclude).ifEmpty { ranked }
        if (engines.isEmpty()) throw IOException("All engines are turned off (Settings → Engines)")
        // Forced retries and excluded-engine recovery must not join an unrelated
        // lookup for a possibly expired or already-failed stream.
        if (force || exclude.isNotEmpty()) return race(url, engines).also { cache[url] = it }

        inFlight[url]?.let { return it.await() }
        val candidate = lookupScope.async(start = CoroutineStart.LAZY) {
            race(url, engines).also { cache[url] = it }
        }
        val existing = inFlight.putIfAbsent(url, candidate)
        if (existing != null) {
            candidate.cancel()
            return existing.await()
        }
        candidate.invokeOnCompletion { inFlight.remove(url, candidate) }
        candidate.start()
        return candidate.await()
    }

    /** The links from [engine] didn't actually play: count that against it. */
    fun reportPlaybackFailure(engine: Engine, error: String?) {
        EngineStats.record(engine, ok = false, ms = 0, error = "playback: $error", stage = "playback")
    }

    /** Resolves with one specific engine (used by diagnostics). */
    suspend fun resolveWith(engine: Engine, url: String): Resolved =
        withContext(Dispatchers.IO) { attempt(engine, url) }

    private fun attempt(engine: Engine, url: String): Resolved {
        val started = System.currentTimeMillis()
        try {
            val r = when (engine) {
                Engine.NEWPIPE -> NewPipeEngine.resolve(url)
                Engine.BIPPLAY -> BipPlayEngine.resolve(url)
                Engine.SERVER -> ServerClient.extract(url)
            }
            if (!r.hasPlayableStreams) throw IOException("${engine.label}: no playable streams")
            // A home copy answers instantly: counting that time would make the server look fast
            // for videos it has to look up (ms = 0 is left out of the speed ranking).
            val homeCopy = engine == Engine.SERVER && r.streams.any { ServerClient.isServerUrl(it.url) }
            EngineStats.record(engine, ok = true, ms = if (homeCopy) 0 else System.currentTimeMillis() - started)
            return r
        } catch (e: InterruptedException) {
            throw e // lost the race; not the engine's fault
        } catch (e: Exception) {
            // Content that truly isn't available (private, removed) says nothing about engine health.
            if (e !is ContentNotAvailableException) {
                EngineStats.record(engine, ok = false, ms = System.currentTimeMillis() - started, error = e.message)
            }
            Log.w(TAG, "${engine.label} failed for $url", e)
            throw e
        }
    }

    private suspend fun race(url: String, engines: List<Engine>): Resolved = coroutineScope {
        val outcomes = Channel<Result<Resolved>>(Channel.UNLIMITED)
        val jobs = mutableListOf<Job>()
        val errors = mutableListOf<Throwable>()
        var launched = 0
        var finished = 0

        fun launchNext() {
            val engine = engines[launched++]
            jobs += launch {
                outcomes.send(runCatching { runInterruptible(Dispatchers.IO) { attempt(engine, url) } })
            }
        }

        launchNext()
        while (true) {
            val outcome = if (launched < engines.size) {
                withTimeoutOrNull(HEAD_START_MS) { outcomes.receive() }
            } else {
                outcomes.receive()
            }
            if (outcome == null) {
                launchNext() // current engine is slow: start the next one alongside it
                continue
            }
            finished++
            val value = outcome.getOrNull()
            if (value != null) {
                jobs.forEach { it.cancel() }
                return@coroutineScope value
            }
            outcome.exceptionOrNull()?.let { errors += it }
            if (launched < engines.size) {
                launchNext()
            } else if (finished == launched) {
                // Prefer NewPipe's typed errors (private video, age limit…): they explain best.
                val main = errors.firstOrNull { it is ContentNotAvailableException } ?: errors.first()
                errors.filter { it !== main }.forEach { main.addSuppressed(it) }
                throw main
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    }
}

/** Remembers how each engine has been doing, to try the healthiest first. */
object EngineStats {
    private const val PREFS = "engine_stats"
    private const val WINDOW = 20
    private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
    private lateinit var appContext: Context

    data class Outcome(val time: Long, val ok: Boolean, val ms: Long, val error: String?)

    private val history = ConcurrentHashMap<Engine, MutableList<Outcome>>()

    /** Default preference when there is no history: richest data first, server last. */
    private val defaultOrder = listOf(Engine.NEWPIPE, Engine.BIPPLAY, Engine.SERVER)

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        Engine.entries.forEach { e ->
            val list = runCatching {
                val arr = JSONArray(prefs.getString(e.name, "[]"))
                (0 until arr.length()).map {
                    val o = arr.getJSONObject(it)
                    Outcome(o.getLong("t"), o.getBoolean("ok"), o.optLong("ms"), o.optString("err").ifBlank { null })
                }
            }.getOrDefault(emptyList())
            history[e] = list.toMutableList()
        }
    }

    fun enabled(engine: Engine): Boolean = when {
        // A kid profile searches and plays through the home server (the kid's channels, time
        // limit and bedtime are checked there). Only while the server can't be reached do the
        // phone's engines help, and KidsGuard applies the same rules to what they return.
        Profiles.isKid -> (engine == Engine.SERVER && Settings.serverConfigured) ||
            (engine != Engine.SERVER && KidsGuard.serverDown && Settings.engineEnabled(engine))
        engine == Engine.SERVER -> Settings.engineEnabled(engine) && Settings.serverConfigured
        else -> Settings.engineEnabled(engine)
    }

    fun record(engine: Engine, ok: Boolean, ms: Long, error: String? = null, stage: String = "resolve") {
        EngineReports.lookup(engine, ok, ms, error, stage)
        // A failure is news for the other devices: share it soon (batched with other changes).
        if (!ok) SyncManager.schedule(delayMs = 15_000, restart = false)
        val list = history.getOrPut(engine) { mutableListOf() }
        synchronized(list) {
            list += Outcome(System.currentTimeMillis(), ok, ms, error?.take(200))
            while (list.size > WINDOW) list.removeAt(0)
            if (::appContext.isInitialized) {
                val arr = JSONArray()
                list.forEach { arr.put(JSONObject().put("t", it.time).put("ok", it.ok).put("ms", it.ms).put("err", it.error ?: "")) }
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(engine.name, arr.toString()).apply()
            }
        }
    }

    /** 0..1, recent results weigh more; 0.5 when unknown. */
    fun score(engine: Engine): Double {
        val now = System.currentTimeMillis()
        val list = history[engine]?.let { synchronized(it) { it.toList() } }.orEmpty()
            .filter { now - it.time < MAX_AGE_MS }
        if (list.isEmpty()) return 0.5
        var weighted = 0.0
        var total = 0.0
        list.forEachIndexed { i, o ->
            val w = 1.0 + i // newer entries are later in the list
            total += w
            if (o.ok) weighted += w
        }
        return weighted / total
    }

    /** Among equally healthy engines, prefer the recently faster successful one. */
    private fun medianSuccessMs(engine: Engine): Long {
        val fresh = history[engine]?.let { synchronized(it) { it.toList() } }.orEmpty()
            .filter { it.ok && it.ms > 0 && System.currentTimeMillis() - it.time < MAX_AGE_MS }
            .takeLast(9).map { it.ms }.sorted()
        return if (fresh.isEmpty()) Long.MAX_VALUE else fresh[fresh.size / 2]
    }

    // ------------------------------------------------------------ household health (home server)

    /** What the home server says about each engine across all phones and TVs. */
    data class Household(val score: Double, val status: String, val evidence: Double, val ok: Int, val failed: Int)

    @Volatile private var household: Map<Engine, Household> = emptyMap()
    @Volatile private var householdAt = 0L
    @Volatile private var probe: JSONObject? = null
    private const val HOUSEHOLD_FRESH_MS = 2 * 60 * 60 * 1000L

    fun applyHousehold(json: JSONObject) {
        val engines = json.optJSONObject("engines") ?: return
        household = Engine.entries.mapNotNull { e ->
            engines.optJSONObject(e.name)?.let {
                e to Household(it.optDouble("score", 0.5), it.optString("status", "unknown"),
                    it.optDouble("evidence"), it.optInt("ok"), it.optInt("failed"))
            }
        }.toMap()
        probe = json.optJSONObject("probe")
        householdAt = System.currentTimeMillis()
    }

    private fun householdFor(engine: Engine): Household? =
        household[engine]?.takeIf { System.currentTimeMillis() - householdAt < HOUSEHOLD_FRESH_MS }

    private fun recentLocal(engine: Engine): List<Outcome> {
        val now = System.currentTimeMillis()
        return history[engine]?.let { synchronized(it) { it.toList() } }.orEmpty().filter { now - it.time < MAX_AGE_MS }
    }

    /**
     * This device's own score blended with the household's: with little local history the
     * household decides (an engine that broke on the TV is skipped before it fails here).
     */
    fun blendedScore(engine: Engine): Double {
        val local = score(engine)
        val h = householdFor(engine) ?: return local
        val n = recentLocal(engine).size.toDouble()
        val w = h.evidence.coerceIn(0.0, 8.0)
        return if (n + w == 0.0) local else (local * n + h.score * w) / (n + w)
    }

    /** Down for the household, and not working here in the last 10 minutes either. */
    private fun avoided(engine: Engine): Boolean {
        if (householdFor(engine)?.status != "down") return false
        val lastOk = recentLocal(engine).lastOrNull { it.ok }?.time ?: 0L
        return System.currentTimeMillis() - lastOk > 10 * 60_000L
    }

    fun ranked(): List<Engine> =
        defaultOrder.filter { enabled(it) }
            .sortedWith(
                compareBy<Engine> { avoided(it) } // still tried last, never dropped
                    .thenByDescending { (blendedScore(it) * 10).toInt() }
                    .thenBy { medianSuccessMs(it) }
                    .thenBy { defaultOrder.indexOf(it) },
            )

    /** "Home: 18/20 OK" (all devices, last 24 h), or null without the server. */
    fun householdSummary(engine: Engine): String? {
        val h = householdFor(engine) ?: return null
        if (h.ok + h.failed == 0) return null
        val word = when (h.status) { "ok" -> "healthy"; "degraded" -> "unstable"; "down" -> "broken, tried last"; else -> "learning" }
        val check = if (engine == Engine.SERVER) probe?.takeIf { it.has("ok") && !it.isNull("ok") }?.let {
            val mins = ((System.currentTimeMillis() - it.optLong("at")) / 60_000).coerceAtLeast(0)
            " · self-check ${if (it.optBoolean("ok")) "OK" else "failed"} ${mins} min ago"
        }.orEmpty() else ""
        return "All devices: ${h.ok}/${h.ok + h.failed} OK today, $word$check"
    }

    /** Human-readable status for Settings. */
    fun summary(engine: Engine): String {
        val list = history[engine]?.let { synchronized(it) { it.toList() } }.orEmpty()
        if (list.isEmpty()) return "No data yet"
        val last = list.last()
        val okCount = list.count { it.ok }
        val lastText = if (last.ok) "last OK in ${last.ms} ms" else "last failed: ${last.error ?: "error"}"
        return "$okCount/${list.size} recent successes · $lastText"
    }
}
