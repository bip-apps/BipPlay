package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The search history: per profile, newest first, no doubles, at most 200, Guest never, kids need a parent. */
class SearchHistoryTest {
    private val adult = FamilyProfile("dad", "Dad")
    private val kid = FamilyProfile("sam", "Sam", kind = "kid")

    private class Fake(var profile: FamilyProfile) {
        val files = HashMap<String, List<SearchEntry>>()
        val saving = HashMap<String, Boolean>()
        var t = 1_000L
        val book = SearchHistoryBook(
            profile = { profile },
            read = { files[it].orEmpty() },
            write = { id, l -> files[id] = l },
            savingOn = { saving[it] ?: true },
            setSavingOn = { id, on -> saving[id] = on },
            clock = { t++ },
        )
    }

    @Test fun newestFirstAndNoDoublesWhateverTheCase() {
        val f = Fake(adult)
        f.book.record("Lofi beats")
        f.book.record("orcas")
        f.book.record("  LOFI   beats ")
        assertEquals(listOf("LOFI beats", "orcas"), f.book.entries().map { it.query })
    }

    @Test fun blankIsIgnored() {
        val f = Fake(adult)
        assertFalse(f.book.record("   "))
        assertTrue(f.book.entries().isEmpty())
    }

    @Test fun atMost200() {
        val f = Fake(adult)
        repeat(250) { f.book.record("search $it") }
        val list = f.book.entries()
        assertEquals(SearchHistoryRules.MAX, list.size)
        assertEquals("search 249", list.first().query)
        assertEquals("search 50", list.last().query)
    }

    @Test fun deleteOneWithUndo() {
        val f = Fake(adult)
        f.book.record("a"); f.book.record("b"); f.book.record("c")
        val change = f.book.remove("B") as SearchHistoryBook.Change.Done
        assertEquals(listOf("c", "a"), f.book.entries().map { it.query })
        f.book.restore(change.undo)
        assertEquals(listOf("c", "b", "a"), f.book.entries().map { it.query })
    }

    @Test fun clearAllWithUndo() {
        val f = Fake(adult)
        f.book.record("a"); f.book.record("b")
        val change = f.book.clearAll() as SearchHistoryBook.Change.Done
        assertTrue(f.book.entries().isEmpty())
        assertEquals(2, change.undo.size)
        f.book.restore(change.undo)
        assertEquals(listOf("b", "a"), f.book.entries().map { it.query })
    }

    @Test fun guestSearchesAreNeverSaved() {
        val f = Fake(FamilyProfile.GUEST)
        assertFalse(f.book.record("anything"))
        assertTrue(f.book.entries().isEmpty())
        assertTrue(f.files.isEmpty())
        assertFalse(f.book.saving)
    }

    @Test fun eachProfileHasItsOwn() {
        val f = Fake(adult)
        f.book.record("tools")
        f.profile = kid
        f.book.record("dinosaurs")
        assertEquals(listOf("dinosaurs"), f.book.entries().map { it.query })
        f.profile = adult
        assertEquals(listOf("tools"), f.book.entries().map { it.query })
    }

    @Test fun savingOffSavesNothingButKeepsTheList() {
        val f = Fake(adult)
        f.book.record("a")
        f.book.setSaving(false)
        assertFalse(f.book.record("b"))
        assertEquals(listOf("a"), f.book.entries().map { it.query })
    }

    @Test fun kidsSearchesAreSavedButOnlyAParentClears() {
        val f = Fake(kid)
        assertTrue(f.book.record("volcanoes"))
        assertEquals(SearchHistoryBook.Change.NeedsParent, f.book.clearAll())
        assertEquals(SearchHistoryBook.Change.NeedsParent, f.book.remove("volcanoes"))
        assertEquals(SearchHistoryBook.Change.NeedsParent, f.book.setSaving(false))
        assertEquals(listOf("volcanoes"), f.book.entries().map { it.query })
        assertTrue(f.book.saving)
        assertTrue(f.book.clearAll(parentOk = true) is SearchHistoryBook.Change.Done)
        assertTrue(f.book.entries().isEmpty())
    }

    @Test fun aKidMayTurnSavingBackOnAlone() {
        val f = Fake(kid)
        f.book.setSaving(false, parentOk = true)
        assertTrue(f.book.setSaving(true) is SearchHistoryBook.Change.Done)
        assertTrue(f.book.saving)
    }
}
