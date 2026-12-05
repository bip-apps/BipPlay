package app.bipplay.data

import app.bipplay.engine.BipPlayEngine
import app.bipplay.player.StreamPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Checks every engine and step from this phone's own network, so you can see what's broken. */
object Diagnostics {
    private const val TEST_VIDEO = "https://www.youtube.com/watch?v=jNQXAC9IVRw"
    private const val TEST_CHANNEL = "https://www.youtube.com/channel/UCBR8-60-B28hp2BmDPdntcQ"

    enum class Kind { VIDEO, SEARCH, FEED }

    data class Check(val name: String, val ok: Boolean, val detail: String, val kind: Kind = Kind.VIDEO,
                     /** Not tested (turned off, or no home server): neither working nor broken. */
                     val skipped: Boolean = false)

    suspend fun run(): List<Check> = withContext(Dispatchers.IO) {
        val results = mutableListOf<Check>()

        // Each video engine on its own: find links, then actually download the first bytes.
        for (engine in Engine.entries) {
            if (engine == Engine.SERVER && !Settings.serverConfigured) {
                results += Check(engine.label, false, "Not set up", skipped = true)
                continue
            }
            if (!Settings.engineEnabled(engine)) {
                results += Check(engine.label, false, "Turned off", skipped = true)
                continue
            }
            results += probe(engine.label) {
                val r = Resolver.resolveWith(engine, TEST_VIDEO)
                val audio = StreamPicker.bestAudio(r)
                if (audio != null) {
                    audio.registerHints()
                    Http.openStream(audio.url, 0, 64 * 1024, 0).use { resp ->
                        if (!resp.isSuccessful) error("links found but download failed (HTTP ${resp.code})")
                        "OK: ${r.streams.size} streams, download works"
                    }
                } else if (!r.hlsUrl.isNullOrEmpty()) {
                    "OK: HLS stream"
                } else {
                    error("no playable stream")
                }
            }
        }

        results += probe("Search", Kind.SEARCH) {
            val n = YouTube.search("music").items.size
            if (n == 0) error("no results") else "$n results"
        }
        results += probe("Search (BipPlay engine)", Kind.SEARCH) {
            val n = BipPlayEngine.search("music").size
            if (n == 0) error("no results") else "$n results"
        }
        results += probe("Subscription feed (RSS)", Kind.FEED) {
            val n = BipPlayEngine.channelFeed(TEST_CHANNEL).size
            if (n == 0) error("empty") else "$n videos"
        }
        results
    }

    private inline fun probe(name: String, kind: Kind = Kind.VIDEO, block: () -> String): Check =
        try {
            Check(name, true, block(), kind)
        } catch (e: Throwable) {
            Check(name, false, e.message ?: e.javaClass.simpleName, kind)
        }
}
