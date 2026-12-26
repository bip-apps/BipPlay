package app.bipplay.data

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OfflinePinProofTest {
    private val scope = OfflinePinProof.digest("example household/example profile")
    private val epoch = OfflinePinProof.digest("revision one")
    private val now = 1_800_000_000_000L
    private val pin = "13572468"

    @Test fun correctPinOnlyAndNoRawPinStored() {
        val proof = OfflinePinProof.create(pin, scope, epoch, now)
        assertFalse(proof.split(':').contains(pin))
        assertEquals(OfflinePinProof.Verdict.MATCH, OfflinePinProof.verify(proof, pin, scope, epoch))
        assertEquals(OfflinePinProof.Verdict.WRONG, OfflinePinProof.verify(proof, "1111", scope, epoch))
    }

    @Test fun noTransplantOrChangedRevisionOrInvalidProof() {
        val proof = OfflinePinProof.create(pin, scope, epoch, now)
        for (v in listOf(
            OfflinePinProof.verify(proof, pin, OfflinePinProof.digest("other profile"), epoch),
            OfflinePinProof.verify(proof, pin, scope, OfflinePinProof.digest("new epoch")),
            OfflinePinProof.verify(null, pin, scope, epoch),
            OfflinePinProof.verify("corrupt", pin, scope, epoch),
        )) assertEquals(OfflinePinProof.Verdict.UNAVAILABLE, v)
    }

    @Test fun previouslyVerifiedPinDoesNotExpireWithTheCalendar() {
        // The legacy format contains an issue timestamp. Very old records still work if
        // their scope and last known server revision match; there is no current-time dependency.
        val old = OfflinePinProof.create(pin, scope, epoch, 1L)
        assertEquals(OfflinePinProof.Verdict.MATCH, OfflinePinProof.verify(old, pin, scope, epoch))
        assertEquals(OfflinePinProof.Verdict.WRONG, OfflinePinProof.verify(old, "1111", scope, epoch))
        assertEquals(OfflinePinProof.Verdict.UNAVAILABLE,
            OfflinePinProof.verify(old, pin, scope, OfflinePinProof.digest("changed PIN revision")))
    }

    @Test fun transportFailureIsNotAnAuthenticationFailure() {
        assertTrue(OfflinePinProof.transportUnavailable(ConnectException()))
        assertTrue(OfflinePinProof.transportUnavailable(SocketTimeoutException()))
        assertTrue(OfflinePinProof.transportUnavailable(UnknownHostException()))
        assertFalse(OfflinePinProof.transportUnavailable(SSLHandshakeException("certificate rejected")))
        assertFalse(OfflinePinProof.transportUnavailable(IOException("permission denied")))
    }
}
