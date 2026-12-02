package app.bipplay.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.math.pow

/**
 * The engine router: picks which engine answers a request, and in which order the others take
 * over. Plain Kotlin (no Android), so the rules are unit-tested with fake engines.
 *
 * - **Health** per engine, learned on this device only (never sent anywhere by the router):
 *   success rate and typical answer time, with old results fading out ([RouterConfig.halfLifeMs]).
 * - **Circuit breaker**: an engine that fails [RouterConfig.tripAfter] times in a row rests for
 *   a cooldown (longer each time it trips again), then gets one trial request.
 * - **Fast failover**: each attempt has a time limit; if the first engine is slow, the second one
 *   starts alongside it once ("race"). Never more than [RouterConfig.maxConcurrent] at a time.
 */
data class RouterConfig(
    val halfLifeMs: Long = 12 * HOUR,
    val tripAfter: Int = 3,
    val cooldownMs: Long = 2 * MINUTE,
    val maxCooldownMs: Long = 30 * MINUTE,
    /** A resting engine gets one trial at a time; another may start after this long. */
    val probeGraceMs: Long = 30_000,
    val hedgeDefaultMs: Long = 2_500,
    val hedgeMinMs: Long = 1_500,
    val hedgeMaxMs: Long = 4_000,
    val maxConcurrent: Int = 2,
) {
    companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}

/** What happened to one attempt, as far as the engine's health is concerned. */
enum class Verdict {
    OK,
    /** The engine failed (error, no streams, timed out). */
    FAILED,
    /** Not the engine's fault (video private/removed, phone offline, lost a race): not counted. */
    NEUTRAL,
}

/** One engine's health on this device. Mutable; guarded by [HealthBook]. */
class EngineHealth {
    var okWeight = 0.0
    var failWeight = 0.0
    /** Typical time of a successful answer (moving average), 0 = unknown. */
    var latencyMs = 0L
    var updatedAt = 0L
    var consecutiveFailures = 0
    /** Resting (circuit open) until then; 0 = closed. */
    var openUntil = 0L
    var trips = 0
    var lastProbeAt = 0L
    var lastError: String? = null
    var lastOkAt = 0L
}

/** Health of each engine (keys), with time decay and the circuit breaker. Thread-safe. */
class HealthBook<K : Any>(
    val keys: List<K>,
    val config: RouterConfig = RouterConfig(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val table = keys.associateWith { EngineHealth() }
    /** Called after every change (e.g. to save). */
    var onChange: (() -> Unit)? = null

    private fun decay(h: EngineHealth, now: Long) {
        if (h.updatedAt in 1 until now) {
            val f = 0.5.pow((now - h.updatedAt).toDouble() / config.halfLifeMs)
            h.okWeight *= f
            h.failWeight *= f
        }
        h.updatedAt = now
    }

    fun record(key: K, verdict: Verdict, ms: Long = 0, error: String? = null) {
        if (verdict == Verdict.NEUTRAL) return
        val h = table[key] ?: return
        synchronized(this) {
            val now = clock()
            decay(h, now)
            if (verdict == Verdict.OK) {
                h.okWeight += 1.0
                if (ms > 0) h.latencyMs = if (h.latencyMs <= 0) ms else (h.latencyMs * 0.7 + ms * 0.3).toLong()
                h.consecutiveFailures = 0
                h.openUntil = 0
                h.trips = 0
                h.lastOkAt = now
            } else {
                h.failWeight += 1.0
                h.consecutiveFailures++
                h.lastError = cleanError(error)
                if (h.consecutiveFailures >= config.tripAfter) {
                    // Trips (again): rest, longer each time (2, 4, 8… minutes, up to the cap).
                    h.trips++
                    val cool = (config.cooldownMs * 2.0.pow(h.trips - 1)).toLong().coerceAtMost(config.maxCooldownMs)
                    h.openUntil = now + cool
                }
            }
        }
        onChange?.invoke()
    }

    /** 0..1: recent successes / attempts (old ones fade), 0.5 when nothing is known. */
    fun score(key: K): Double = synchronized(this) {
        val h = table[key] ?: return 0.5
        val (ok, fail) = weights(h)
        (ok + 1.0) / (ok + fail + 2.0)
    }

    /** How much recent evidence there is (decayed number of results). */
    fun evidence(key: K): Double = synchronized(this) {
        val h = table[key] ?: return 0.0
        weights(h).let { it.first + it.second }
    }

    private fun weights(h: EngineHealth): Pair<Double, Double> {
        val now = clock()
        val f = if (h.updatedAt in 1 until now) 0.5.pow((now - h.updatedAt).toDouble() / config.halfLifeMs) else 1.0
        return h.okWeight * f to h.failWeight * f
    }

    fun latencyMs(key: K): Long = synchronized(this) { table[key]?.latencyMs ?: 0 }

    /** Resting after repeated failures (and its trial isn't due yet). */
    fun isResting(key: K): Boolean = synchronized(this) {
        val h = table[key] ?: return false
        h.openUntil > clock()
    }

    /** May this engine be asked now? Closed: yes. Resting: no. Trial due: yes, one at a time. */
    fun allows(key: K): Boolean = synchronized(this) {
        val h = table[key] ?: return true
        val now = clock()
        when {
            h.openUntil == 0L -> true
            now < h.openUntil -> false
            else -> now - h.lastProbeAt >= config.probeGraceMs
        }
    }

    /** An attempt starts: a trial of a resting engine is now in progress. */
    fun started(key: K) = synchronized(this) {
        val h = table[key] ?: return
        if (h.openUntil != 0L && clock() >= h.openUntil) h.lastProbeAt = clock()
    }

    fun restingUntil(key: K): Long = synchronized(this) { table[key]?.openUntil ?: 0 }

    fun snapshot(key: K): EngineHealth = synchronized(this) {
        val h = table.getValue(key)
        EngineHealth().also {
            val (ok, fail) = weights(h)
            it.okWeight = ok; it.failWeight = fail; it.latencyMs = h.latencyMs; it.updatedAt = h.updatedAt
            it.consecutiveFailures = h.consecutiveFailures; it.openUntil = h.openUntil; it.trips = h.trips
            it.lastProbeAt = h.lastProbeAt; it.lastError = h.lastError; it.lastOkAt = h.lastOkAt
        }
    }

    /** Forget what was learned (one engine, or all). */
    fun reset(key: K? = null) {
        synchronized(this) {
            (if (key == null) table.values else listOfNotNull(table[key])).forEach { h ->
                h.okWeight = 0.0; h.failWeight = 0.0; h.latencyMs = 0; h.updatedAt = 0
                h.consecutiveFailures = 0; h.openUntil = 0; h.trips = 0; h.lastProbeAt = 0
                h.lastError = null; h.lastOkAt = 0
            }
        }
        onChange?.invoke()
    }

    // ---- persistence: one tab-separated line per engine, no URLs, no personal data

    fun encode(name: (K) -> String): String = synchronized(this) {
        table.entries.joinToString("\n") { (k, h) ->
            listOf(name(k), h.okWeight, h.failWeight, h.latencyMs, h.updatedAt, h.consecutiveFailures,
                h.openUntil, h.trips, h.lastOkAt, h.lastError.orEmpty()).joinToString("\t")
        }
    }

    fun decode(text: String, name: (K) -> String) = synchronized(this) {
        val byName = keys.associateBy(name)
        text.lineSequence().forEach { line ->
            val p = line.split('\t')
            if (p.size < 9) return@forEach
            val h = byName[p[0]]?.let { table[it] } ?: return@forEach
            runCatching {
                h.okWeight = p[1].toDouble(); h.failWeight = p[2].toDouble(); h.latencyMs = p[3].toLong()
                h.updatedAt = p[4].toLong(); h.consecutiveFailures = p[5].toInt(); h.openUntil = p[6].toLong()
                h.trips = p[7].toInt(); h.lastOkAt = p[8].toLong(); h.lastError = p.getOrNull(9)?.ifBlank { null }
            }
        }
    }

    companion object {
        /** Short, one line, without links (a link could name a video someone watched). */
        fun cleanError(error: String?): String? = error
            ?.replace(Regex("https?://\\S+"), "<link>")
            ?.replace(Regex("[\\t\\r\\n]+"), " ")
            ?.trim()?.take(120)?.ifBlank { null }
    }
}

/** What the router should know about this request when ordering the engines. */
data class RouteHints<K : Any>(
    /** The user chose to try this engine first (Settings → Video engines). */
    val preferred: K? = null,
    /** Must go first (e.g. the home server for downloads, or a video it already has). */
    val first: K? = null,
    /** Must go last (e.g. the home link is slow right now). */
    val last: K? = null,
    /** Known broken elsewhere (other devices at home): tried after the others, never dropped. */
    val avoid: (K) -> Boolean = { false },
    /** Score override (e.g. blended with the household's); default = this device's. */
    val score: ((K) -> Double)? = null,
)

/** The answer, and how it was found. */
data class Routed<K : Any, T>(
    val value: T,
    val engine: K,
    /** The engines tried, in order of starting. */
    val tried: List<K>,
    /** An engine failed before this one answered (worth telling the user, in plain words). */
    val failedOver: Boolean,
)

class EngineRouter<K : Any>(
    val book: HealthBook<K>,
    /** Default preference when nothing is known. */
    private val defaultOrder: List<K>,
    /** Where attempts run. Losers of a race are cancelled there and are not waited for. */
    private val scope: CoroutineScope,
) {
    private val config get() = book.config

    /** The order to try [candidates] in (the enabled ones, minus any excluded). */
    fun order(candidates: Collection<K>, hints: RouteHints<K> = RouteHints()): List<K> {
        val score = hints.score ?: book::score
        val sorted = candidates.distinct().sortedWith(
            compareBy<K> { hints.avoid(it) }
                .thenByDescending { (score(it) * 10).toInt() } // 10 % steps: noise doesn't reshuffle
                .thenBy { book.latencyMs(it).takeIf { ms -> ms > 0 } ?: Long.MAX_VALUE }
                .thenBy { defaultOrder.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } },
        )
        // Resting engines go last, soonest-back first: tried only if all the others fail.
        val (ready, resting) = sorted.partition { book.allows(it) }
        var order = ready + resting.sortedBy { book.restingUntil(it) }
        hints.last?.let { k -> if (k in order) order = order - k + k }
        hints.first?.let { k -> if (k in order) order = listOf(k) + (order - k) }
        hints.preferred?.let { k -> if (k in order) order = listOf(k) + (order - k) }
        return order
    }

    /** How long to wait for [engine] before starting the next one alongside it. */
    fun hedgeDelayMs(engine: K): Long {
        val typical = book.latencyMs(engine)
        return if (typical <= 0) config.hedgeDefaultMs
        else (typical * 2).coerceIn(config.hedgeMinMs, config.hedgeMaxMs)
    }

    private class Done<T>(val index: Int, val result: Result<T>, val ms: Long, val cancelled: Boolean)

    /**
     * Tries [order] until one engine answers. At most [RouterConfig.maxConcurrent] attempts run
     * at once (counting cancelled ones until they have really stopped); the second engine starts
     * early only once, when the first is slow ([hedge]).
     *
     * @param timeoutMs time limit per engine; past it, the engine counts as failed and the next starts.
     * @param verdictOf how a failure counts (e.g. a private video is nobody's fault: [Verdict.NEUTRAL]).
     * @param stopOn a failure that ends the lookup at once, no other engine tried (e.g. the viewer must
     *   confirm first: another engine must not play the video behind their back).
     */
    suspend fun <T> run(
        order: List<K>,
        hedge: Boolean = true,
        timeoutMs: (K) -> Long,
        verdictOf: (Throwable) -> Verdict = { Verdict.FAILED },
        preferError: (Throwable) -> Boolean = { false },
        stopOn: (Throwable) -> Boolean = { false },
        attempt: suspend (K) -> T,
    ): Routed<K, T> {
        if (order.isEmpty()) throw IOException("No video engine is turned on (Settings → Video engines)")
        val done = Channel<Done<T>>(Channel.UNLIMITED)
        val jobs = arrayOfNulls<Job>(order.size)
        val startedAt = LongArray(order.size)
        val timedOut = BooleanArray(order.size)
        val finished = BooleanArray(order.size)
        val errors = mutableListOf<Throwable>()
        var next = 0
        var running = 0 // really running (a cancelled attempt counts until it has stopped)
        var hedged = !hedge
        var anyFailed = false

        fun launch() {
            val i = next++
            val engine = order[i]
            book.started(engine)
            running++
            startedAt[i] = now()
            jobs[i] = scope.launch {
                val t0 = now()
                val r = try {
                    Result.success(attempt(engine))
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                val cancelled = !isActive || r.exceptionOrNull() is CancellationException
                done.trySend(Done(i, r, now() - t0, cancelled))
            }
        }

        fun logicallyRunning() = (0 until next).count { !finished[it] && !timedOut[it] }

        fun fail(i: Int, e: Throwable, verdict: Verdict) {
            if (verdict == Verdict.FAILED) anyFailed = true
            errors += e
            book.record(order[i], verdict, error = e.message ?: e.javaClass.simpleName)
        }

        fun cancelAll() = jobs.forEach { it?.cancel() }

        try {
            launch()
            while (true) {
                // Fail over: nothing is (logically) running any more, the next engine starts.
                while (logicallyRunning() == 0 && next < order.size && running < config.maxConcurrent) launch()
                if (logicallyRunning() == 0 && next >= order.size) break
                // Wake up for the earliest deadline, or to start the second engine early.
                val t = now()
                var wakeAt = Long.MAX_VALUE
                for (i in 0 until next) if (!finished[i] && !timedOut[i]) {
                    wakeAt = minOf(wakeAt, startedAt[i] + timeoutMs(order[i]))
                }
                val hedgeDue = !hedged && next == 1 && next < order.size
                if (hedgeDue) wakeAt = minOf(wakeAt, startedAt[0] + hedgeDelayMs(order[0]))
                val msg = if (wakeAt == Long.MAX_VALUE) done.receive()
                else withTimeoutOrNull((wakeAt - t).coerceAtLeast(1)) { done.receive() }

                if (msg == null) {
                    val n = now()
                    for (i in 0 until next) if (!finished[i] && !timedOut[i] && n >= startedAt[i] + timeoutMs(order[i])) {
                        timedOut[i] = true
                        jobs[i]?.cancel()
                        fail(i, IOException("${order[i]} took too long"), Verdict.FAILED)
                    }
                    if (hedgeDue && n >= startedAt[0] + hedgeDelayMs(order[0]) && running < config.maxConcurrent) {
                        hedged = true
                        launch() // the first is slow: the second starts alongside it (a short race)
                    }
                    continue
                }

                running--
                val i = msg.index
                val wasTimedOut = timedOut[i]
                finished[i] = true
                val value = msg.result.getOrNull()
                if (msg.result.isSuccess && !msg.cancelled) {
                    if (!wasTimedOut) book.record(order[i], Verdict.OK, msg.ms)
                    cancelAll()
                    @Suppress("UNCHECKED_CAST")
                    return Routed(value as T, order[i], order.take(next), anyFailed)
                }
                if (wasTimedOut || msg.cancelled) continue // already counted, or lost the race
                val e = msg.result.exceptionOrNull() ?: IOException("${order[i]} failed")
                fail(i, e, verdictOf(e))
                if (stopOn(e)) {
                    cancelAll()
                    throw e
                }
            }
        } catch (e: CancellationException) {
            cancelAll()
            throw e
        }
        cancelAll()
        val main = errors.firstOrNull(preferError) ?: errors.firstOrNull() ?: IOException("No engine answered")
        errors.filter { it !== main }.forEach { main.addSuppressed(it) }
        throw main
    }

    /**
     * Lists and search: one engine at a time (no race), in the caller's [order] with resting
     * engines moved last. Blocking.
     */
    fun <T> firstBlocking(order: List<K>, verdictOf: (Throwable) -> Verdict, attempt: (K) -> T): T {
        if (order.isEmpty()) throw IOException("No video engine is turned on (Settings → Video engines)")
        val (ready, resting) = order.partition { book.allows(it) }
        var first: Exception? = null
        for (k in ready + resting.sortedBy { book.restingUntil(it) }) {
            book.started(k)
            val t0 = now()
            try {
                return attempt(k).also { book.record(k, Verdict.OK, now() - t0) }
            } catch (e: Exception) {
                if (e is InterruptedException) throw e
                book.record(k, verdictOf(e), error = e.message ?: e.javaClass.simpleName)
                if (first == null) first = e else first.addSuppressed(e)
            }
        }
        throw first ?: IOException("No engine answered")
    }

    private fun now() = System.nanoTime() / 1_000_000
}

/** Plain words for Settings → Video engines. */
object EngineWords {
    fun health(h: EngineHealth, now: Long): String {
        val total = h.okWeight + h.failWeight
        if (h.openUntil > now) {
            val mins = ((h.openUntil - now + 59_999) / 60_000).coerceAtLeast(1)
            return "Resting after several failures · tries again in $mins min"
        }
        if (total < 0.5) return "Not used yet"
        val rate = h.okWeight / total
        val speed = if (h.latencyMs > 0) " · usually answers in ${seconds(h.latencyMs)}" else ""
        return when {
            rate >= 0.85 -> "Working well$speed"
            rate >= 0.5 -> "Working, with some failures lately$speed"
            else -> "Often failing lately, tried after the others"
        }
    }

    fun seconds(ms: Long): String =
        if (ms < 1_000) "under a second" else "%.1f s".format(java.util.Locale.US, ms / 1000.0)
}
