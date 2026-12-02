package app.bipplay.engine

import app.bipplay.data.HealthBook
import app.bipplay.data.RouterConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InterruptedIOException

/** The BipPlay engine's ways in: order, failover, resting ways skipped, limits; and the viewer-discretion gate. */
class WaysInTest {
    private var now = 1_000_000L
    private fun way(id: String, enabled: Boolean = true) =
        WayIn(id, id.uppercase(), BuiltInClients.visionos.copy(key = id), setOf(Accept.DIRECT), enabled)

    private val ways = listOf(way("a"), way("b"), way("c"))
    private val book = HealthBook(ways.map { it.id }, RouterConfig(tripAfter = 2, cooldownMs = 60_000), clock = { now })

    @Test fun firstWayThatAnswersWins() {
        val tried = mutableListOf<String>()
        val r = WaysIn.tryInOrder(ways, book, maxTries = 3, clock = { now }) { w ->
            tried += w.id
            if (w.id == "a") throw BipPlayEngine.EngineException("no plain links") else "ok via ${w.id}"
        }
        assertEquals("ok via b", r)
        assertEquals(listOf("a", "b"), tried) // in the rules' order, one at a time, c never asked
        assertEquals(1, book.snapshot("a").consecutiveFailures)
        assertTrue(book.snapshot("b").okWeight > 0)
    }

    @Test fun aWayThatKeepsFailingRestsAndIsSkipped() {
        repeat(2) {
            WaysIn.tryInOrder(ways, book, maxTries = 2, clock = { now }) { w ->
                if (w.id == "a") throw IOException("HTTP 400") else "ok"
            }
        }
        assertTrue(book.isResting("a"))
        val tried = mutableListOf<String>()
        WaysIn.tryInOrder(ways, book, maxTries = 2, clock = { now }) { w -> tried += w.id; "ok" }
        assertEquals(listOf("b"), tried)
        now += 61_000 // rested: gets its trial again
        tried.clear()
        WaysIn.tryInOrder(ways, book, maxTries = 2, clock = { now }) { w -> tried += w.id; "ok" }
        assertEquals(listOf("a"), tried)
        assertFalse(book.isResting("a"))
    }

    @Test fun neverMoreWaysThanAllowed() {
        val tried = mutableListOf<String>()
        val e = assertThrows(BipPlayEngine.EngineException::class.java) {
            WaysIn.tryInOrder(ways, book, maxTries = 2, clock = { now }) { w -> tried += w.id; throw IOException("down") }
        }
        assertEquals(listOf("a", "b"), tried)
        assertTrue(e.message!!.contains("A: down"))
        // A pack can't raise the limit past the safe bound.
        tried.clear()
        runCatching { WaysIn.tryInOrder(ways + way("d") + way("e"), HealthBook(listOf("a", "b", "c", "d", "e")), 99) { w -> tried += w.id; throw IOException("x") } }
        assertEquals(SafeBounds.MAX_WAYS_PER_VIDEO, tried.size)
    }

    @Test fun killSwitchedWaysAreNeverUsed() {
        val tried = mutableListOf<String>()
        WaysIn.tryInOrder(listOf(way("a", enabled = false), way("b")), book, 3) { w -> tried += w.id; "ok" }
        assertEquals(listOf("b"), tried)
        assertThrows(BipPlayEngine.EngineException::class.java) {
            WaysIn.tryInOrder(listOf(way("a", enabled = false)), book, 3) { "never" }
        }
    }

    @Test fun stopsAtOnceWhenAskedToSlowDownOrToAskTheViewer() {
        val tried = mutableListOf<String>()
        assertThrows(Politeness.SlowDown::class.java) {
            WaysIn.tryInOrder(ways, book, 3) { w -> tried += w.id; throw Politeness.SlowDown("429") }
        }
        assertThrows(ViewerDiscretionRequired::class.java) {
            WaysIn.tryInOrder(ways, book, 3) { w -> tried += w.id; throw ViewerDiscretionRequired("abc") }
        }
        assertEquals(listOf("a", "a"), tried)
        assertEquals(0, book.snapshot("a").consecutiveFailures) // neither counts against the way
    }

    @Test fun removedVideoIsNotTheWaysFault() {
        assertThrows(BipPlayEngine.NotFound::class.java) {
            WaysIn.tryInOrder(ways, book, 2) { throw BipPlayEngine.NotFound("This video is unavailable") }
        }
        assertEquals(0, book.snapshot("a").consecutiveFailures)
    }

    @Test fun cancelledByTheRouterIsNotAFailure() {
        assertThrows(InterruptedIOException::class.java) {
            WaysIn.tryInOrder(ways, book, 2) { throw InterruptedIOException("cancelled") }
        }
        assertEquals(0, book.snapshot("a").consecutiveFailures)
    }

    // ---- viewer discretion (owner decision 2026-12-02)

    private val gate = DiscretionGate(clock = { now })

    @Test fun grownUpsAreAskedFirstThenConfirmedForThatVideoOnly() {
        assertFalse(gate.sendsConfirmation("v1", isKid = false, askFirst = true))
        val e = gate.onCheckRequired("v1", isKid = false, sentConfirmation = false, reason = "may be inappropriate")
        assertTrue(e is ViewerDiscretionRequired && e.videoId == "v1")
        gate.confirm("v1") // the viewer chose Play
        assertTrue(gate.sendsConfirmation("v1", isKid = false, askFirst = true))
        assertFalse(gate.sendsConfirmation("v2", isKid = false, askFirst = true))
        // Confirmed and still refused: not a question for the viewer any more.
        assertFalse(gate.onCheckRequired("v1", false, sentConfirmation = true, reason = "x") is ViewerDiscretionRequired)
        now += 13 * 60 * 60 * 1000L // forgotten after 12 hours
        assertFalse(gate.sendsConfirmation("v1", isKid = false, askFirst = true))
    }

    @Test fun withAskingOffGrownUpsConfirmAsBefore() {
        assertTrue(gate.sendsConfirmation("v1", isKid = false, askFirst = false))
    }

    @Test fun kidsAreNeverConfirmedAndTheVideoIsRefused() {
        gate.confirm("v1")
        assertFalse(gate.sendsConfirmation("v1", isKid = true, askFirst = false))
        assertFalse(gate.sendsConfirmation("v1", isKid = true, askFirst = true))
        val e = gate.onCheckRequired("v1", isKid = true, sentConfirmation = false, reason = "x")
        assertTrue(e is BipPlayEngine.NotFound)
    }
}
