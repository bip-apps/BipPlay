package app.bipplay.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The BipPlay engine's manners towards YouTube: spacing, pausing on 429 / errors, caching. */
class PolitenessTest {
    private var now = 1_000_000L
    private val slept = mutableListOf<Long>()
    private val polite = Politeness(minGapMs = 250, clock = { now }, sleep = { slept += it; now += it })

    @Test fun requestsAreSpacedOut() {
        repeat(3) { polite.call { polite.onStatus(200) } }
        assertEquals(listOf(250L, 250L), slept)
    }

    @Test fun tooManyRequestsPausesAndBacksOff() {
        polite.call { polite.onStatus(429) }
        assertThrows(Politeness.SlowDown::class.java) { polite.call { "never" } }
        assertEquals(now + 60_000, polite.pausedUntil)
        now += 60_000
        polite.call { polite.onStatus(429) } // again: twice as long
        assertEquals(now + 120_000, polite.pausedUntil)
        now += 120_000
        polite.call { polite.onStatus(200) } // fine again: the next 429 starts over at a minute
        polite.call { polite.onStatus(429) }
        assertEquals(now + 60_000, polite.pausedUntil)
    }

    @Test fun retryAfterIsHonoured() {
        polite.call { polite.onStatus(429, "300") }
        assertEquals(now + 300_000, polite.pausedUntil)
    }

    @Test fun serverErrorsPauseBriefly() {
        polite.call { polite.onStatus(503) }
        assertEquals(now + 5_000, polite.pausedUntil)
        now += 5_000
        polite.call { polite.onStatus(500) }
        assertEquals(now + 10_000, polite.pausedUntil)
    }

    @Test fun notFoundDoesNotPause() {
        polite.call { polite.onStatus(404) }
        assertEquals(0, polite.pausedUntil)
    }

    @Test fun engineRulesCanOnlyMakeItMorePolite() {
        polite.tune(gapMs = 1_000, parallel = 1)
        assertEquals(1_000L, polite.spacingMs)
        repeat(2) { polite.call { polite.onStatus(200) } }
        assertEquals(listOf(1_000L), slept)
        polite.tune(gapMs = 10, parallel = 9) // below the floor / above the max: clamped
        assertEquals(250L, polite.spacingMs)
        polite.tune(gapMs = 10_000_000, parallel = 2)
        assertEquals(SafeBounds.MAX_GAP_MS, polite.spacingMs)
    }

    @Test fun oneAtATimeWhenTheRulesSaySo() {
        val p = Politeness(minGapMs = 0, maxParallel = 2, clock = { now }, sleep = {})
        p.tune(gapMs = 0, parallel = 1)
        val inside = java.util.concurrent.atomic.AtomicInteger()
        var most = 0
        val threads = (1..4).map {
            Thread { p.call { val n = inside.incrementAndGet(); synchronized(this) { most = maxOf(most, n) }; Thread.sleep(20); inside.decrementAndGet() } }
        }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(1, most)
    }

    @Test fun cacheExpires() {
        var t = 0L
        val cache = TtlCache<String, String>(ttlMs = 1_000, maxEntries = 2, clock = { t })
        cache.put("a", "1")
        assertEquals("1", cache.get("a"))
        t = 1_001
        assertNull(cache.get("a"))
        cache.put("a", "1"); cache.put("b", "2"); cache.put("c", "3")
        assertNull(cache.get("a"), "oldest dropped past the size limit")
        assertEquals("3", cache.get("c"))
    }
}
