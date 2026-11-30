package app.bipplay.data

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress

/**
 * Connecting to the home server without typing the long token. A connected device (or the
 * server terminal) shows a QR code with a one-time code (10 minutes); this device scans it,
 * trades the code for the token (`POST /pair`) and is set up.
 *
 * QR content: `https://<server>/pair#c=K7QFM2XD[&l=192.168.1.20][&fp=<sha256>]` (opened by any camera
 * app: the page sends it to BipPlay), or `bipplay://pair?s=<server>&c=<code>[&l=<lan>][&fp=<sha256>]`
 * from that page.
 *
 * `fp` ("Home Wi-Fi only" servers without a domain, e.g. `https://192.168.1.20:8443`): the SHA-256
 * fingerprint of the server's own certificate, 64 lowercase hex characters. BipPlay then trusts
 * exactly that certificate for that server and nothing else ([CertPin]). A link with a malformed
 * `fp` is refused rather than silently used without it.
 */
object Pairing {
    /** [fingerprint]: the pinned certificate (null = normal certificate checks). */
    data class Offer(val server: String, val code: String, val lan: String?, val fingerprint: String? = null) {
        val host: String get() = runCatching { server.toHttpUrl().host }.getOrDefault(server)
    }

    /** A scanned / opened pairing link waiting for the user's OK. */
    val pending = MutableStateFlow<Offer?>(null)

    /** Set by the phone's activity: opens the QR scanner (null where there is no camera). */
    @Volatile var scanner: (() -> Unit)? = null

    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun normalize(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }

    /** Something typed in the Token box that is a pairing code (e.g. "K7QF-M2XD"), not a token. */
    fun looksLikeCode(text: String): Boolean {
        val n = normalize(text)
        return text.trim().length <= 10 && n.length == 8 && n.all { it in ALPHABET }
    }

    fun pretty(code: String) = normalize(code).let { "${it.take(4)}-${it.drop(4)}" }

    /** Reads a scanned text or an opened link; null if it isn't a BipPlay pairing link. */
    fun parse(text: String?): Offer? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val server: String?
        val params: Map<String, String>
        if (raw.startsWith("bipplay://pair", ignoreCase = true)) {
            params = query(raw.substringAfter('?', ""))
            server = params["s"]
        } else {
            val url = raw.substringBefore('#').toHttpUrlOrNull() ?: return null
            if (url.encodedPath.trimEnd('/') != "/pair") return null
            params = query(raw.substringAfter('#', ""))
            server = url.newBuilder().encodedPath("/").query(null).build().toString().trimEnd('/')
        }
        val base = server?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        val code = params["c"]?.let(::normalize)?.takeIf { it.length == 8 && it.all { c -> c in ALPHABET } } ?: return null
        val lan = params["l"]?.takeIf(::isPrivateIpv4)
        val fp = params["fp"]?.let { CertPin.normalize(it) ?: return null }
        return Offer(base.toString().trimEnd('/'), code, lan, fp)
    }

    private fun query(q: String): Map<String, String> =
        q.split('&').mapNotNull { part ->
            val k = part.substringBefore('=', "")
            if (k.isEmpty()) null else k to java.net.URLDecoder.decode(part.substringAfter('='), "UTF-8")
        }.toMap()

    fun isPrivateIpv4(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
    }

    /**
     * Trades the code for the token and saves the connection (blocking: call off the main thread).
     * With a home-network address the server's name is tried there first (TVs without Tailscale).
     */
    fun redeem(offer: Offer) {
        val base = offer.server.toHttpUrl()
        // The offer's own pin for its server (it replaces an older pin for the same host); a link
        // without one keeps the pin already stored for that host (never weaker than before).
        val pin = offer.fingerprint ?: Settings.pinFor(base.host)
        val pinFor = { host: String -> if (host.equals(base.host, ignoreCase = true)) pin else Settings.pinFor(host) }
        val client = CertPin.secure(Http.client.newBuilder(), pinFor)
            .dns { host ->
                val system = runCatching { okhttp3.Dns.SYSTEM.lookup(host) }
                if (offer.lan != null && host.equals(base.host, ignoreCase = true)) {
                    listOf(InetAddress.getByName(offer.lan)) + system.getOrDefault(emptyList())
                } else system.getOrThrow()
            }
            .build()
        val body = JSONObject().put("code", offer.code).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(base.newBuilder().encodedPath("/pair").build()).post(body).build()
        val token = client.newCall(request).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                throw IOException(
                    when (resp.code) {
                        403 -> detail?.ifBlank { null } ?: "This code is wrong or expired"
                        429 -> "Too many tries, wait a minute"
                        else -> "Server error ${resp.code}"
                    },
                )
            }
            JSONObject(text).optString("token")
        }
        if (token.length < 24) throw IOException("The server sent no token")
        Settings.serverUrl = offer.server
        Settings.serverToken = token
        // Paired: keep this server's pin (or none for a server with a real certificate).
        Settings.setServerPin(base.host, pin)
        if (offer.lan != null) Settings.serverLanAddress = offer.lan
    }

    /**
     * A typed server address with an optional pinned certificate:
     * `https://192.168.1.20:8443#fp=<sha256>` -> ("https://192.168.1.20:8443", "<sha256>").
     * null when the `fp` part is there but malformed (never used silently without it).
     */
    fun splitPinnedAddress(text: String): Pair<String, String?>? {
        val raw = text.trim()
        if (!raw.contains('#')) return raw to null
        val params = query(raw.substringAfter('#'))
        val fp = CertPin.normalize(params["fp"]) ?: return null
        return raw.substringBefore('#').trimEnd('/') to fp
    }

    /**
     * TV on the home Wi-Fi without Tailscale: only the server's home address (e.g. 192.168.1.20) and
     * the code are typed. The server's name comes from its certificate (must be a valid, trusted
     * Tailscale certificate, *.ts.net); from then on every call checks the certificate against
     * that name as usual and reaches it at the home address. A "Home Wi-Fi only" server comes with
     * its certificate's fingerprint (https://192.168.1.20:8443#fp=…) and is reached there directly.
     */
    fun redeemOnHomeNetwork(address: String, code: String) {
        val (plain, _) = splitPinnedAddress(address) ?: throw IOException("The fingerprint after #fp= is not valid")
        if (!isPrivateIpv4(hostOf(plain))) throw IOException("Use the server's home address, like 192.168.1.20")
        val target = resolveAddress(address)
        redeem(Offer(target.server, normalize(code), target.lan, target.fingerprint))
    }

    /** Where a typed address leads: the server's https address, its home IP (tried first) and its pin. */
    data class Target(val server: String, val lan: String?, val fingerprint: String?)

    /** "https://192.168.1.20:8443/x" -> "192.168.1.20". */
    private fun hostOf(address: String): String =
        address.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(':')

    /**
     * A typed server address -> [Target]. Blocking for a bare home address (it asks the server its name).
     * - `https://myserver.tail1234.ts.net` (https:// may be left out): used as typed.
     * - `https://192.168.1.20:8443#fp=<sha256>` ("Home Wi-Fi only"): reached directly, that certificate pinned.
     * - `192.168.1.20[:port]` (home Wi-Fi without Tailscale, port 8474 by default): the server's name
     *   comes from its trusted Tailscale certificate, and the home address is tried first.
     */
    fun resolveAddress(address: String): Target {
        val (plain, fp) = splitPinnedAddress(address) ?: throw IOException("The fingerprint after #fp= is not valid")
        val ip = hostOf(plain)
        if (plain.startsWith("http://", ignoreCase = true) && (fp != null || !isPrivateIpv4(ip))) {
            throw IOException("The address must start with https://")
        }
        val bare = plain.removePrefix("https://").removePrefix("http://").trimEnd('/')
        if (bare.isBlank()) throw IOException("Type the server address")
        if (fp != null || !isPrivateIpv4(ip)) {
            val url = "https://$bare".toHttpUrlOrNull() ?: throw IOException("This isn't a server address")
            return Target(url.newBuilder().encodedPath("/").query(null).build().toString().trimEnd('/'), null, fp)
        }
        val port = bare.substringBefore('/').substringAfter(':', "8474").toIntOrNull() ?: 8474
        var name: String? = null
        val probe = Http.client.newBuilder()
            .hostnameVerifier { _, session ->
                // The chain was already checked by the system trust store; take the server's name.
                val cert = session.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate
                name = cert?.subjectAlternativeNames.orEmpty()
                    .mapNotNull { (it.getOrNull(1) as? String)?.lowercase() }
                    .firstOrNull { it.endsWith(".ts.net") && !it.startsWith("*") }
                name != null
            }
            .build()
        val url = "https://$ip:$port/health"
        runCatching { probe.newCall(Request.Builder().url(url).build()).execute().close() }
            .onFailure { if (name == null) throw IOException("No BipPlay server at $ip:$port (${it.message})") }
        val host = name ?: throw IOException("No BipPlay server at $ip:$port")
        return Target("https://$host:$port", ip, null)
    }

    /** The QR content another device scans to join this device's server. */
    fun link(code: String): String {
        val server = Settings.serverUrl.trimEnd('/')
        val lan = Settings.serverLanAddress.takeIf { it.isNotBlank() && isPrivateIpv4(it) }
        return "$server/pair#c=${normalize(code)}" + (lan?.let { "&l=$it" } ?: "") +
            (Settings.serverPin?.let { "&fp=$it" } ?: "")
    }

    fun qr(text: String, size: Int = 640): ImageBitmap {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(m.width * m.height) { i ->
            if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}
