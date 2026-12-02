package app.bipplay.engine

import app.bipplay.data.HealthBook
import app.bipplay.data.Verdict
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/**
 * The BipPlay engine's ways in, tried in the engine rules' order (sub-routes of the BipPlay engine in
 * the router). Plain Kotlin, unit-tested with fakes.
 *
 * - Ways switched off by the rules are never used; a way that keeps failing rests ([HealthBook]'s
 *   circuit breaker: [PackPoliteness.wayTripAfter] failures in a row) and is skipped meanwhile.
 * - At most [PackPoliteness.maxWaysPerVideo] ways for one video, one after the other (never at once).
 * - Stops at once when YouTube asked to slow down ([Politeness.SlowDown]: no more requests now) or the
 *   video needs the viewer's confirmation first ([ViewerDiscretionRequired]).
 */
object WaysIn {
    fun <T> tryInOrder(
        ways: List<WayIn>,
        book: HealthBook<String>,
        maxTries: Int,
        clock: () -> Long = System::currentTimeMillis,
        attempt: (WayIn) -> T,
    ): T {
        val enabled = ways.filter { it.enabled }
        if (enabled.isEmpty()) throw BipPlayEngine.EngineException("No way in is turned on (engine rules)")
        val ready = enabled.filter { book.allows(it.id) }
        if (ready.isEmpty()) throw BipPlayEngine.EngineException("Every way in is resting after failures")
        val errors = mutableListOf<String>()
        var notFound = 0
        var tried = 0
        for (way in ready.take(maxTries.coerceIn(1, SafeBounds.MAX_WAYS_PER_VIDEO))) {
            book.started(way.id)
            tried++
            val t0 = clock()
            try {
                return attempt(way).also { book.record(way.id, Verdict.OK, clock() - t0) }
            } catch (e: ViewerDiscretionRequired) {
                throw e // ask the viewer first; no other way is tried
            } catch (e: Politeness.SlowDown) {
                throw e // paused: not this way's fault, and no more requests now
            } catch (e: BipPlayEngine.NotFound) {
                notFound++
                book.record(way.id, Verdict.NEUTRAL)
                errors += "${way.label}: ${e.message}"
            } catch (e: InterruptedIOException) {
                if (e !is SocketTimeoutException) throw e // cancelled by the router: not a failure
                book.record(way.id, Verdict.FAILED, error = e.message ?: "timeout")
                errors += "${way.label}: timeout"
            } catch (e: IOException) {
                book.record(way.id, Verdict.FAILED, error = e.message ?: e.javaClass.simpleName)
                errors += "${way.label}: ${e.message}"
            }
        }
        if (notFound == tried) throw BipPlayEngine.NotFound(errors.joinToString("; "))
        throw BipPlayEngine.EngineException(errors.joinToString("; "))
    }
}
