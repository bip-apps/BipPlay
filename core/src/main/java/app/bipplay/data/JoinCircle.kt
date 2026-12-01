package app.bipplay.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * "Join a circle": connecting this phone to a family's home server with one scan or a typed code.
 *
 * Two kinds of codes lead there, and BipPlay tells them apart by their shape:
 * - a **pairing code** (8 letters/digits like `K7QF-M2XD`, 10 minutes, from "Connect another device"),
 *   traded for the token by [Pairing];
 * - an **invite code** (16 to 64 letters, digits, - and _, 7 days, from a parent's "Invite someone"),
 *   redeemed by [FamilyInvite], which also opens the invited profile.
 * A whole link (`bipplay://invite?…`, `bipplay://pair?…`, `https://<server>/pair#c=…`) works too.
 * So does the family photo app's (BipPic) circle invite, one QR code for photos and videos:
 * `https://photos.example.org/join/<code>[#fp=<sha256>]`. BipPlay asks that page's server for the
 * video half (`GET /join/<code>/videos` -> this app's own `bipplay://invite?…` link); nothing is
 * offered when the invite has no video half, or it is used or expired.
 * Nothing is joined without the user's OK: the result goes to [Pairing.pending] or
 * [FamilyInvite.offered], and their "Join the circle at …?" dialogs ask first.
 */
object JoinCircle {
    enum class Kind { PAIRING, INVITE, LINK, UNKNOWN }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val PHOTO_CODE = Regex("^[A-Za-z0-9_-]{8,64}$")

    /** A BipPic circle invite page: where to ask ([base] = https://host[:port]), its code, its certificate pin. */
    data class PhotoPage(val base: String, val code: String, val fingerprint: String?) {
        val host: String get() = runCatching { URI(base).host }.getOrNull() ?: base
    }

    /** `https://<host>/join/<code>[#fp=<sha256>]` -> [PhotoPage], else null (pure; no network). */
    fun photoPage(text: String?): PhotoPage? {
        val uri = runCatching { URI(text?.trim().orEmpty()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrEmpty()) return null
        val segs = (uri.rawPath ?: "").trim('/').split('/')
        if (segs.size != 2 || segs[0] != "join" || !PHOTO_CODE.matches(segs[1])) return null
        // "#fp=<sha256>": a "Home Wi-Fi only" server. There but wrong: refused (never asked without its pin).
        val frag = uri.rawFragment
        val fp = if (frag.isNullOrEmpty()) null else {
            val raw = frag.split('&').firstOrNull { it.startsWith("fp=") }?.removePrefix("fp=") ?: return null
            CertPin.normalize(raw) ?: return null
        }
        return PhotoPage("https://${uri.rawAuthority}", segs[1], fp)
    }

    /** Asks the photo page's server for the video half of its invite (blocking): the invite, or why not. */
    fun videosOf(page: PhotoPage): FamilyInvite.Pending {
        val client = CertPin.secure(Http.client.newBuilder()) { host ->
            if (page.fingerprint != null && host.equals(page.host, ignoreCase = true)) page.fingerprint else Settings.pinFor(host)
        }.connectTimeout(8, TimeUnit.SECONDS).build()
        val request = Request.Builder().url("${page.base}/join/${page.code}/videos").get().build()
        val link = client.newCall(request).execute().use { resp ->
            when {
                resp.isSuccessful -> JSONObject(resp.body.string()).optString("app_link")
                resp.code == 404 -> throw IOException("This invite has no BipPlay part, or it is used or expired. Ask for a new one.")
                else -> throw IOException("The family page can't answer right now (${resp.code}). Try again later.")
            }
        }
        return FamilyInvite.parse(link) ?: throw IOException("The family page sent no BipPlay invite.")
    }

    /** What a typed code is (pure; no network). */
    fun kindOf(code: String): Kind {
        val c = code.trim()
        return when {
            c.isEmpty() -> Kind.UNKNOWN
            FamilyInvite.parse(c) != null || Pairing.parse(c) != null || photoPage(c) != null -> Kind.LINK
            Pairing.looksLikeCode(c) -> Kind.PAIRING
            FamilyInvite.looksLikeCode(c) -> Kind.INVITE
            else -> Kind.UNKNOWN
        }
    }

    /** A scanned QR code or an opened link: true when it was one (now waiting for the user's OK). */
    fun offerLink(text: String?): Boolean {
        FamilyInvite.parse(text)?.let { FamilyInvite.offered.value = it; return true }
        Pairing.parse(text)?.let { Pairing.pending.value = it; return true }
        photoPage(text)?.let { page ->
            // A photos-and-videos invite: its BipPlay half, then the usual "Join the circle at …?".
            scope.launch {
                runCatching { videosOf(page) }
                    .onSuccess { FamilyInvite.offered.value = it }
                    .onFailure { FamilyInvite.problem.value = it.message ?: "The family page can't be reached right now." }
            }
            return true
        }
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
            else -> FamilyInvite.offered.value = if (FamilyInvite.isFriendCode(code))
                FamilyInvite.Pending(target.server, code.trim(), null, fingerprint = target.fingerprint, friendOf = "A friend")
            else FamilyInvite.Pending(target.server, code.trim(), target.lan, fingerprint = target.fingerprint)
        }
    }
}
