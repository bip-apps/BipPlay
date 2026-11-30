package app.bipplay.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Instant play: the videos the home server downloaded overnight (next episodes, unfinished
 * videos, top of "For you"). For these the home server is asked first: its answer points at
 * the home copy, so playback starts at once with no buffering. Refreshed with every sync.
 */
object HomeCache {
    data class Status(
        val enabled: Boolean,
        val videos: Int,
        val bytes: Long,
        val budgetBytes: Long,
        val hours: String,
        val running: Boolean,
        val lastRunDownloaded: Int,
        val lastRunFinishedAt: Long,
        val lastRunStopped: String?,
    )

    /** Video id -> heights of its home copies (e.g. 1080 and 720). */
    @Volatile private var ready: Map<String, List<Int>> = emptyMap()

    private val _status = MutableStateFlow<Status?>(null)
    val status: StateFlow<Status?> = _status

    fun apply(json: JSONObject) {
        val arr = json.optJSONArray("videos")
        val map = HashMap<String, List<Int>>()
        if (arr != null) for (i in 0 until arr.length()) {
            val v = arr.getJSONObject(i)
            val heights = v.optJSONArray("heights")
            map[v.optString("id")] = if (heights != null && heights.length() > 0) {
                (0 until heights.length()).map { heights.optInt(it) }
            } else listOf(v.optInt("height"))
        }
        ready = map
        val last = json.optJSONObject("lastRun")
        _status.value = Status(
            enabled = json.optBoolean("enabled"),
            videos = map.size,
            bytes = json.optLong("bytes"),
            budgetBytes = json.optLong("budgetBytes"),
            hours = json.optString("hours"),
            running = json.optBoolean("running"),
            lastRunDownloaded = last?.optInt("downloaded") ?: 0,
            lastRunFinishedAt = ((last?.optDouble("finishedAt", 0.0) ?: 0.0) * 1000).toLong(),
            lastRunStopped = last?.takeIf { !it.isNull("stoppedBecause") }?.optString("stoppedBecause"),
        )
    }

    /** Downloaded at home in a quality that fits now (the device's limit, 720p when away). */
    fun isReady(url: String): Boolean {
        if (!Settings.serverConfigured) return false
        val heights = videoId(url)?.let { ready[it] } ?: return false
        val cap = ServerClient.mediaCap()
        return heights.any { it <= cap }
    }

    private val idPattern = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{11})""")

    fun videoId(url: String): String? = idPattern.find(url)?.groupValues?.get(1)

    /** "23 videos ready · 8.4 of 30 GB · last night +12". */
    fun summary(s: Status): String {
        if (!s.enabled) return "Turned off on the server"
        val gb = { b: Long -> String.format(java.util.Locale.US, "%.1f", b / 1_073_741_824.0) }
        val parts = mutableListOf(
            "${s.videos} video${if (s.videos == 1) "" else "s"} ready",
            "${gb(s.bytes)} of ${gb(s.budgetBytes).removeSuffix(".0")} GB",
        )
        when {
            s.running -> parts += "downloading now"
            s.lastRunFinishedAt > 0 -> {
                val hrs = ((System.currentTimeMillis() - s.lastRunFinishedAt) / 3_600_000).coerceAtLeast(0)
                val whenText = if (hrs < 1) "just now" else "$hrs h ago"
                parts += "last run +${s.lastRunDownloaded} ($whenText)"
                s.lastRunStopped?.takeIf { it != "done" }?.let { parts += it }
            }
            else -> parts += "downloads ${s.hours}"
        }
        return parts.joinToString(" · ")
    }
}
