package app.bipplay.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One saved search: what was typed and when (newest first in the list). */
data class SearchEntry(val query: String, val at: Long)

/**
 * The search history's rules (owner, 2026-12-03): per profile, on this device only (never synced),
 * newest first, at most [MAX] searches, the same words only once whatever their case. A Guest's
 * searches are never saved; on a kid's profile only a parent can delete them or turn saving off.
 * Plain Kotlin, unit-tested.
 */
object SearchHistoryRules {
    const val MAX = 200
    const val MAX_LENGTH = 200

    fun clean(query: String): String = query.trim().replace(Regex("\\s+"), " ").take(MAX_LENGTH)

    /** [list] with [query] at the top (an older copy, in any case, is dropped), at most [MAX]. */
    fun add(list: List<SearchEntry>, query: String, now: Long): List<SearchEntry> {
        val q = clean(query)
        if (q.isEmpty()) return list
        return (listOf(SearchEntry(q, now)) + list.filterNot { it.query.equals(q, ignoreCase = true) }).take(MAX)
    }

    fun remove(list: List<SearchEntry>, query: String): List<SearchEntry> =
        list.filterNot { it.query.equals(query, ignoreCase = true) }

    /** Puts removed entries back where their time says (Undo), without doubles. */
    fun restore(list: List<SearchEntry>, back: List<SearchEntry>): List<SearchEntry> {
        val keys = list.map { it.query.lowercase() }.toSet()
        return (list + back.filter { it.query.lowercase() !in keys })
            .sortedByDescending { it.at }.distinctBy { it.query.lowercase() }.take(MAX)
    }

    /** Is a search kept for this profile? Never for a Guest, never when saving is off. */
    fun saves(profile: FamilyProfile, enabled: Boolean): Boolean = enabled && !profile.isGuest

    /** Deleting searches or turning saving off: a kid's profile needs a parent. */
    fun needsParent(profile: FamilyProfile): Boolean = profile.isKid
}

/**
 * A profile's search history with its rules, the storage given from outside (a file per profile
 * on the phone, a map in the tests). [parentOk] is true once a parent confirmed (see [ParentAccess]).
 */
class SearchHistoryBook(
    private val profile: () -> FamilyProfile,
    private val read: (String) -> List<SearchEntry>,
    private val write: (String, List<SearchEntry>) -> Unit,
    private val savingOn: (String) -> Boolean,
    private val setSavingOn: (String, Boolean) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed interface Change {
        /** Done; [undo] holds what was removed (empty when nothing changed). */
        data class Done(val undo: List<SearchEntry>) : Change
        /** A kid's profile: only a parent may do this. Nothing changed. */
        data object NeedsParent : Change
    }

    fun entries(): List<SearchEntry> = if (profile().isGuest) emptyList() else read(profile().id)

    val saving: Boolean get() = SearchHistoryRules.saves(profile(), savingOn(profile().id))

    /** Saves a search that was run (nothing for a Guest or with saving off). */
    fun record(query: String): Boolean {
        val p = profile()
        if (!SearchHistoryRules.saves(p, savingOn(p.id))) return false
        val before = read(p.id)
        val after = SearchHistoryRules.add(before, query, clock())
        if (after == before) return false
        write(p.id, after)
        return true
    }

    fun remove(query: String, parentOk: Boolean = false): Change {
        val p = profile()
        if (SearchHistoryRules.needsParent(p) && !parentOk) return Change.NeedsParent
        val before = read(p.id)
        val gone = before.filter { it.query.equals(query, ignoreCase = true) }
        if (gone.isNotEmpty()) write(p.id, SearchHistoryRules.remove(before, query))
        return Change.Done(gone)
    }

    fun clearAll(parentOk: Boolean = false): Change {
        val p = profile()
        if (SearchHistoryRules.needsParent(p) && !parentOk) return Change.NeedsParent
        val before = read(p.id)
        if (before.isNotEmpty()) write(p.id, emptyList())
        return Change.Done(before)
    }

    /** Undo of [remove] / [clearAll]. */
    fun restore(back: List<SearchEntry>) {
        val p = profile()
        if (back.isEmpty() || p.isGuest) return
        write(p.id, SearchHistoryRules.restore(read(p.id), back))
    }

    /** "Save my searches". Turning it off keeps the list (the screen offers to clear it); a kid needs a parent. */
    fun setSaving(on: Boolean, parentOk: Boolean = false): Change {
        val p = profile()
        if (!on && SearchHistoryRules.needsParent(p) && !parentOk) return Change.NeedsParent
        setSavingOn(p.id, on)
        return Change.Done(emptyList())
    }
}

/**
 * The phone's and the TV's search history: one small file per profile in the app's private files
 * ("search-history.json", "search-history-<profile>.json"; the Guest's is wiped with the other guest
 * files). Stored on this device only: never synced, never sent anywhere. Also keeps, per profile, the
 * search screen's source filter and "Save my searches".
 */
object SearchHistoryStore {
    private const val FILE = "search-history.json"
    private const val PREFS = "search"
    private lateinit var appContext: Context

    private val _entries = MutableStateFlow<List<SearchEntry>>(emptyList())
    val entries: StateFlow<List<SearchEntry>> = _entries

    private fun prefs(id: String = Profiles.currentId) =
        appContext.getSharedPreferences(Profiles.scoped(PREFS, id), Context.MODE_PRIVATE)

    val book = SearchHistoryBook(
        profile = { Profiles.current.value },
        read = ::read,
        write = { id, list -> write(id, list) },
        savingOn = { id -> !::appContext.isInitialized || prefs(id).getBoolean("save", true) },
        setSavingOn = { id, on -> prefs(id).edit().putBoolean("save", on).apply() },
    )

    fun init(context: Context) {
        appContext = context.applicationContext
        publish()
        Profiles.whenSwitched { publish() }
    }

    private fun publish() { _entries.value = book.entries() }

    private fun file(id: String) = AtomicFile(File(appContext.filesDir, Profiles.scoped(FILE, id)))

    @Synchronized
    private fun read(id: String): List<SearchEntry> {
        if (!::appContext.isInitialized) return emptyList()
        return runCatching {
            val arr = JSONArray(String(file(id).readFully(), Charsets.UTF_8))
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .map { SearchEntry(it.getString("q"), it.optLong("at")) }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun write(id: String, list: List<SearchEntry>) {
        if (!::appContext.isInitialized) return
        val f = file(id)
        val out = f.startWrite()
        try {
            out.write(JSONArray(list.map { JSONObject().put("q", it.query).put("at", it.at) }).toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
        }
        if (id == Profiles.currentId) _entries.value = list
    }

    fun record(query: String) { book.record(query) }
    fun remove(query: String, parentOk: Boolean = false) = book.remove(query, parentOk)
    fun clearAll(parentOk: Boolean = false) = book.clearAll(parentOk)
    fun restore(back: List<SearchEntry>) = book.restore(back)
    val saving: Boolean get() = book.saving
    fun setSaving(on: Boolean, parentOk: Boolean = false) = book.setSaving(on, parentOk)

    /** Brings in searches kept elsewhere before (the TV's older list), oldest last; no doubles. */
    fun importOlder(queries: List<String>) {
        if (queries.isEmpty() || Profiles.isGuest || !book.saving) return
        val base = System.currentTimeMillis() - 1_000L * queries.size
        restore(queries.mapIndexed { i, q -> SearchEntry(SearchHistoryRules.clean(q), base - i) }.filter { it.query.isNotEmpty() })
    }

    /** The search screen's source filter (by name), remembered per profile. */
    var filter: String?
        get() = if (::appContext.isInitialized && !Profiles.isGuest) prefs().getString("filter", null) else null
        set(v) { if (::appContext.isInitialized && !Profiles.isGuest) prefs().edit().putString("filter", v).apply() }

    /** The last search (the Search tab shows it again after a restart). Nothing kept for a Guest or with saving off. */
    var lastQuery: String
        get() = if (::appContext.isInitialized && book.saving) prefs().getString("last", "") ?: "" else ""
        set(v) { if (::appContext.isInitialized && book.saving) prefs().edit().putString("last", v.take(200)).apply() }
}
