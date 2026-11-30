package app.bipplay.data

import okhttp3.OkHttpClient
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * Certificate pinning for a home server without a domain ("Home Wi-Fi only" mode of the installer).
 *
 * There the server uses its own (self-signed) certificate on its home address, e.g.
 * `https://192.168.1.20:8443`, and the pairing link carries the certificate's fingerprint
 * (`fp=` SHA-256 of the certificate, 64 lowercase hex characters). For that one host BipPlay then
 * trusts exactly that certificate and nothing else, not even a certificate from a public authority.
 * Every other host keeps the normal checks (system authorities, see network_security_config.xml);
 * with no pin stored nothing changes at all.
 */
object CertPin {
    /** "AB:cd:…" or "abcd…" -> 64 lowercase hex characters, or null if it isn't a SHA-256 fingerprint. */
    fun normalize(raw: String?): String? {
        val hex = raw?.trim()?.replace(":", "")?.lowercase() ?: return null
        return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    /** The fingerprint of a certificate (SHA-256 of its DER bytes, lowercase hex). */
    fun fingerprint(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

    /** True only when the certificate's fingerprint is exactly [pin] (compared in constant time). */
    fun matches(der: ByteArray, pin: String?): Boolean {
        val want = normalize(pin) ?: return false
        val wanted = ByteArray(32) { i -> want.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        return MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(der), wanted)
    }

    private val contexts = java.util.concurrent.CopyOnWriteArrayList<SSLContext>()

    /**
     * Makes [builder] enforce the pins: [pinFor] gives the pin for a host name (null = normal checks).
     * Built on top of the system's own trust manager, which still decides for every unpinned host.
     */
    fun secure(builder: OkHttpClient.Builder, pinFor: (String) -> String?): OkHttpClient.Builder {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        val system = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val trust = PinnedTrustManager(system, pinFor)
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        contexts += context
        return builder.sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier(PinnedHostnameVerifier(pinFor))
    }

    /**
     * The pin changed (paired again, or forgotten): drop the remembered TLS sessions, so the next
     * connection does a full certificate check again instead of resuming an older session.
     */
    fun forgetSessions() {
        for (c in contexts) runCatching {
            val sessions = c.clientSessionContext
            val ids = sessions.ids.toList()
            ids.forEach { id -> sessions.getSession(id)?.invalidate() }
        }
    }

    private val defaultVerifier: HostnameVerifier by lazy { OkHttpClient().hostnameVerifier }

    /** For a pinned host: the leaf certificate must be the pinned one. Others: OkHttp's normal name check. */
    private class PinnedHostnameVerifier(private val pinFor: (String) -> String?) : HostnameVerifier {
        override fun verify(hostname: String, session: SSLSession): Boolean {
            val pin = pinFor(hostname.lowercase()) ?: return defaultVerifier.verify(hostname, session)
            val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull() ?: return false
            return matches(leaf.encoded, pin)
        }
    }

    /**
     * Pinned host: only the pinned leaf certificate is accepted (the system authorities are not asked,
     * a self-signed certificate is expected). Any other host, or a host we can't tell: the system decides.
     */
    private class PinnedTrustManager(
        private val system: X509TrustManager,
        private val pinFor: (String) -> String?,
    ) : X509ExtendedTrustManager() {
        private fun checkPinned(chain: Array<out X509Certificate>?, pin: String) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate from the home server")
            if (!matches(leaf.encoded, pin)) {
                throw CertificateException("The home server's certificate is not the one paired with this device")
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            val host = runCatching { (socket as? SSLSocket)?.handshakeSession?.peerHost }.getOrNull()
            val pin = host?.let { pinFor(it.lowercase()) }
            when {
                pin != null -> checkPinned(chain, pin)
                system is X509ExtendedTrustManager -> system.checkServerTrusted(chain, authType, socket)
                else -> system.checkServerTrusted(chain, authType)
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            val host = runCatching { engine?.handshakeSession?.peerHost ?: engine?.peerHost }.getOrNull()
            val pin = host?.let { pinFor(it.lowercase()) }
            when {
                pin != null -> checkPinned(chain, pin)
                system is X509ExtendedTrustManager -> system.checkServerTrusted(chain, authType, engine)
                else -> system.checkServerTrusted(chain, authType)
            }
        }

        // No host known: only the normal system check (a pinned self-signed certificate fails here, safely).
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            system.checkServerTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            if (system is X509ExtendedTrustManager) system.checkClientTrusted(chain, authType, socket)
            else system.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            if (system is X509ExtendedTrustManager) system.checkClientTrusted(chain, authType, engine)
            else system.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            system.checkClientTrusted(chain, authType)

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }
}
