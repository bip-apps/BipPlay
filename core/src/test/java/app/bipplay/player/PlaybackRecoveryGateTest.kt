package app.bipplay.player

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaybackRecoveryGateTest {
    @Test fun acceptsOnlyMatchingActivePlayback() {
        val gate = PlaybackRecoveryGate()
        val ticket = gate.ticket("profile-a", "video-a")
        assertTrue(gate.accepts(ticket, "profile-a", "video-a"))
        assertFalse(gate.accepts(ticket, "profile-b", "video-a"))
        assertFalse(gate.accepts(ticket, "profile-a", "video-b"))
        assertFalse(gate.accepts(ticket, "profile-a", null))
    }
    @Test fun reopeningSameMediaCannotAcceptOlderRecovery() {
        val gate = PlaybackRecoveryGate()
        val old = gate.ticket("profile-a", "video-a")
        gate.invalidate()
        assertFalse(gate.accepts(old, "profile-a", "video-a"))
        assertTrue(gate.accepts(gate.ticket("profile-a", "video-a"), "profile-a", "video-a"))
    }
}
