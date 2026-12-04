package app.bipplay.data

import app.bipplay.data.ParentPolicy.Decision
import app.bipplay.data.ParentPolicy.Method
import app.bipplay.data.ParentPolicy.Mode
import app.bipplay.data.ParentPolicy.Risk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When the parent PIN is asked: risk x profile x device x session; session end; wrong-PIN waits. */
class ParentPolicyTest {
    private fun s(
        kid: Boolean = false, guest: Boolean = false, parentPhone: Boolean = true, mode: Mode = Mode.SMART,
        session: Boolean = false, stored: Boolean = parentPhone, bioWanted: Boolean = true, bio: Boolean = true,
        pinSet: Boolean = true, shared: Boolean = false, strong: Boolean = false,
    ) = ParentPolicy.Situation(pinSet, kid, guest, parentPhone, mode, session, stored, bioWanted, bio,
        strongBiometricAvailable = strong, sharedDevice = shared)

    private val askPin = Decision.Ask(Method.PIN)
    private val askBio = Decision.Ask(Method.BIOMETRIC)

    @Test fun lowNeedsNothingOnAParentsPhone() {
        assertEquals(Decision.Allow, ParentPolicy.decide(Risk.LOW, s()))
    }

    @Test fun lowAsksOnAnotherPhoneUntilASession() {
        assertEquals(askPin, ParentPolicy.decide(Risk.LOW, s(parentPhone = false)))
        assertEquals(Decision.Allow, ParentPolicy.decide(Risk.LOW, s(parentPhone = false, session = true)))
    }

    @Test fun mediumOncePerSession() {
        assertEquals(askBio, ParentPolicy.decide(Risk.MEDIUM, s()))
        assertEquals(Decision.Allow, ParentPolicy.decide(Risk.MEDIUM, s(session = true)))
        assertEquals(askPin, ParentPolicy.decide(Risk.MEDIUM, s(parentPhone = false)))
    }

    @Test fun highAlwaysAsks() {
        assertEquals(askBio, ParentPolicy.decide(Risk.HIGH, s(session = true)))
        assertEquals(askPin, ParentPolicy.decide(Risk.HIGH, s(parentPhone = false, session = true)))
    }

    @Test fun kidsAndGuestsAreAskedEveryTime() {
        Risk.entries.forEach { r ->
            assertEquals(askPin, ParentPolicy.decide(r, s(kid = true, session = true)))
            assertEquals(askPin, ParentPolicy.decide(r, s(guest = true, session = true)))
            assertEquals(askPin, ParentPolicy.decide(r, s(kid = true, pinSet = false)))
        }
    }

    @Test fun aParentsPhoneLentToAKidTakesTheParentsFingerprint() {
        val askFinger = Decision.Ask(Method.FINGERPRINT)
        Risk.entries.forEach { r ->
            assertEquals(askFinger, ParentPolicy.decide(r, s(kid = true, strong = true, session = true)))
            assertEquals(askFinger, ParentPolicy.decide(r, s(guest = true, strong = true)))
        }
        // Never the screen lock alone (a kid may know it), never on a kid's own phone or a TV.
        assertEquals(askPin, ParentPolicy.decide(Risk.HIGH, s(kid = true, strong = false, bio = true)))
        assertEquals(askPin, ParentPolicy.decide(Risk.HIGH, s(kid = true, strong = true, parentPhone = false)))
        assertEquals(askPin, ParentPolicy.decide(Risk.HIGH, s(kid = true, strong = true, shared = true)))
        assertEquals(askPin, ParentPolicy.decide(Risk.HIGH, s(kid = true, strong = true, bioWanted = false)))
        assertEquals(askPin, ParentPolicy.decide(Risk.HIGH, s(kid = true, strong = true, stored = false)))
    }

    @Test fun alwaysModeAsksEveryTime() {
        Risk.entries.forEach { r -> assertEquals(askBio, ParentPolicy.decide(r, s(mode = Mode.ALWAYS, session = true))) }
    }

    @Test fun sharedDevicesHaveNoSessionNorParentsPhone() {
        assertEquals(askPin, ParentPolicy.decide(Risk.MEDIUM, s(shared = true, session = true)))
        assertEquals(askPin, ParentPolicy.decide(Risk.LOW, s(shared = true, session = true)))
    }

    @Test fun noPinSetNothingToAskAGrownUp() {
        Risk.entries.forEach { r -> assertEquals(Decision.Allow, ParentPolicy.decide(r, s(pinSet = false, parentPhone = false))) }
    }

    @Test fun biometricFallsBackToThePin() {
        assertEquals(Method.BIOMETRIC, ParentPolicy.method(s()))
        assertEquals(Method.PIN, ParentPolicy.method(s(bio = false)))        // no sensor / no screen lock
        assertEquals(Method.PIN, ParentPolicy.method(s(bioWanted = false)))  // turned off in Settings
        assertEquals(Method.PIN, ParentPolicy.method(s(stored = false)))     // nothing to release
        assertEquals(Method.PIN, ParentPolicy.method(s(parentPhone = false)))
        assertEquals(Method.PIN, ParentPolicy.method(s(kid = true)))
    }

    @Test fun profileChangeRisk() {
        val sam = FamilyProfile("sam", "Sam", kind = "kid", dailyMinutes = 60, bedtimeFrom = "20:00", bedtimeTo = "07:00")
        assertEquals(Risk.LOW, ParentPolicy.profileChange(sam, sam.copy(color = "#fff"), newPin = false))
        assertEquals(Risk.MEDIUM, ParentPolicy.profileChange(sam, sam.copy(dailyMinutes = 90), newPin = false))
        assertEquals(Risk.MEDIUM, ParentPolicy.profileChange(sam, sam.copy(level = "older"), newPin = false))
        assertEquals(Risk.MEDIUM, ParentPolicy.profileChange(sam, sam.copy(bedtimeFrom = "21:00"), newPin = false))
        assertEquals(Risk.HIGH, ParentPolicy.profileChange(sam, sam.copy(dailyMinutes = 0), newPin = false))
        assertEquals(Risk.HIGH, ParentPolicy.profileChange(sam, sam.copy(bedtimeFrom = null, bedtimeTo = null), newPin = false))
        assertEquals(Risk.HIGH, ParentPolicy.profileChange(sam, sam.copy(kind = "adult"), newPin = false))
        assertEquals(Risk.HIGH, ParentPolicy.profileChange(sam, sam, newPin = true))
        val dad = FamilyProfile("dad", "Dad")
        assertEquals(Risk.LOW, ParentPolicy.profileChange(dad, dad.copy(name = "Papa"), newPin = false))
    }

    // ---------------------------------------------------------------- trusted session

    private class Clock(var t: Long = 1_000_000) { fun now() = t }

    @Test fun sessionLastsTenMinutes() {
        val c = Clock(); val session = TrustedSession(c::now)
        session.start("1234")
        c.t += TrustedSession.LENGTH_MS - 1
        assertTrue(session.active)
        assertEquals("1234", session.pin)
        c.t += 2
        assertFalse(session.active)
        assertNull(session.pin)
    }

    @Test fun screenOffEndsIt() {
        val session = TrustedSession(Clock()::now)
        session.start("1234"); session.screenOff()
        assertFalse(session.active)
    }

    @Test fun shortTripAwayKeepsItLongOneEndsIt() {
        val c = Clock(); val session = TrustedSession(c::now)
        session.start("1234")
        session.background(); c.t += 60_000; session.foreground()
        assertTrue(session.active)
        session.background(); c.t += TrustedSession.AWAY_MS + 1; session.foreground()
        assertFalse(session.active)
    }

    @Test fun aKidsProfileEndsIt() {
        val session = TrustedSession(Clock()::now)
        session.start("1234")
        session.profileOpened(kidOrGuest = false)
        assertTrue(session.active)
        session.profileOpened(kidOrGuest = true)
        assertFalse(session.active)
    }

    // ---------------------------------------------------------------- wrong PINs

    @Test fun fiveTriesThenAMinuteThenLonger() {
        val c = Clock(); val limit = PinRateLimit(c::now)
        repeat(4) { limit.failed() }
        assertEquals(0, limit.waitMs())
        limit.failed()
        assertEquals(60_000, limit.waitMs())
        assertEquals("Too many tries. Try again in 1 min.", limit.message())
        c.t += 60_000
        assertNull(limit.message())
        limit.failed()
        assertEquals(120_000, limit.waitMs())
        repeat(20) { limit.failed() }
        assertEquals(PinRateLimit.MAX_WAIT_MS, limit.waitMs())
    }

    @Test fun aRightPinStartsAgain() {
        val limit = PinRateLimit(Clock()::now)
        repeat(6) { limit.failed() }
        limit.succeeded()
        assertEquals(0, limit.waitMs())
        assertEquals(0, limit.failures)
    }
}
