package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/** My playlists: keys, titles, order and how stored entries become playlists (the same keys as server/sync.py). */
class MyPlaylistsTest {
    private val id = PlaylistOps.newId(UUID.fromString("01234567-89ab-cdef-0123-456789abcdef"))
    private val v1 = "https://www.youtube.com/watch?v=aaaaaaaaaaa"
    private val v2 = "https://www.youtube.com/watch?v=bbbbbbbbbbb"
    private val v3 = "https://www.youtube.com/watch?v=ccccccccccc"

    private fun item(url: String, pos: Double, at: Long = 1) = MyPlaylistItem(url, url.takeLast(3), "U", null, 60, pos, at)

    @Test fun keys() {
        assertEquals("pl-0123456789abcdef0123456789abcdef", id)   // what server/tests/test_playlists_sync.py uses
        assertTrue(PlaylistOps.isPlaylistKey(id))
        assertTrue(PlaylistOps.isPlaylistKey(PlaylistOps.newId()))
        assertFalse(PlaylistOps.isPlaylistKey("pl-x"))
        assertFalse(PlaylistOps.isPlaylistKey(v1))
        assertEquals(id to v1, PlaylistOps.splitItemKey(PlaylistOps.itemKey(id, v1)))
        assertNull(PlaylistOps.splitItemKey(id))
        assertNull(PlaylistOps.splitItemKey("$id javascript:alert(1)"))
        assertNull(PlaylistOps.splitItemKey("$id $v1 extra"))
        assertNull(PlaylistOps.splitItemKey("nope $v1"))
        assertEquals("mine:$id", MyPlaylist(id, "T", 0, 0, emptyList()).shareKey)
    }

    @Test fun titles() {
        assertEquals("Road trip", PlaylistOps.cleanTitle("  Road \n\t trip "))
        assertEquals("", PlaylistOps.cleanTitle(" \u0000 "))
        assertEquals(PlaylistOps.TITLE_MAX, PlaylistOps.cleanTitle("x".repeat(500)).length)
        assertEquals("Songs", PlaylistOps.uniqueTitle("Songs", listOf("Other")))
        assertEquals("Songs (2)", PlaylistOps.uniqueTitle("Songs", listOf("songs")))
        assertEquals("Songs (3)", PlaylistOps.uniqueTitle("Songs", listOf("Songs", "Songs (2)")))
        val long = "y".repeat(PlaylistOps.TITLE_MAX)
        assertEquals(PlaylistOps.TITLE_MAX, PlaylistOps.uniqueTitle(long, listOf(long)).length)
    }

    @Test fun order() {
        val items = listOf(item(v1, 1.0), item(v2, 2.0), item(v3, 3.0))
        assertEquals(4.0, PlaylistOps.appendPos(items))
        assertEquals(1.0, PlaylistOps.appendPos(emptyList()))
        assertEquals(0.0, PlaylistOps.movePos(items, 2, 0))          // to the top: before the first
        assertEquals(1.5, PlaylistOps.movePos(items, 2, 1))          // between 1 and 2
        assertEquals(4.0, PlaylistOps.movePos(items, 0, 2))          // to the bottom: after the last
        assertEquals(2.5, PlaylistOps.movePos(items, 0, 1))          // one down: between 2 and 3
        assertNull(PlaylistOps.movePos(listOf(item(v1, 1.0), item(v2, 1.0), item(v3, 1.0)), 2, 1))   // no room
        assertEquals(listOf(v3 to 1.0, v1 to 2.0, v2 to 3.0), PlaylistOps.renumber(items, 2, 0))
    }

    @Test fun buildFromEntries() {
        val other = PlaylistOps.newId(UUID.fromString("11111111-1111-1111-1111-111111111111"))
        val gone = PlaylistOps.newId(UUID.fromString("22222222-2222-2222-2222-222222222222"))
        val entries = mapOf(
            id to PlaylistEntry(title = "Songs", createdAt = 1, updatedAt = 1),
            PlaylistOps.itemKey(id, v1) to PlaylistEntry(title = "One", pos = 2.0, updatedAt = 5),
            PlaylistOps.itemKey(id, v2) to PlaylistEntry(title = "Two", pos = 1.0, updatedAt = 4),
            PlaylistOps.itemKey(id, v3) to PlaylistEntry(title = "Three", pos = 3.0, updatedAt = 9, deleted = true),
            other to PlaylistEntry(title = "", createdAt = 2, updatedAt = 7),
            gone to PlaylistEntry(title = "Deleted", updatedAt = 50, deleted = true),
            PlaylistOps.itemKey(gone, v1) to PlaylistEntry(title = "Orphan", pos = 1.0, updatedAt = 50),
            "junk" to PlaylistEntry(title = "x"),
        )
        val lists = PlaylistOps.build(entries)
        assertEquals(listOf(other, id), lists.map { it.id })            // newest change first (7 > 5)
        assertEquals("Playlist", lists[0].title)                         // a blank title still shows something
        val songs = lists[1]
        assertEquals(listOf(v2, v1), songs.items.map { it.url })         // by position; removed video left out
        assertTrue(songs.contains(v1)); assertFalse(songs.contains(v3))
        assertEquals(listOf("Two", "One"), songs.videos.map { it.title })
        assertEquals(5L, songs.lastChange)
    }
}
