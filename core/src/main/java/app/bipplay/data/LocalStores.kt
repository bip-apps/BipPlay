package app.bipplay.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Small JSON-backed key/value stores that sync with the home server.
 * Every entry carries `updatedAt` (ms) and `deleted`; the newest version of an entry wins.
 */
abstract class SyncedStore(private val fileName: String) {
    protected val entries = LinkedHashMap<String, JSONObject>()
    private lateinit var file: AtomicFile
    private lateinit var dir: File

    /** Called after local changes so [SyncManager] can push them. */
    var onLocalChange: (() -> Unit)? = null

    fun init(context: Context) {
        dir = context.filesDir
        load(Profiles.currentId)
        Profiles.whenSwitched { id -> load(id) }
    }

    /** Loads the copy of this store that belongs to profile [id]. */
    @Synchronized
    private fun load(id: String) {
        file = AtomicFile(File(dir, Profiles.scoped(fileName, id)))
        entries.clear()
        runCatching {
            val json = JSONObject(String(file.readFully(), Charsets.UTF_8))
            json.keys().forEach { k -> entries[k] = json.getJSONObject(k) }
        }
        publish()
    }

    protected abstract fun publish()

    @Synchronized
    protected fun putEntry(key: String, entry: JSONObject, local: Boolean = true) {
        entries[key] = entry
        save()
        publish()
        if (local) onLocalChange?.invoke()
    }

    @Synchronized
    fun toJson(): JSONObject = JSONObject().apply { entries.forEach { (k, v) -> put(k, v) } }

    /** Replaces local state with the merged state from the server. */
    @Synchronized
    fun applyMerged(merged: JSONObject?) {
        if (merged == null) return
        entries.clear()
        merged.keys().forEach { k -> entries[k] = merged.getJSONObject(k) }
        save()
        publish()
    }

    @Synchronized
    private fun save() {
        val out = file.startWrite()
        try {
            out.write(toJson().toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }

    protected fun now() = System.currentTimeMillis()
}

data class Subscription(val url: String, val name: String, val avatar: String?)

/** Channels you follow. Stored on the phone; synced through the home server if set up. */
object SubscriptionStore : SyncedStore("subscriptions.json") {
    private val _subs = MutableStateFlow<List<Subscription>>(emptyList())
    val subscriptions: StateFlow<List<Subscription>> = _subs

    override fun publish() {
        _subs.value = entries.filterValues { !it.optBoolean("deleted") }
            .map { (url, e) -> Subscription(url, e.optString("name"), e.optString("avatar").ifBlank { null }) }
            .sortedBy { it.name.lowercase() }
    }

    fun isSubscribed(url: String) = _subs.value.any { it.url == url }

    fun toggle(sub: Subscription) {
        val subscribed = isSubscribed(sub.url)
        putEntry(
            sub.url,
            JSONObject()
                .put("name", sub.name)
                .put("avatar", sub.avatar ?: "")
                .put("updatedAt", now())
                .put("deleted", subscribed),
        )
    }

    /** Adds many channels at once (NewPipe import). Returns how many were new. */
    fun addAll(subs: List<Subscription>): Int {
        var added = 0
        subs.forEach {
            if (!isSubscribed(it.url)) {
                putEntry(
                    it.url,
                    JSONObject().put("name", it.name).put("avatar", it.avatar ?: "")
                        .put("updatedAt", now()).put("deleted", false),
                    local = false,
                )
                added++
            }
        }
        if (added > 0) onLocalChange?.invoke()
        return added
    }
}

data class HistoryEntry(
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val durationMs: Long,
    val positionMs: Long,
    val watchedAt: Long,
)

/** Watch history + resume positions. */
object HistoryStore : SyncedStore("history.json") {
    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history

    override fun publish() {
        _history.value = entries.filterValues { !it.optBoolean("deleted") }
            .map { (url, e) ->
                HistoryEntry(
                    url = url,
                    title = e.optString("title"),
                    uploader = e.optString("uploader"),
                    thumbnail = e.optString("thumbnail").ifBlank { null },
                    durationMs = e.optLong("durationMs"),
                    positionMs = e.optLong("positionMs"),
                    watchedAt = e.optLong("updatedAt"),
                )
            }
            .sortedByDescending { it.watchedAt }
    }

    fun record(url: String, title: String, uploader: String, thumbnail: String?, durationMs: Long) {
        if (!Settings.keepHistory) return
        val existing = synchronized(this) { entries[url] }
        val position = existing?.takeIf { !it.optBoolean("deleted") }?.optLong("positionMs") ?: 0L
        putEntry(
            url,
            JSONObject()
                .put("title", title).put("uploader", uploader).put("thumbnail", thumbnail ?: "")
                .put("durationMs", durationMs).put("positionMs", position)
                .put("updatedAt", now()).put("deleted", false),
        )
    }

    /** Saves the playback position (sync is pushed later in batches). */
    fun savePosition(url: String, positionMs: Long, durationMs: Long) {
        if (!Settings.keepHistory) return
        val e = synchronized(this) { entries[url] } ?: return
        if (e.optBoolean("deleted")) return
        val copy = JSONObject(e.toString())
            .put("positionMs", positionMs)
            .put("updatedAt", now())
        if (durationMs > 0) copy.put("durationMs", durationMs)
        putEntry(url, copy)
    }

    /** Where to resume, or 0 if not worth resuming (start or near the end). */
    fun resumePosition(url: String): Long {
        val e = synchronized(this) { entries[url] } ?: return 0
        if (e.optBoolean("deleted")) return 0
        val pos = e.optLong("positionMs")
        val dur = e.optLong("durationMs")
        return if (pos > 10_000 && (dur <= 0 || pos < dur - 15_000)) pos else 0
    }

    fun remove(url: String) {
        val e = synchronized(this) { entries[url] } ?: return
        putEntry(url, JSONObject(e.toString()).put("deleted", true).put("updatedAt", now()))
    }

    fun clear() {
        val keys = synchronized(this) { entries.keys.toList() }
        keys.forEach { remove(it) }
    }
}

data class LikedVideo(
    val url: String,
    val title: String,
    val uploader: String,
    val uploaderUrl: String?,
    val thumbnail: String?,
    /** 1 = liked, -1 = disliked. */
    val rating: Int,
    val updatedAt: Long,
)

/** Likes and dislikes. The strongest signal for the "For you" feed; synced with the home server. */
object LikeStore : SyncedStore("likes.json") {
    private val _likes = MutableStateFlow<Map<String, LikedVideo>>(emptyMap())
    val likes: StateFlow<Map<String, LikedVideo>> = _likes

    override fun publish() {
        _likes.value = entries.filterValues { !it.optBoolean("deleted") }
            .mapValues { (url, e) ->
                LikedVideo(
                    url = url,
                    title = e.optString("title"),
                    uploader = e.optString("uploader"),
                    uploaderUrl = e.optString("uploaderUrl").ifBlank { null },
                    thumbnail = e.optString("thumbnail").ifBlank { null },
                    rating = if (e.optInt("rating", 1) < 0) -1 else 1,
                    updatedAt = e.optLong("updatedAt"),
                )
            }
    }

    fun rating(url: String): Int = _likes.value[url]?.rating ?: 0

    /** [rating] 1 = like, -1 = dislike, 0 = neither. Pressing the same button again clears it. */
    fun rate(url: String, title: String, uploader: String, uploaderUrl: String?, thumbnail: String?, rating: Int) {
        putEntry(
            url,
            JSONObject()
                .put("title", title).put("uploader", uploader)
                .put("uploaderUrl", uploaderUrl ?: "").put("thumbnail", thumbnail ?: "")
                .put("rating", if (rating < 0) -1 else 1)
                .put("updatedAt", now()).put("deleted", rating == 0),
        )
    }
}
