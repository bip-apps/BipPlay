package app.bipplay.data

import android.content.Context
import android.util.Log
import app.bipplay.engine.BipPlayEngine
import app.bipplay.engine.Politeness
import app.bipplay.engine.RulePack
import app.bipplay.engine.ViewerDiscretionRequired
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Why a video's links are wanted: to play now, or to keep (download). */
enum class Purpose { PLAY, DOWNLOAD }

/**
 * Finds playable streams for a video using three independent engines:
 *
 *  - NewPipe engine (NewPipeExtractor, on the phone)
 *  - BipPlay engine (our own InnerTube client, on the phone)
 *  - Home server (yt-dlp)
 *
 * Which engine is asked, and in which order the others take over, is decided by the engine
 * router ([EngineRouter], health in [EngineStats]): healthiest first, a time limit per engine,
 * a short race of the top two only when the first is slow, resting engines skipped.
 * See docs/ENGINES.md.
 */
object Resolver {
    private const val TAG = "Resolver"
    private const val FRESH_MS = 2 * 60 * 60 * 1000L // YouTube stream links last ~6h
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
     * @param purpose [Purpose.DOWNLOAD] asks the home server first while it's reachable and healthy.
     */
    suspend fun resolve(
        url: String,
        force: Boolean = false,
        exclude: Set<Engine> = emptySet(),
        purpose: Purpose = Purpose.PLAY,
    ): Resolved {
        // The legal sources (NASA, Blender, Internet Archive, Commons, PeerTube, podcasts): played
        // straight from their own servers, never through the YouTube engines (docs/SOURCES.md).
        if (app.bipplay.sources.Sources.owns(url)) return resolveSource(url, force)
        if (!Profiles.isKid) return resolveAny(url, force, exclude, purpose)
        val r = try {
            resolveAny(url, force, exclude, purpose)
        } catch (e: IOException) {
            // Kids play through the home server. If it just went away, the phone's engines take
            // over, with the same rules checked here (KidsGuard).
            if (e is KidsGuard.NotForKids || !KidsGuard.serverDown) throw e
            resolveAny(url, force = true, exclude = exclude + Engine.SERVER, purpose = purpose)
        }
        return KidsGuard.check(r)
    }

    private suspend fun resolveSource(url: String, force: Boolean): Resolved {
        val kid = Profiles.isKid
        if (!force && !kid) {
            cache[url]?.let { if (it.origin != null && System.currentTimeMillis() - it.fetchedAt < FRESH_MS) return it }
        }
        val item = app.bipplay.sources.Sources.details(url)
        // A kid: checked every time (the home server's verdict while it answers, else the phone's).
        if (kid) withContext(kotlinx.coroutines.Dispatchers.IO) { KidsSearch.checkPlay(item) }
        return app.bipplay.sources.Sources.resolved(item).also { cache[url] = it }
    }

    /** The order the router would try the engines in right now. */
    fun plan(url: String?, exclude: Set<Engine> = emptySet(), purpose: Purpose = Purpose.PLAY): List<Engine> {
        val on = Engine.entries.filter { EngineStats.enabled(it) }
        val candidates = (on - exclude).ifEmpty { on }
        val kid = Profiles.isKid
        val server = Engine.SERVER
        val hints = RouteHints(
            // The user's choice; kids keep the home server first (their rules are checked there).
            preferred = if (kid) null else Settings.preferredEngine,
            first = when {
                server !in candidates -> null
                // Downloaded at home overnight, in a quality that fits now: the home copy, at once.
                url != null && HomeCache.isReady(url) -> server
                // Keeping a video: the home server, while it answers and is healthy.
                purpose == Purpose.DOWNLOAD && !slowHome && EngineStats.healthyForDownloads() -> server
                else -> null
            },
            // The home link is slow right now: adaptive YouTube streams first, the server last.
            last = if (slowHome && !kid) server else null,
            avoid = EngineStats::avoided,
            score = EngineStats::blendedScore,
        )
        return EngineStats.streams.order(candidates, hints)
    }

    private suspend fun resolveAny(url: String, force: Boolean, exclude: Set<Engine>, purpose: Purpose): Resolved {
        // Copied onto this phone (Take it with you): plays with no network at all.
        if (Engine.SERVER !in exclude) OfflineCopies.resolved(url)?.let { cache[url] = it; return it }
        if (!force) {
            cache[url]?.let { if (System.currentTimeMillis() - it.fetchedAt < FRESH_MS) return it }
        }
        val engines = plan(url, exclude, purpose)
        if (engines.isEmpty()) throw IOException("All engines are turned off (Settings → Video engines)")
        // Forced retries and excluded-engine recovery must not join an unrelated
        // lookup for a possibly expired or already-failed stream.
        if (force || exclude.isNotEmpty()) return route(url, engines).also { cache[url] = it }

        inFlight[url]?.let { return it.await() }
        val candidate = lookupScope.async(start = CoroutineStart.LAZY) {
            route(url, engines).also { cache[url] = it }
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

    private suspend fun route(url: String, engines: List<Engine>): Resolved {
        val routed = EngineStats.streams.run(
            order = engines,
            timeoutMs = EngineStats::timeoutMs,
            verdictOf = EngineStats::verdictOf,
            preferError = EngineStats::explainsBest,
            // YouTube marks the video for viewer discretion: ask first, no other engine plays it meanwhile.
            stopOn = { it is ViewerDiscretionRequired },
        ) { engine ->
            val started = System.currentTimeMillis()
            val r = try {
                runInterruptible(Dispatchers.IO) { attempt(engine, url) }
            } catch (e: Exception) {
                // Real failures (not a lost race) go to the family's home server too (engine health autopilot).
                if (currentCoroutineContext().isActive && EngineStats.verdictOf(e) == Verdict.FAILED) {
                    EngineReports.lookup(engine, false, System.currentTimeMillis() - started, e.message)
                    SyncManager.schedule(delayMs = 15_000, restart = false)
                }
                throw e
            }
            // A home copy answers instantly: reported with ms = 0 so the server doesn't look fast
            // for videos it has to look up.
            val homeCopy = engine == Engine.SERVER && r.streams.any { ServerClient.isServerUrl(it.url) }
            EngineReports.lookup(engine, true, if (homeCopy) 0 else System.currentTimeMillis() - started, null)
            r
        }
        // Plain words, only when it helps: another engine stepped in because the usual one failed.
        val note = when {
            !routed.failedOver -> null
            routed.engine == Engine.SERVER -> "Playing via the home server (backup engine)"
            else -> "Playing via the backup engine"
        }
        return if (note == null) routed.value else routed.value.copy(note = note)
    }

    /** The links from [engine] didn't actually play: count that against it. */
    fun reportPlaybackFailure(engine: Engine, error: String?) {
        EngineStats.record(engine, ok = false, ms = 0, error = "playback: $error", stage = "playback")
    }

    /** Resolves with one specific engine (used by diagnostics); the result counts for its health. */
    suspend fun resolveWith(engine: Engine, url: String): Resolved = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        try {
            attempt(engine, url).also { EngineStats.record(engine, ok = true, ms = System.currentTimeMillis() - started) }
        } catch (e: Exception) {
            if (EngineStats.verdictOf(e) == Verdict.FAILED) {
                EngineStats.record(engine, ok = false, ms = System.currentTimeMillis() - started, error = e.message)
            }
            throw e
        }
    }

    /** One engine, one try. Health is recorded by the router (or [resolveWith]). */
    private fun attempt(engine: Engine, url: String): Resolved {
        try {
            val r = when (engine) {
                Engine.NEWPIPE -> NewPipeEngine.resolve(url)
                Engine.BIPPLAY -> BipPlayEngine.resolve(url)
                Engine.SERVER -> ServerClient.extract(url)
            }
            if (!r.hasPlayableStreams) throw IOException("${engine.label}: no playable streams")
            return r
        } catch (e: InterruptedException) {
            throw e // lost the race or took too long: not a new error
        } catch (e: Exception) {
            Log.w(TAG, "${engine.label} failed: ${e.message}") // no video link in the log
            throw e
        }
    }
}

/**
 * Engine health on this device (for the router) plus what the home server says about the
 * household. The router's health stays on this device. Lookup outcomes (engine, ok, time, error
 * category, no video links) reach only the family's own home server ([EngineReports]), never
 * anyone else.
 */
object EngineStats {
    private const val PREFS = "engine_router"
    private lateinit var appContext: Context

    /** Default preference when there is no history: richest data first, server last. */
    private val defaultOrder = listOf(Engine.NEWPIPE, Engine.BIPPLAY, Engine.SERVER)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Stream lookups (raced, with failover). */
    val streams = EngineRouter(HealthBook(Engine.entries), defaultOrder, scope)

    /** Search, channels, playlists, feeds (one engine at a time). */
    val lists = EngineRouter(HealthBook(Engine.entries), defaultOrder, scope)

    /**
     * The BipPlay engine's ways in (sub-routes, keyed by the engine rules' way id): same health and
     * circuit breaker as the engines, rebuilt when the rules list other ways (what was learned is kept).
     */
    @Volatile var ways: HealthBook<String> = HealthBook(app.bipplay.engine.RulePacks.builtIn.ways.map { it.id })
        private set

    /** The ways-in health for [pack]'s ways (and its trip / rest numbers). */
    fun waysFor(pack: RulePack): HealthBook<String> = synchronized(this) {
        val ids = pack.ways.map { it.id }
        val pol = pack.politeness
        val rest = pol.wayRestMinutes * RouterConfig.MINUTE
        val config = RouterConfig(tripAfter = pol.wayTripAfter, cooldownMs = rest, maxCooldownMs = maxOf(rest, 30 * RouterConfig.MINUTE))
        val old = ways
        if (old.config == config && old.keys == ids) return old
        val fresh = HealthBook(ids, config)
        fresh.decode(old.encode { it }) { it }
        fresh.onChange = { save("ways", fresh) }
        ways = fresh
        save("ways", fresh)
        fresh
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString("streams", null)?.let { streams.book.decode(it, Engine::name) }
        prefs.getString("lists", null)?.let { lists.book.decode(it, Engine::name) }
        streams.book.onChange = { save("streams", streams.book) }
        lists.book.onChange = { save("lists", lists.book) }
        prefs.getString("ways", null)?.let { ways.decode(it) { id -> id } }
        ways.onChange = { save("ways", ways) }
        // The old per-engine outcome log is replaced by the router's health.
        runCatching { appContext.deleteSharedPreferences("engine_stats") }
    }

    private fun save(key: String, book: HealthBook<Engine>) {
        if (!::appContext.isInitialized) return
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key, book.encode(Engine::name)).apply()
    }

    @JvmName("saveWays")
    private fun save(key: String, book: HealthBook<String>) {
        if (!::appContext.isInitialized) return
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key, book.encode { it }).apply()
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

    /** Time limit for one stream lookup: yt-dlp at home can take a while on a cold start. */
    fun timeoutMs(engine: Engine): Long = when (engine) {
        Engine.NEWPIPE -> 20_000
        Engine.BIPPLAY -> 15_000
        Engine.SERVER -> 45_000
    }

    /** Private, removed, refused for kids, or the phone is offline: not the engine's fault. */
    fun verdictOf(e: Throwable): Verdict = when {
        explainsBest(e) -> Verdict.NEUTRAL
        e is ViewerDiscretionRequired -> Verdict.NEUTRAL // waiting for the viewer, not a failure
        e is BipPlayEngine.NotFound -> Verdict.NEUTRAL
        // Our own engine pausing because YouTube asked it to slow down: it's resting already.
        e is Politeness.SlowDown -> Verdict.FAILED
        e is java.net.UnknownHostException -> Verdict.NEUTRAL // no internet on the phone
        else -> Verdict.FAILED
    }

    /** Errors that explain best what went wrong (private video, age limit, "Ask a parent"…). */
    fun explainsBest(e: Throwable): Boolean =
        e is ContentNotAvailableException || e is KidsGuard.NotForKids || e is ViewerDiscretionRequired ||
            (e is ServerClient.ServerException && e.askParent)

    /** An outcome outside the router (diagnostics, links that didn't play). */
    fun record(engine: Engine, ok: Boolean, ms: Long, error: String? = null, stage: String = "resolve") {
        EngineReports.lookup(engine, ok, ms, error, stage)
        // A failure is news for the other devices: share it soon (batched with other changes).
        if (!ok) SyncManager.schedule(delayMs = 15_000, restart = false)
        streams.book.record(engine, if (ok) Verdict.OK else Verdict.FAILED, ms, error)
    }

    /** The home server is turned on, answering, and healthy enough to fetch videos to keep. */
    fun healthyForDownloads(): Boolean =
        enabled(Engine.SERVER) && ServerClient.reachable && !streams.book.isResting(Engine.SERVER) &&
            blendedScore(Engine.SERVER) >= 0.5

    /** Forget what was learned about [engine] (or all engines) on this device. */
    fun reset(engine: Engine? = null) {
        streams.book.reset(engine)
        lists.book.reset(engine)
        if (engine == null || engine == Engine.BIPPLAY) ways.reset()
    }

    /** Plain words for Settings → Video engines. */
    fun summary(engine: Engine): String =
        EngineWords.health(streams.book.snapshot(engine), System.currentTimeMillis())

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

    /**
     * This device's own score blended with the household's: with little local history the
     * household decides (an engine that broke on the TV is skipped before it fails here).
     */
    fun blendedScore(engine: Engine): Double {
        val local = streams.book.score(engine)
        val h = householdFor(engine) ?: return local
        val n = streams.book.evidence(engine)
        val w = h.evidence.coerceIn(0.0, 8.0)
        return if (n + w == 0.0) local else (local * n + h.score * w) / (n + w)
    }

    /** Down for the household, and not working here in the last 10 minutes either. */
    fun avoided(engine: Engine): Boolean {
        if (householdFor(engine)?.status != "down") return false
        val lastOk = streams.book.snapshot(engine).lastOkAt
        return System.currentTimeMillis() - lastOk > 10 * 60_000L
    }

    /** "All devices: 18/20 OK today" (from the home server), or null without the server. */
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
}
