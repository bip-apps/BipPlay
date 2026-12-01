package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

/** "Join a circle": the invite links the home server builds, and telling typed codes apart. */
class JoinCircleTest {
    private val fp = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val code = "abc_DEF-123456789012345"   // the shape of the server's secrets.token_urlsafe(18)

    @Test fun parsesTheServersAppLink() {
        // Exactly what server/bipplay_server/invites.py app_link() builds (see test_invites.py).
        val p = FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2Fhome.example.ts.net")!!
        assertEquals("https://home.example.ts.net", p.server)
        assertEquals(code, p.code)
        assertEquals("home.example.ts.net", p.host)
        assertNull(p.lan); assertNull(p.fingerprint); assertNull(p.kidName)
    }

    @Test fun parsesAKidsInviteForAHomeWifiOnlyServer() {
        val p = FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2F192.168.1.20%3A8443&l=192.168.1.20" +
            "&fp=$fp&k=kid&n=Lina%20B&a=6")!!
        assertEquals("https://192.168.1.20:8443", p.server)
        assertEquals("192.168.1.20", p.lan)
        assertEquals(fp, p.fingerprint)
        assertEquals("Lina B", p.kidName)
        assertEquals(6, p.kidAge)
    }

    @Test fun refusesBrokenInvites() {
        assertNull(FamilyInvite.parse("bipplay://invite?c=$code&s=http%3A%2F%2Fhome.example"))          // not https
        assertNull(FamilyInvite.parse("bipplay://invite?c=short&s=https%3A%2F%2Fhome.example"))        // code too short
        assertNull(FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2Fhome.example&fp=abc")) // bad pin
    }

    @Test fun addsThePhonesPinOnlyWhenMissing() {
        val link = "bipplay://invite?c=$code&s=https%3A%2F%2F192.168.1.20%3A8443"
        assertEquals("$link&fp=$fp", FamilyInvite.withPin(link, fp))
        assertEquals("$link&fp=$fp", FamilyInvite.withPin("$link&fp=$fp", fp))
        assertEquals(link, FamilyInvite.withPin(link, null))
        assertEquals(fp, FamilyInvite.parse(FamilyInvite.withPin(link, fp.uppercase()))!!.fingerprint)
    }

    @Test fun tellsCodesApart() {
        assertEquals(JoinCircle.Kind.PAIRING, JoinCircle.kindOf("K7QF-M2XD"))
        assertEquals(JoinCircle.Kind.PAIRING, JoinCircle.kindOf(" k7qfm2xd "))
        assertEquals(JoinCircle.Kind.INVITE, JoinCircle.kindOf(code))
        assertEquals(JoinCircle.Kind.LINK, JoinCircle.kindOf("bipplay://invite?c=$code&s=https%3A%2F%2Fh.example"))
        assertEquals(JoinCircle.Kind.LINK, JoinCircle.kindOf("https://h.example/pair#c=K7QFM2XD"))
        assertEquals(JoinCircle.Kind.UNKNOWN, JoinCircle.kindOf("hello world"))
        assertEquals(JoinCircle.Kind.UNKNOWN, JoinCircle.kindOf("K7QF"))
        assertEquals(JoinCircle.Kind.UNKNOWN, JoinCircle.kindOf(""))
    }

    @Test fun typedAddresses() {
        assertEquals(Pairing.Target("https://home.example.ts.net", null, null),
            Pairing.resolveAddress("home.example.ts.net/"))
        assertEquals(Pairing.Target("https://home.example.ts.net:8474", null, null),
            Pairing.resolveAddress(" https://home.example.ts.net:8474 "))
        assertEquals(Pairing.Target("https://192.168.1.20:8443", null, fp),
            Pairing.resolveAddress("https://192.168.1.20:8443#fp=$fp"))
        assertThrows(IOException::class.java) { Pairing.resolveAddress("http://home.example.ts.net") }
        assertThrows(IOException::class.java) { Pairing.resolveAddress("https://192.168.1.20:8443#fp=abc") }
        assertThrows(IOException::class.java) { Pairing.resolveAddress("  ") }
    }

    @Test fun typedCodeOffersPairingOrInvite() {
        JoinCircle.offerTyped("https://home.example.ts.net", "k7qf-m2xd")
        assertEquals(Pairing.Offer("https://home.example.ts.net", "K7QFM2XD", null, null), Pairing.pending.value)
        Pairing.pending.value = null
        JoinCircle.offerTyped("https://192.168.1.20:8443#fp=$fp", " $code ")
        val invite = FamilyInvite.offered.value!!
        assertEquals("https://192.168.1.20:8443", invite.server)
        assertEquals(code, invite.code)
        assertEquals(fp, invite.fingerprint)
        FamilyInvite.offered.value = null
        assertThrows(IOException::class.java) { JoinCircle.offerTyped("https://home.example.ts.net", "nope") }
    }

    @Test fun readsTheFamilyPhotoAppsCircleInvitePage() {
        // BipPic's photos-and-videos QR code (server: family.py qr_link): BipPlay asks it for the video half.
        val page = JoinCircle.photoPage("https://photos.example.org/join/$code")!!
        assertEquals("https://photos.example.org", page.base)
        assertEquals(code, page.code)
        assertNull(page.fingerprint)
        val home = JoinCircle.photoPage("https://192.168.1.20:8443/join/$code#fp=${fp.uppercase()}")!!
        assertEquals("https://192.168.1.20:8443", home.base)
        assertEquals("192.168.1.20", home.host)
        assertEquals(fp, home.fingerprint)
        assertNull(JoinCircle.photoPage("https://192.168.1.20:8443/join/$code#fp=abc"))     // bad pin: refused
        assertNull(JoinCircle.photoPage("http://photos.example.org/join/$code"))              // not https
        assertNull(JoinCircle.photoPage("https://photos.example.org/join/bipplay/$code"))     // BipPlay's own page
        assertNull(JoinCircle.photoPage("https://photos.example.org/join/x"))                 // code too short
        assertEquals(JoinCircle.Kind.LINK, JoinCircle.kindOf("https://photos.example.org/join/$code"))
    }
}
