package app.bipplay.engine

import java.io.IOException
import java.util.concurrent.Semaphore
import kotlin.math.pow

/**
 * Good manners for the BipPlay engine's requests to YouTube (InnerTube API and RSS feeds).
 * Plain Kotlin, unit-tested.
 *
 * - At most [maxParallel] requests at a time, at least [minGapMs] apart.
 * - When YouTube answers 429 (too many requests) or a server error, the engine pauses: for the
 *   time YouTube asks (Retry-After), or 1, 2, 4… minutes (429) / 5, 10, 20… seconds (5xx), and
 *   fails fast with [SlowDown] meanwhile, so the router uses another engine instead.
 * - Stream links themselves (video bytes) are not gated here: playback fetches them in bounded
 *   chunks, like YouTube's own apps.
 */
class Politeness(
    /** The closest spacing ever used; engine rules ([tune]) can only make it wider. */
    private val minGapMs: Long = 250,
    /** The most requests ever at once; engine rules can only lower it. */
    private val maxParallel: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    /** Who asked us to slow down, in the error text ("YouTube", "the Internet Archive"...). */
    private val who: String = "YouTube",
) {
    class SlowDown(message: String) : IOException(message)

    private val permits = Semaphore(maxParallel)
    @Volatile private var gapMs = minGapMs
    /** Permits each request takes: maxParallel / allowed at once (so 2 = one at a time when the max is 2). */
    @Volatile private var weight = 1

    /**
     * Engine rules: wider spacing and / or fewer requests at once. Values outside the bounds this
     * object was built with are clamped: never closer than [minGapMs], never more than [maxParallel].
     */
    fun tune(gapMs: Long, parallel: Int) {
        this.gapMs = gapMs.coerceIn(minGapMs, maxOf(minGapMs, SafeBounds.MAX_GAP_MS))
        val p = parallel.coerceIn(1, maxParallel)
        weight = (maxParallel + p - 1) / p
    }

    val spacingMs: Long get() = gapMs
    private val lock = Any()
    private var nextSlotAt = 0L
    @Volatile var pausedUntil = 0L
        private set
    private var strikes429 = 0
    private var strikes5xx = 0

    /** Runs one request [block] politely; [block] must report the status with [onStatus]. */
    fun <T> call(block: () -> T): T {
        checkPause()
        val w = weight
        permits.acquire(w)
        try {
            val wait = synchronized(lock) {
                val now = clock()
                val at = maxOf(now, nextSlotAt)
                nextSlotAt = at + gapMs
                at - now
            }
            if (wait > 0) sleep(wait)
            checkPause()
            return block()
        } finally {
            permits.release(w)
        }
    }

    private fun checkPause() {
        val left = pausedUntil - clock()
        if (left > 0) throw SlowDown("$who asked BipPlay to slow down; pausing for ${(left + 999) / 1000} s")
    }

    /** The HTTP status of a finished request (and YouTube's Retry-After header, if any). */
    fun onStatus(code: Int, retryAfter: String? = null) = synchronized(lock) {
        val asked = retryAfter?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)?.coerceAtMost(HOUR)
        when {
            code == 429 -> {
                strikes429++
                pause(asked ?: (MINUTE * 2.0.pow(strikes429 - 1)).toLong().coerceAtMost(30 * MINUTE))
            }
            code in 500..599 -> {
                strikes5xx++
                pause(asked ?: (5_000 * 2.0.pow(strikes5xx - 1)).toLong().coerceAtMost(5 * MINUTE))
            }
            code in 200..399 -> {
                strikes429 = 0
                strikes5xx = 0
            }
        }
    }

    private fun pause(ms: Long) {
        pausedUntil = maxOf(pausedUntil, clock() + ms)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}

/** A small time-limited cache, so the same question isn't asked again within minutes. */
class TtlCache<K : Any, V : Any>(
    private val ttlMs: Long,
    private val maxEntries: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val map = LinkedHashMap<K, Pair<Long, V>>(16, 0.75f, true)

    fun get(key: K): V? = synchronized(map) {
        val hit = map[key] ?: return null
        if (clock() - hit.first > ttlMs) {
            map.remove(key)
            null
        } else {
            hit.second
        }
    }

    fun put(key: K, value: V) = synchronized(map) {
        map[key] = clock() to value
        while (map.size > maxEntries) map.remove(map.keys.first())
    }
}
