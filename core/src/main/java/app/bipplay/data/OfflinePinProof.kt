package app.bipplay.data

import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** A device-local proof of a PIN previously accepted by the server. Never stores the PIN itself. */
object OfflinePinProof {
    private const val ITERATIONS = 210_000
    private val hexPattern = Regex("[0-9a-f]{64}")
    enum class Verdict { MATCH, WRONG, UNAVAILABLE }

    /** A generic IO error is not sufficient: certificate and protocol failures must not fail open. */
    fun transportUnavailable(t: Throwable): Boolean {
        if (t is SSLException || t.cause is SSLException) return false
        return t is ConnectException || t is NoRouteToHostException || t is UnknownHostException ||
            t is SocketTimeoutException || (t is InterruptedIOException && t.message?.contains("timeout", true) == true)
    }

    fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).hex()

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun String.bytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun derive(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    fun create(pin: String, scope: String, epoch: String, now: Long): String {
        require(pin.matches(Regex("[0-9]{4,8}")) && scope.matches(hexPattern) && epoch.matches(hexPattern))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return listOf("1", scope, epoch, now.toString(), salt.hex(), derive(pin, salt).hex()).joinToString(":")
    }

    fun verify(record: String?, pin: String, scope: String, epoch: String): Verdict {
        val parts = record?.split(':') ?: return Verdict.UNAVAILABLE
        if (parts.size != 6 || parts[0] != "1" || parts[1] != scope || parts[2] != epoch ||
            !scope.matches(hexPattern) || !epoch.matches(hexPattern)) return Verdict.UNAVAILABLE
        val issued = parts[3].toLongOrNull() ?: return Verdict.UNAVAILABLE
        // Keep the original record format; the timestamp is informational only.
        // Offline viewing must not depend on a deadline or the device's wall clock.
        if (issued < 0 ||
            !parts[4].matches(Regex("[0-9a-f]{32}")) || !parts[5].matches(hexPattern)) return Verdict.UNAVAILABLE
        if (!pin.matches(Regex("[0-9]{4,8}"))) return Verdict.WRONG
        return runCatching {
            if (MessageDigest.isEqual(derive(pin, parts[4].bytes()), parts[5].bytes())) Verdict.MATCH else Verdict.WRONG
        }.getOrDefault(Verdict.UNAVAILABLE)
    }
}
