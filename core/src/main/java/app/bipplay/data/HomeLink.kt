package app.bipplay.data

import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Is this device at home right now? Checked by reaching the home server on its home Wi-Fi address
 * (the LAN proxy) with a real, certificate-checked request. At home, BipPlay talks to the server
 * over the Wi-Fi directly (faster than through Tailscale); away, it uses Tailscale and asks for
 * the lighter 720p home copies. Re-checked when the network changes.
 */
object HomeLink {
    @Volatile private var checkedAt = 0L
    @Volatile private var ok: Boolean? = null

    /** true at home, false away, null when the home Wi-Fi address isn't known (or not checked yet). */
    val atHome: Boolean? get() = if (Settings.serverLanAddress.isBlank()) null else ok

    /** The network changed (Wi-Fi joined or left): check again on the next request. */
    fun reset() {
        checkedAt = 0L
    }

    @Synchronized
    fun reachable(lan: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val cached = ok
        // A yes holds 10 minutes, a no 1 minute (or until the network changes).
        if (cached != null && checkedAt > 0 && now - checkedAt < if (cached) 600_000L else 60_000L) return cached
        val result = probe(lan)
        ok = result
        checkedAt = now
        return result
    }

    private fun probe(lan: String): Boolean = runCatching {
        val base = Settings.serverUrl.toHttpUrl()
        val client = Http.client.newBuilder()
            .dns { listOf(InetAddress.getByName(lan)) } // the server's name, at its home address
            .connectTimeout(1_500, TimeUnit.MILLISECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(base.newBuilder().encodedPath("/health").build())
            .header("Authorization", "Bearer ${Settings.serverToken}").build()
        client.newCall(request).execute().use { it.isSuccessful }
    }.getOrDefault(false)
}
