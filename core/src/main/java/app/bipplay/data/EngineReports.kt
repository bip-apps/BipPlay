package app.bipplay.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Engine outcomes waiting to go to the home server (engine health autopilot): stream lookups
 * (ok / failed + time + error) and played videos (stalls). No video URLs are sent; the server
 * keeps only an error category.
 */
object EngineReports {
    private const val MAX = 300
    private val pending = ArrayList<JSONObject>()

    fun lookup(engine: Engine, ok: Boolean, ms: Long, error: String?, stage: String = "resolve") = add(
        JSONObject().put("engine", engine.name).put("ok", ok).put("ms", ms).put("stage", stage)
            .apply { if (!ok) put("error", error.orEmpty().take(160)) },
    )

    /** One played video: how long, how many stalls, time to first frame. */
    fun session(engine: String, playedMs: Long, rebuffers: Int, rebufferMs: Long, firstFrameMs: Long) {
        if (playedMs < 5_000 || Engine.entries.none { it.name == engine }) return
        add(JSONObject().put("engine", engine).put("stage", "session").put("playedMs", playedMs)
            .put("rebuffers", rebuffers).put("rebufferMs", rebufferMs)
            .apply { if (firstFrameMs >= 0) put("firstFrameMs", firstFrameMs) })
    }

    private fun add(o: JSONObject) {
        o.put("at", System.currentTimeMillis())
        synchronized(pending) {
            pending += o
            while (pending.size > MAX) pending.removeAt(0)
        }
    }

    fun drain(): JSONArray = synchronized(pending) { JSONArray(pending.toList()).also { pending.clear() } }

    /** Upload failed: put them back (oldest dropped past the cap). */
    fun restore(batch: JSONArray) = synchronized(pending) {
        val back = (0 until batch.length()).map { batch.getJSONObject(it) }
        pending.addAll(0, back)
        while (pending.size > MAX) pending.removeAt(0)
    }
}
