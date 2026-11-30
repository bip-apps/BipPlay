package app.bipplay.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Which "For you" recommendations were shown and opened. Sent to the home server with each
 * sync (POST /events) so its ranking model learns what you actually choose. Only video links,
 * event type, time and device type are sent; nothing else.
 */
object RecEvents {
    /** "phone" or "tv" (set by the TV app at start). */
    @Volatile var device: String = "phone"

    private const val MAX_PENDING = 2_000
    private val pending = ArrayList<JSONObject>()
    private val shownThisRefresh = HashSet<String>()

    /** A new list of recommendations: the same video may be counted as shown again. */
    @Synchronized fun newRefresh() = shownThisRefresh.clear()

    @Synchronized fun shown(url: String) {
        if (shownThisRefresh.add(url)) add(url, "shown")
    }

    @Synchronized fun opened(url: String) = add(url, "open")

    /** Seconds actually watched (Kids mode daily limit, statistics). */
    @Synchronized fun watched(url: String, seconds: Int) {
        if (seconds in 1..600) add(url, "watch").put("seconds", seconds)
    }

    private fun add(url: String, type: String): JSONObject {
        if (pending.size >= MAX_PENDING) pending.removeAt(0)
        val e = JSONObject().put("url", url).put("type", type)
            .put("ts", System.currentTimeMillis()).put("device", device)
            .put("profile", Profiles.currentId)
        if (!Profiles.isGuest) pending += e // a guest's viewing is never sent or learned from
        return e
    }

    /** Takes everything waiting to be sent, grouped by the profile it belongs to. */
    @Synchronized fun drain(): Map<String, JSONArray> {
        val out = pending.groupBy { it.optString("profile", "home") }
            .mapValues { (_, list) -> JSONArray(list.map { JSONObject(it.toString()).apply { remove("profile") } }) }
        pending.clear()
        return out
    }

    /** Puts a batch back after a failed upload. */
    @Synchronized fun restore(profile: String, batch: JSONArray) {
        val back = (0 until batch.length()).map { batch.getJSONObject(it).put("profile", profile) }
        pending.addAll(0, back)
        while (pending.size > MAX_PENDING) pending.removeAt(0)
    }
}
