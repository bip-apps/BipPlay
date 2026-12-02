package app.bipplay.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** The engine router with fake engines: ordering, decay, circuit breaker, failover, concurrency. */
class EngineRouterTest {
    private enum class E { A, B, C }

    private class Clock(var now: Long = 1_000_000L) { fun get() = now }

    private val clock = Clock()
    private val config = RouterConfig(
        halfLifeMs = 60_000, tripAfter = 3, cooldownMs = 10_000, maxCooldownMs = 40_000, probeGraceMs = 5_000,
        hedgeDefaultMs = 100, hedgeMinMs = 50, hedgeMaxMs = 200, maxConcurrent = 2,
    )
    private val book = HealthBook(E.entries, config, clock::get)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val router = EngineRouter(book, listOf(E.A, E.B, E.C), scope)

    /** A fake engine: answers after [ms], or fails; counts how many run at once. */
    private class Fakes {
        val running = AtomicInteger()
        val maxRunning = AtomicInteger()
        val calls = mutableListOf<E>()
        val behaviour = mutableMapOf<E, Pair<Long, Boolean>>() // delay, ok

        suspend fun call(e: E): String {
            synchronized(calls) { calls += e }
            val now = running.incrementAndGet()
            maxRunning.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            try {
                val (ms, ok) = behaviour[e] ?: (10L to true)
                delay(ms)
                if (!ok) throw IOException("$e broke")
                return "from $e"
            } finally {
                running.decrementAndGet()
            }
        }
    }

    private fun timeouts(ms: Long = 2_000): (E) -> Long = { ms }

    // ------------------------------------------------------------------ ordering

    @Test fun defaultOrderWithoutHistory() {
        assertEquals(listOf(E.A, E.B, E.C), router.order(E.entries))
    }

    @Test fun healthierEngineGoesFirst() {
        repeat(4) { book.record(E.A, Verdict.FAILED) ; book.record(E.A, Verdict.OK, 100) }
        repeat(4) { book.record(E.B, Verdict.OK, 100) }
        assertEquals(E.B, router.order(E.entries).first())
    }

    @Test fun fasterEngineWinsATie() {
        repeat(5) { book.record(E.A, Verdict.OK, 3_000) }
        repeat(5) { book.record(E.B, Verdict.OK, 300) }
        assertEquals(listOf(E.B, E.A, E.C), router.order(E.entries))
    }

    @Test fun hintsPreferredFirstAndLast() {
        repeat(5) { book.record(E.C, Verdict.OK, 100) }
        assertEquals(E.C, router.order(E.entries).first())
        assertEquals(listOf(E.A, E.B, E.C), router.order(E.entries, RouteHints(last = E.C)).let { listOf(it[0], it[1], it[2]) })
        assertEquals(E.B, router.order(E.entries, RouteHints(first = E.B)).first())
        // The user's choice beats everything.
        assertEquals(E.A, router.order(E.entries, RouteHints(preferred = E.A, first = E.B)).first())
        // An excluded / disabled engine is never added back.
        assertEquals(listOf(E.B, E.C), router.order(listOf(E.B, E.C), RouteHints(preferred = E.A)).sorted())
    }

    @Test fun avoidedEnginesGoLastButStay() {
        val order = router.order(E.entries, RouteHints(avoid = { it == E.A }))
        assertEquals(E.A, order.last())
        assertEquals(3, order.size)
    }

    // ------------------------------------------------------------------ decay

    @Test fun oldResultsFadeAway() {
        repeat(10) { book.record(E.A, Verdict.FAILED) }
        book.reset() // circuit and all
        repeat(10) { book.record(E.A, Verdict.FAILED) }
        val fresh = book.score(E.A)
        clock.now += 60_000L * 10 // ten half-lives
        val later = book.score(E.A)
        assertTrue(fresh < 0.2, "fresh failures weigh: $fresh")
        assertTrue(later > 0.45, "old failures fade towards unknown (0.5): $later")
        assertTrue(book.evidence(E.A) < 0.1)
    }

    @Test fun unknownEngineScoresHalf() {
        assertEquals(0.5, book.score(E.B), 1e-9)
    }

    @Test fun latencyIsAMovingAverage() {
        book.record(E.A, Verdict.OK, 1_000)
        book.record(E.A, Verdict.OK, 2_000)
        assertEquals(1_300, book.latencyMs(E.A))
        book.record(E.A, Verdict.OK, 0) // unknown time (e.g. a home copy) doesn't change it
        assertEquals(1_300, book.latencyMs(E.A))
    }

    @Test fun neutralOutcomesDontCount() {
        repeat(5) { book.record(E.A, Verdict.NEUTRAL) }
        assertEquals(0.5, book.score(E.A), 1e-9)
        assertFalse(book.isResting(E.A))
    }

    // ------------------------------------------------------------------ circuit breaker

    @Test fun circuitOpensAfterRepeatedFailuresAndReprobes() {
        repeat(2) { book.record(E.A, Verdict.FAILED) }
        assertTrue(book.allows(E.A))
        book.record(E.A, Verdict.FAILED)
        assertTrue(book.isResting(E.A))
        assertFalse(book.allows(E.A))
        assertEquals(listOf(E.B, E.C, E.A), router.order(E.entries)) // resting: last, never dropped

        clock.now += 10_000 // cooldown over: one trial
        assertTrue(book.allows(E.A))
        book.started(E.A)
        assertFalse(book.allows(E.A), "only one trial at a time")

        book.record(E.A, Verdict.FAILED) // trial failed: rests again, twice as long
        assertEquals(clock.now + 20_000, book.restingUntil(E.A))
        clock.now += 20_000
        book.record(E.A, Verdict.OK, 100) // trial worked: closed again
        assertFalse(book.isResting(E.A))
        assertTrue(book.allows(E.A))
        assertEquals(0, book.snapshot(E.A).trips)
    }

    @Test fun cooldownIsCapped() {
        repeat(3 + 10) { book.record(E.A, Verdict.FAILED) }
        assertTrue(book.restingUntil(E.A) - clock.now <= config.maxCooldownMs)
    }

    @Test fun resetForgetsEverything() {
        repeat(5) { book.record(E.A, Verdict.FAILED, error = "x") }
        book.reset(E.A)
        assertEquals(0.5, book.score(E.A), 1e-9)
        assertFalse(book.isResting(E.A))
        assertNull(book.snapshot(E.A).lastError)
    }

    @Test fun savesAndLoadsWithoutLinks() {
        book.record(E.A, Verdict.OK, 700)
        repeat(3) { book.record(E.B, Verdict.FAILED, error = "HTTP 403 for https://rr1.googlevideo.com/videoplayback?id=xyz\tnext") }
        val text = book.encode { it.name }
        assertFalse("googlevideo" in text, "no links are stored")
        val copy = HealthBook(E.entries, config, clock::get)
        copy.decode(text) { it.name }
        assertEquals(book.score(E.A), copy.score(E.A), 1e-9)
        assertEquals(700, copy.latencyMs(E.A))
        assertTrue(copy.isResting(E.B))
        assertEquals("HTTP 403 for <link> next", copy.snapshot(E.B).lastError)
        copy.decode("garbage\nA\tnot-a-number") { it.name } // ignored, no crash
    }

    // ------------------------------------------------------------------ failover and racing

    @Test fun firstEngineAnswers() = runBlocking {
        val f = Fakes()
        val r = router.run(listOf(E.A, E.B, E.C), timeoutMs = timeouts()) { f.call(it) }
        assertEquals("from A", r.value)
        assertFalse(r.failedOver)
        assertEquals(listOf(E.A), f.calls)
        assertTrue(book.score(E.A) > 0.5)
    }

    @Test fun failsOverToTheNextEngine() = runBlocking {
        val f = Fakes().apply { behaviour[E.A] = 5L to false }
        val r = router.run(listOf(E.A, E.B, E.C), timeoutMs = timeouts()) { f.call(it) }
        assertEquals(E.B, r.engine)
        assertTrue(r.failedOver)
        assertTrue(book.score(E.A) < 0.5)
    }

    @Test fun slowFirstEngineStartsASecondOneOnce() = runBlocking {
        val f = Fakes().apply {
            behaviour[E.A] = 1_000L to true // slow
            behaviour[E.B] = 20L to true
        }
        val r = router.run(listOf(E.A, E.B, E.C), timeoutMs = timeouts()) { f.call(it) }
        assertEquals(E.B, r.engine)
        assertFalse(r.failedOver, "slower, not broken: nothing to tell the user")
        assertEquals(listOf(E.A, E.B), f.calls)
    }

    @Test fun noRaceWhenHedgingIsOff() = runBlocking {
        val f = Fakes().apply { behaviour[E.A] = 300L to true }
        val r = router.run(listOf(E.A, E.B), hedge = false, timeoutMs = timeouts()) { f.call(it) }
        assertEquals(E.A, r.engine)
        assertEquals(listOf(E.A), f.calls)
    }

    @Test fun timeoutCountsAsFailureAndMovesOn() = runBlocking {
        val f = Fakes().apply {
            behaviour[E.A] = 5_000L to true // hangs
            behaviour[E.B] = 400L to false
            behaviour[E.C] = 10L to true
        }
        val r = router.run(listOf(E.A, E.B, E.C), timeoutMs = { if (it == E.A) 300 else 2_000 }) { f.call(it) }
        assertEquals(E.C, r.engine)
        assertTrue(r.failedOver)
        assertEquals(1, book.snapshot(E.A).consecutiveFailures, "the hang counted")
        assertEquals(1, book.snapshot(E.B).consecutiveFailures)
    }

    @Test fun neverMoreThanTwoAtOnce() = runBlocking {
        val f = Fakes().apply {
            behaviour[E.A] = 400L to false
            behaviour[E.B] = 400L to false
            behaviour[E.C] = 400L to false
        }
        assertThrows(IOException::class.java) {
            runBlocking { router.run(listOf(E.A, E.B, E.C), timeoutMs = timeouts()) { f.call(it) } }
        }
        assertTrue(f.maxRunning.get() <= 2, "max concurrent: ${f.maxRunning.get()}")
        assertEquals(3, f.calls.size)
    }

    @Test fun neverMoreThanTwoEvenWhenAllAreSlow() = runBlocking {
        val f = Fakes().apply { E.entries.forEach { behaviour[it] = 2_000L to true } }
        router.run(listOf(E.A, E.B, E.C), timeoutMs = timeouts(5_000)) { f.call(it) }
        assertEquals(2, f.maxRunning.get())
        assertEquals(listOf(E.A, E.B), f.calls, "only the top two race")
    }

    @Test fun neutralFailuresDontHurtButStillFailOver() = runBlocking {
        val f = Fakes().apply { behaviour[E.A] = 5L to false }
        val r = router.run(listOf(E.A, E.B), timeoutMs = timeouts(), verdictOf = { Verdict.NEUTRAL }) { f.call(it) }
        assertEquals(E.B, r.engine)
        assertFalse(r.failedOver)
        assertEquals(0.5, book.score(E.A), 1e-9)
    }

    @Test fun allFailThrowsTheMostUsefulError() {
        class Private : IOException("This video is private")
        val e = assertThrows(IOException::class.java) {
            runBlocking {
                router.run(listOf(E.A, E.B), timeoutMs = timeouts(), preferError = { it is Private }) { k ->
                    if (k == E.B) throw Private() else throw IOException("A broke")
                }
            }
        }
        assertTrue(e is Private)
        assertEquals(1, e.suppressed.size)
    }

    @Test fun aStopErrorEndsTheLookupWithoutFailover() {
        // E.g. the viewer must confirm first: no other engine may play the video meanwhile.
        class AskFirst : IOException("ask first")
        val calls = mutableListOf<E>()
        assertThrows(AskFirst::class.java) {
            runBlocking {
                router.run(listOf(E.A, E.B, E.C), hedge = false, timeoutMs = timeouts(), stopOn = { it is AskFirst }) { e ->
                    synchronized(calls) { calls += e }
                    if (e == E.A) throw AskFirst() else "from $e"
                }
            }
        }
        assertEquals(listOf(E.A), calls)
    }

    @Test fun nothingToTry() {
        assertThrows(IOException::class.java) { runBlocking { router.run<String>(emptyList(), timeoutMs = timeouts()) { "x" } } }
    }

    @Test fun hedgeDelayFollowsTypicalSpeed() {
        assertEquals(100, router.hedgeDelayMs(E.A)) // unknown: default
        book.record(E.A, Verdict.OK, 10)
        assertEquals(50, router.hedgeDelayMs(E.A)) // clamped to the minimum
        book.reset(); book.record(E.A, Verdict.OK, 1_000)
        assertEquals(200, router.hedgeDelayMs(E.A)) // clamped to the maximum
    }

    // ------------------------------------------------------------------ lists (one at a time)

    @Test fun listsSkipRestingEnginesFirst() {
        repeat(3) { book.record(E.A, Verdict.FAILED) }
        val calls = mutableListOf<E>()
        val v = router.firstBlocking(listOf(E.A, E.B), { Verdict.FAILED }) { calls += it; "ok $it" }
        assertEquals("ok B", v)
        assertEquals(listOf(E.B), calls)
    }

    @Test fun listsFallBackInOrder() {
        val v = router.firstBlocking(listOf(E.A, E.B, E.C), { Verdict.FAILED }) {
            if (it == E.A) throw IOException("down") else "ok $it"
        }
        assertEquals("ok B", v)
        assertEquals(1, book.snapshot(E.A).consecutiveFailures)
    }

    // ------------------------------------------------------------------ words

    @Test fun plainWords() {
        val now = clock.now
        assertEquals("Not used yet", EngineWords.health(EngineHealth(), now))
        val good = EngineHealth().apply { okWeight = 9.0; failWeight = 1.0; latencyMs = 1_250 }
        assertEquals("Working well · usually answers in 1.3 s", EngineWords.health(good, now))
        val meh = EngineHealth().apply { okWeight = 6.0; failWeight = 4.0 }
        assertEquals("Working, with some failures lately", EngineWords.health(meh, now))
        val bad = EngineHealth().apply { okWeight = 1.0; failWeight = 9.0 }
        assertEquals("Often failing lately, tried after the others", EngineWords.health(bad, now))
        val resting = EngineHealth().apply { openUntil = now + 90_000 }
        assertEquals("Resting after several failures · tries again in 2 min", EngineWords.health(resting, now))
    }
}
