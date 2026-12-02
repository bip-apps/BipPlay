package app.bipplay.sources

import app.bipplay.data.Http
import app.bipplay.engine.Politeness
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Polite HTTPS for the sources (docs/SOURCES.md, "Limits"): each site has its own [Politeness]
 * gate (requests at once, spacing, pausing on 429 / 5xx for the time asked in Retry-After), and
 * every request names the app and its project page in the User-Agent, as Wikimedia asks.
 */
object SourceHttp {
    /** Set at start with the app's version (Sources.init). */
    @Volatile var userAgent: String = "BipPlay (https://github.com/bip-apps/BipPlay)"

    private val gates = ConcurrentHashMap<String, Politeness>()

    /** The gate for one site: [parallel] requests at once, at least [gapMs] apart. */
    fun gate(key: String, gapMs: Long, parallel: Int, who: String): Politeness =
        gates.getOrPut(key) { Politeness(minGapMs = gapMs, maxParallel = parallel, who = who) }

    /** Wikimedia: one request at a time (its API etiquette). */
    val wikimedia get() = gate("wikimedia", 200, 1, "Wikimedia")
    /** Internet Archive: at most 4 at once, a second apart. */
    val archive get() = gate("archive", 1_000, 4, "the Internet Archive")
    val nasa get() = gate("nasa", 250, 2, "NASA")
    /** PeerTube allows 50 API calls per 10 s per address: we stay well under (one per 200 ms). */
    fun peertube(host: String) = gate("peertube:$host", 200, 2, host)
    /** Podcast hosts: a feed now and then, one at a time per host. */
    fun podcast(host: String) = gate("podcast:$host", 1_000, 1, host)

    class Answer(val code: Int, val body: String, val etag: String?, val lastModified: String?)

    /**
     * GET [url] (HTTPS only) through [gate]. [conditional] = (ETag, Last-Modified) of a copy we
     * have: a 304 answer comes back with an empty body. Bodies larger than [maxBytes] fail.
     */
    fun get(
        url: String,
        gate: Politeness,
        accept: String = "application/json",
        conditional: Pair<String?, String?>? = null,
        maxBytes: Long = 4L * 1024 * 1024,
    ): Answer {
        if (!url.startsWith("https://")) throw IOException("Only HTTPS links are used")
        return gate.call {
            val req = Request.Builder().url(url)
                .header("User-Agent", userAgent)
                .header("Accept", accept)
                .apply {
                    conditional?.first?.let { header("If-None-Match", it) }
                    conditional?.second?.let { header("If-Modified-Since", it) }
                }
                .build()
            Http.client.newCall(req).execute().use { resp ->
                gate.onStatus(resp.code, resp.header("Retry-After"))
                if (resp.code == 304) return@call Answer(304, "", resp.header("ETag"), resp.header("Last-Modified"))
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val length = resp.body.contentLength()
                if (length > maxBytes) throw IOException("Answer too large")
                val bytes = resp.body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw IOException("Answer too large")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                Answer(resp.code, String(bytes, Charsets.UTF_8), resp.header("ETag"), resp.header("Last-Modified"))
            }
        }
    }

    fun q(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}
