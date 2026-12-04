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

    /** Several entries in one write (e.g. a deleted playlist and its videos). */
    @Synchronized
    protected fun putEntries(changes: Map<String, JSONObject>) {
        if (changes.isEmpty()) return
        entries.putAll(changes)
        save()
        publish()
        onLocalChange?.invoke()
    }

    @Synchronized
    protected fun entry(key: String): JSONObject? = entries[key]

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
                    // An entry brought back with Undo keeps its place ("watchedAt"), not the time of the Undo.
                    watchedAt = e.optLong("watchedAt", e.optLong("updatedAt")),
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
        copy.remove("watchedAt")
        if (durationMs > 0) copy.put("durationMs", durationMs)
        putEntry(url, copy)
    }

    /** Where to resume, or 0 if not worth resuming (start or near the end). */
    fun resumePosition(url: String): Long {
        val e = synchronized(this) { entries[url] } ?: return 0
        if (e.optBoolean("deleted")) return 0
        return ResumeRules.position(e.optLong("positionMs"), e.optLong("durationMs"))
    }

    fun remove(url: String) {
        val e = synchronized(this) { entries[url] } ?: return
        putEntry(url, JSONObject(e.toString()).put("deleted", true).put("updatedAt", now()))
    }

    fun clear() {
        val keys = synchronized(this) { entries.keys.toList() }
        keys.forEach { remove(it) }
    }

    /** What [remove] / [clear] would take away, for Undo. */
    fun snapshot(urls: Collection<String>? = null): Map<String, JSONObject> = synchronized(this) {
        entries.filter { (k, v) -> !v.optBoolean("deleted") && (urls == null || k in urls) }
            .mapValues { JSONObject(it.value.toString()) }
    }

    /** Undo: the entries come back (on synced devices too) in their old place. */
    fun restore(saved: Map<String, JSONObject>) {
        val t = now()
        putEntries(saved.mapValues { (_, e) ->
            JSONObject(e.toString()).put("watchedAt", e.optLong("watchedAt", e.optLong("updatedAt")))
                .put("deleted", false).put("updatedAt", t)
        })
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

/**
 * My playlists: made on this phone, one copy per profile, synced through the home server when there is one
 * (section "playlists"). The model and its rules are in MyPlaylists.kt ([PlaylistOps]).
 */
object MyPlaylistStore : SyncedStore("playlists.json") {
    private val _playlists = MutableStateFlow<List<MyPlaylist>>(emptyList())
    val playlists: StateFlow<List<MyPlaylist>> = _playlists

    override fun publish() {
        _playlists.value = PlaylistOps.build(entries.mapValues { (_, e) ->
            PlaylistEntry(
                title = e.optString("title"), uploader = e.optString("uploader"),
                thumbnail = e.optString("thumbnail").ifBlank { null }, durationSec = e.optLong("durationSec"),
                pos = e.optDouble("pos", 0.0), createdAt = e.optLong("createdAt"),
                updatedAt = e.optLong("updatedAt"), deleted = e.optBoolean("deleted"),
            )
        })
    }

    fun get(id: String): MyPlaylist? = _playlists.value.firstOrNull { it.id == id }

    /** Makes a playlist; its id, or null when the title is empty or there are already too many. */
    fun create(title: String): String? {
        val clean = PlaylistOps.cleanTitle(title)
        val list = _playlists.value
        if (clean.isEmpty() || list.size >= PlaylistOps.MAX_PLAYLISTS) return null
        val id = PlaylistOps.newId()
        val t = now()
        putEntry(id, JSONObject().put("title", PlaylistOps.uniqueTitle(clean, list.map { it.title }))
            .put("createdAt", t).put("updatedAt", t).put("deleted", false))
        return id
    }

    fun rename(id: String, title: String): Boolean {
        val clean = PlaylistOps.cleanTitle(title)
        val e = entry(id) ?: return false
        if (clean.isEmpty() || e.optBoolean("deleted")) return false
        val others = _playlists.value.filter { it.id != id }.map { it.title }
        putEntry(id, JSONObject(e.toString()).put("title", PlaylistOps.uniqueTitle(clean, others)).put("updatedAt", now()))
        return true
    }

    /** Deletes the playlist and its videos (on every synced device). */
    fun delete(id: String) {
        val p = get(id)
        val e = entry(id) ?: return
        val t = now()
        val changes = LinkedHashMap<String, JSONObject>()
        changes[id] = JSONObject(e.toString()).put("deleted", true).put("updatedAt", t)
        p?.items?.forEach { item ->
            val key = PlaylistOps.itemKey(id, item.url)
            entry(key)?.let { changes[key] = JSONObject(it.toString()).put("deleted", true).put("updatedAt", t) }
        }
        putEntries(changes)
    }

    /** Adds [video] at the end. False when it's already there, the playlist is gone or full. */
    fun add(id: String, video: VideoItem): Boolean {
        val p = get(id) ?: return false
        if (p.contains(video.url) || p.items.size >= PlaylistOps.MAX_ITEMS || !video.url.startsWith("https://")) return false
        putEntry(PlaylistOps.itemKey(id, video.url), JSONObject()
            .put("title", video.title.take(300)).put("uploader", video.uploader.take(200))
            .put("thumbnail", video.thumbnail ?: "").put("durationSec", video.durationSec.coerceAtLeast(0))
            .put("pos", PlaylistOps.appendPos(p.items)).put("updatedAt", now()).put("deleted", false))
        return true
    }

    fun remove(id: String, url: String) {
        val key = PlaylistOps.itemKey(id, url)
        val e = entry(key) ?: return
        putEntry(key, JSONObject(e.toString()).put("deleted", true).put("updatedAt", now()))
    }

    /** Undo of [remove]: the video comes back at its old place (while the playlist still exists). */
    fun restore(id: String, url: String) {
        if (get(id) == null) return
        val key = PlaylistOps.itemKey(id, url)
        val e = entry(key) ?: return
        putEntry(key, JSONObject(e.toString()).put("deleted", false).put("updatedAt", now()))
    }

    /** Moves the video at index [from] to index [to]. */
    fun move(id: String, from: Int, to: Int) {
        val items = get(id)?.items ?: return
        if (from !in items.indices || to !in items.indices || from == to) return
        val t = now()
        val pos = PlaylistOps.movePos(items, from, to)
        val changes = LinkedHashMap<String, JSONObject>()
        val moves = if (pos != null) listOf(items[from].url to pos) else PlaylistOps.renumber(items, from, to)
        moves.forEach { (url, p) ->
            val key = PlaylistOps.itemKey(id, url)
            entry(key)?.let { changes[key] = JSONObject(it.toString()).put("pos", p).put("updatedAt", t) }
        }
        putEntries(changes)
    }
}
