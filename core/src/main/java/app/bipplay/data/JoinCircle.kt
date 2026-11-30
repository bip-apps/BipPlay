package app.bipplay.data

import java.io.IOException

/**
 * "Join a circle": connecting this phone to a family's home server with one scan or a typed code.
 *
 * Two kinds of codes lead there, and BipPlay tells them apart by their shape:
 * - a **pairing code** (8 letters/digits like `K7QF-M2XD`, 10 minutes, from "Connect another device"),
 *   traded for the token by [Pairing];
 * - an **invite code** (16 to 64 letters, digits, - and _, 7 days, from a parent's "Invite someone"),
 *   redeemed by [FamilyInvite], which also opens the invited profile.
 * A whole link (`bipplay://invite?…`, `bipplay://pair?…`, `https://<server>/pair#c=…`) works too.
 * Nothing is joined without the user's OK: the result goes to [Pairing.pending] or
 * [FamilyInvite.offered], and their "Join the circle at …?" dialogs ask first.
 */
object JoinCircle {
    enum class Kind { PAIRING, INVITE, LINK, UNKNOWN }

    /** What a typed code is (pure; no network). */
    fun kindOf(code: String): Kind {
        val c = code.trim()
        return when {
            c.isEmpty() -> Kind.UNKNOWN
            FamilyInvite.parse(c) != null || Pairing.parse(c) != null -> Kind.LINK
            Pairing.looksLikeCode(c) -> Kind.PAIRING
            FamilyInvite.looksLikeCode(c) -> Kind.INVITE
            else -> Kind.UNKNOWN
        }
    }

    /** A scanned QR code or an opened link: true when it was one (now waiting for the user's OK). */
    fun offerLink(text: String?): Boolean {
        FamilyInvite.parse(text)?.let { FamilyInvite.offered.value = it; return true }
        Pairing.parse(text)?.let { Pairing.pending.value = it; return true }
        return false
    }

    /**
     * A typed server address and code, turned into an offer waiting for the user's OK. Blocking (a bare
     * home address asks the server its name: call off the main thread). Throws IOException with a
     * message to show when the address or the code can't work.
     */
    fun offerTyped(address: String, code: String) {
        val kind = kindOf(code)
        if (kind == Kind.LINK) { offerLink(code.trim()); return }
        if (kind == Kind.UNKNOWN) {
            throw IOException("This code doesn't look right: use the 8-letter code under a QR code, or the invite code")
        }
        val target = Pairing.resolveAddress(address)
        when (kind) {
            Kind.PAIRING -> Pairing.pending.value =
                Pairing.Offer(target.server, Pairing.normalize(code), target.lan, target.fingerprint)
            else -> FamilyInvite.offered.value =
                FamilyInvite.Pending(target.server, code.trim(), target.lan, fingerprint = target.fingerprint)
        }
    }
}
