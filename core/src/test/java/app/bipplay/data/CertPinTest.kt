package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Pure checks of the "Home Wi-Fi only" pinning: fingerprints and the links that carry them. */
class CertPinTest {
    // SHA-256 of the bytes "abc" (a well-known test vector), standing in for a certificate's DER bytes.
    private val abc = "abc".toByteArray()
    private val abcFp = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun fingerprintIsLowercaseHexSha256() = assertEquals(abcFp, CertPin.fingerprint(abc))

    @Test fun normalizeAcceptsColonsAndUppercase() {
        val colons = abcFp.uppercase().chunked(2).joinToString(":")
        assertEquals(abcFp, CertPin.normalize(colons))
        assertEquals(abcFp, CertPin.normalize(" $abcFp "))
    }

    @Test fun normalizeRefusesWrongLengthOrLetters() {
        assertNull(CertPin.normalize(abcFp.dropLast(1)))
        assertNull(CertPin.normalize(abcFp + "0"))
        assertNull(CertPin.normalize(abcFp.dropLast(1) + "g"))
        assertNull(CertPin.normalize(""))
        assertNull(CertPin.normalize(null))
    }

    @Test fun matchesOnlyTheExactCertificate() {
        assertTrue(CertPin.matches(abc, abcFp))
        assertTrue(CertPin.matches(abc, abcFp.uppercase()))
        assertFalse(CertPin.matches("abd".toByteArray(), abcFp))
        assertFalse(CertPin.matches(abc, abcFp.replaceRange(0, 1, "c")))
        assertFalse(CertPin.matches(abc, null))
        assertFalse(CertPin.matches(abc, "not a fingerprint"))
    }

    @Test fun pairingLinkWithFingerprint() {
        val offer = Pairing.parse("https://192.168.1.20:8443/pair#c=K7QFM2XD&fp=$abcFp")!!
        assertEquals("https://192.168.1.20:8443", offer.server)
        assertEquals("K7QFM2XD", offer.code)
        assertEquals(abcFp, offer.fingerprint)
        assertNull(offer.lan)
    }

    @Test fun pairingSchemeWithFingerprint() {
        val offer = Pairing.parse("bipplay://pair?s=https%3A%2F%2F192.168.1.20%3A8443&c=K7QF-M2XD&fp=$abcFp")!!
        assertEquals("https://192.168.1.20:8443", offer.server)
        assertEquals(abcFp, offer.fingerprint)
    }

    @Test fun pairingLinkWithoutFingerprintIsUnchanged() {
        val offer = Pairing.parse("https://box.tail1234.ts.net/pair#c=K7QFM2XD&l=192.168.1.20")!!
        assertNull(offer.fingerprint)
        assertEquals("192.168.1.20", offer.lan)
    }

    @Test fun pairingLinkWithBadFingerprintIsRefused() {
        assertNull(Pairing.parse("https://192.168.1.20:8443/pair#c=K7QFM2XD&fp=1234"))
        assertNull(Pairing.parse("http://192.168.1.20:8443/pair#c=K7QFM2XD&fp=$abcFp"))
    }

    @Test fun typedAddressWithFingerprint() {
        assertEquals("https://192.168.1.20:8443" to abcFp, Pairing.splitPinnedAddress("https://192.168.1.20:8443/#fp=$abcFp"))
        assertEquals("https://box.ts.net" to null, Pairing.splitPinnedAddress(" https://box.ts.net "))
        assertNull(Pairing.splitPinnedAddress("https://192.168.1.20:8443#fp=abc"))
    }

    @Test fun inviteWithFingerprint() {
        val code = "abcdefghijklmnop1234"
        val invite = FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2F192.168.1.20%3A8443&fp=$abcFp")!!
        assertEquals(abcFp, invite.fingerprint)
        assertNull(FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2F192.168.1.20%3A8443&fp=zz"))
    }
}
