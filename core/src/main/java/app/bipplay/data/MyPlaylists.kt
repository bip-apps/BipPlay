package app.bipplay.data

import java.util.UUID

/*
 * My playlists (owner, 2026-12-01): playlists people make themselves, in both builds. One copy per profile
 * (kids have their own), on the phone, and synced through the home server like Liked videos and history
 * when one is set up (section "playlists" of /sync). Works fully without a server.
 *
 * Stored as entries of a [SyncedStore], so every entry merges on its own (newest updatedAt wins):
 *   "pl-<id>"              a playlist: title, createdAt, updatedAt, deleted
 *   "pl-<id> <video url>"  one video in it: title, uploader, thumbnail, durationSec, pos, updatedAt, deleted
 * Order is a number per video ([pos]); moving one video changes only that video (or renumbers the list
 * when two positions get too close), so edits on two devices merge without losing videos.
 *
 * This file is the pure part (unit-tested); [MyPlaylistStore] keeps and syncs the entries.
 */

data class MyPlaylistItem(
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val durationSec: Long,
    val pos: Double,
    val updatedAt: Long,
) {
    fun toVideo() = VideoItem(url, title, uploader, null, thumbnail, durationSec, -1, null, null)
}

data class MyPlaylist(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val items: List<MyPlaylistItem>,
) {
    /** Its id for "Who can see this?" (one Friends share per playlist; sharing again updates it). */
    val shareKey: String get() = "mine:$id"
    val videos: List<VideoItem> get() = items.map { it.toVideo() }
    /** The latest change to the playlist or one of its videos: newest first in the list. */
    val lastChange: Long get() = maxOf(updatedAt, items.maxOfOrNull { it.updatedAt } ?: 0L)
    fun contains(url: String) = items.any { it.url == url }
}

/** One stored entry (a playlist or one of its videos), as kept in the synced store. */
data class PlaylistEntry(
    val title: String = "",
    val uploader: String = "",
    val thumbnail: String? = null,
    val durationSec: Long = 0,
    val pos: Double = 0.0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val deleted: Boolean = false,
)

object PlaylistOps {
    const val TITLE_MAX = 100          // the same limit as a shared playlist's title on the server
    const val MAX_PLAYLISTS = 200
    const val MAX_ITEMS = 5000
    private val ID = Regex("^pl-[A-Za-z0-9_-]{6,64}$")
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")
    private val SPACES = Regex("\\s+")
    private const val MIN_GAP = 1e-6

    fun newId(random: UUID = UUID.randomUUID()): String = "pl-" + random.toString().replace("-", "")

    fun isPlaylistKey(key: String) = ID.matches(key)

    fun itemKey(playlistId: String, url: String) = "$playlistId $url"

    /** (playlist id, video url) of a video entry's key, or null for anything else. */
    fun splitItemKey(key: String): Pair<String, String>? {
        val i = key.indexOf(' ')
        if (i < 0) return null
        val id = key.substring(0, i)
        val url = key.substring(i + 1)
        return if (ID.matches(id) && url.startsWith("https://") && ' ' !in url) id to url else null
    }

    /** One line, no control characters, at most [TITLE_MAX] characters; "" if nothing is left. */
    fun cleanTitle(title: String): String = title.replace(CONTROL, " ").replace(SPACES, " ").trim().take(TITLE_MAX)

    /** [wanted], or "wanted (2)", "(3)"... when another playlist already has that name (any case). */
    fun uniqueTitle(wanted: String, others: Collection<String>): String {
        val taken = others.map { it.lowercase() }.toSet()
        if (wanted.lowercase() !in taken) return wanted
        var n = 2
        while (true) {
            val suffix = " ($n)"
            val candidate = wanted.take(TITLE_MAX - suffix.length) + suffix
            if (candidate.lowercase() !in taken) return candidate
            n++
        }
    }

    /** Position for a video added at the end. */
    fun appendPos(items: List<MyPlaylistItem>): Double = (items.maxOfOrNull { it.pos } ?: 0.0) + 1.0

    /**
     * New position for the video at [from] moved to index [to] of [items] (in playlist order), or null when
     * there is no room between its new neighbours: then [renumber] the list.
     */
    fun movePos(items: List<MyPlaylistItem>, from: Int, to: Int): Double? {
        if (from !in items.indices) return null
        val others = items.filterIndexed { i, _ -> i != from }
        val at = to.coerceIn(0, others.size)
        val prev = others.getOrNull(at - 1)?.pos
        val next = others.getOrNull(at)?.pos
        return when {
            prev == null && next == null -> 1.0
            prev == null -> next!! - 1.0
            next == null -> prev + 1.0
            next - prev < MIN_GAP -> null
            else -> (prev + next) / 2
        }
    }

    /** The order after moving [from] to [to], with fresh positions 1, 2, 3... (url to position). */
    fun renumber(items: List<MyPlaylistItem>, from: Int, to: Int): List<Pair<String, Double>> {
        val list = items.toMutableList()
        if (from in list.indices) list.add(to.coerceIn(0, list.size - 1), list.removeAt(from))
        return list.mapIndexed { i, it -> it.url to (i + 1).toDouble() }
    }

    /** Playlists from the stored entries: deleted ones and videos of unknown playlists left out, newest change first. */
    fun build(entries: Map<String, PlaylistEntry>): List<MyPlaylist> {
        val items = HashMap<String, MutableList<MyPlaylistItem>>()
        entries.forEach { (key, e) ->
            if (e.deleted) return@forEach
            val (id, url) = splitItemKey(key) ?: return@forEach
            items.getOrPut(id) { mutableListOf() } +=
                MyPlaylistItem(url, e.title, e.uploader, e.thumbnail, e.durationSec, e.pos, e.updatedAt)
        }
        return entries.filter { (key, e) -> !e.deleted && isPlaylistKey(key) }
            .map { (id, e) ->
                MyPlaylist(id, e.title.ifBlank { "Playlist" }, e.createdAt, e.updatedAt,
                    items[id].orEmpty().sortedWith(compareBy<MyPlaylistItem> { it.pos }.thenBy { it.updatedAt }))
            }
            .sortedByDescending { it.lastChange }
    }
}
