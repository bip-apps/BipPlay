package app.bipplay.sources

import app.bipplay.data.StreamKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.text.Normalizer

/**
 * "Our videos" (owner, 2026-12-02): the family's own videos, from its BipPic photo library, family only.
 *
 * The app asks only its own home server (family token, profile: GET /ours, GET /ours/v/{id}); that server
 * asks BipPic over the home's private network, so the app never learns BipPic's address. BipPic gives only
 * the videos of the family TV set (never the hidden, excluded, archived or vault ones), a kid's profile gets
 * the kids set, and the kids rules trust them as the family's own ([KidsScore]). Stream only: no download,
 * no licence line ("From your family's photos"). No home server, BipPic not linked or not reachable: the
 * source has nothing, [OurVideosSource.available] is false and nothing about it is shown (no error).
 */
object OurVideosParser {
    const val PATH = "/ours/v/"
    const val ATTRIBUTION = "From your family's photos"
    const val NOTE = "Stream only: it stays in your family's photos"
    private val ID = Regex("^[0-9a-fA-F-]{36}$")

    /** The video id of an item page ([origin] + /ours/v/<id>), or null. */
    fun idOf(url: String, origin: String?): String? {
        if (origin.isNullOrBlank()) return null
        val prefix = origin.trimEnd('/') + PATH
        if (!url.startsWith(prefix)) return null
        return url.removePrefix(prefix).substringBefore('?').takeIf { ID.matches(it) }
    }

    /** A path from the home server made absolute on [origin]; anything pointing elsewhere is refused. */
    fun absolute(origin: String, path: String?): String? {
        val p = path?.trim().orEmpty()
        val o = origin.trimEnd('/')
        return when {
            p.startsWith("/") && !p.startsWith("//") -> o + p
            p.startsWith("$o/") -> p
            else -> null
        }
    }

    /** The /ours answer: (available, items newest first). */
    fun list(o: JSONObject, origin: String): Pair<Boolean, List<SourceItem>> {
        if (!o.optBoolean("available")) return false to emptyList()
        val arr = o.optJSONArray("items") ?: return true to emptyList()
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { x -> item(x, origin) } }
        return true to items.sortedByDescending { it.publishedMs ?: 0L }
    }

    /** One video (from the list, or /ours/v/{id} with its "stream"). */
    fun item(o: JSONObject, origin: String): SourceItem? {
        val id = o.optString("id").takeIf { ID.matches(it) } ?: return null
        val url = absolute(origin, o.optString("url"))?.takeIf { idOf(it, origin) == id } ?: return null
        val caption = o.optString("caption")
        val by = if (o.isNull("by")) "" else o.optString("by")
        val taken = o.optLong("takenMs").takeIf { it > 0 }
        val stream = if (o.isNull("stream")) null else absolute(origin, o.optString("stream"))
        val author = by.ifBlank { "Your family" }
        return SourceItem(
            url = url, source = SourceId.OURS, title = o.optString("title").ifBlank { "Video" }, author = author,
            authorUrl = null, thumbnail = if (o.isNull("thumbnail")) null else absolute(origin, o.optString("thumbnail")),
            durationSec = o.optLong("durationSec").coerceAtLeast(0), description = caption,
            publishedText = null, publishedMs = taken,
            credit = Credit(SourceId.OURS, author, Licence.FAMILY, url, ATTRIBUTION, downloadAllowed = false, note = NOTE),
            kids = KidsInfo(trust = 100, kidsPool = true),
            streams = listOfNotNull(stream?.let { SourceStream(it, StreamKind.MUXED, mime = "video/mp4", label = "Stream") }),
        )
    }

    private fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    /** Search by title, date or place (and whose it is): every word of [query] must appear. */
    fun matches(item: SourceItem, query: String): Boolean {
        val words = fold(query).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return false
        val text = fold(listOf(item.title, item.description, item.author).joinToString(" "))
        return words.all { it in text }
    }
}

/**
 * The [Source] for "Our videos". [fetch] asks the home server (a path such as "/ours"; it throws when the
 * server can't be reached), [origin] is the home server's https://host[:port] (null: no home server),
 * [who] is the current profile (each profile has its own set: a kid gets the kids set).
 */
class OurVideosSource(
    private val fetch: (String) -> JSONObject,
    private val origin: () -> String?,
    private val who: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) : Source {
    override val id = SourceId.OURS

    private val _available = MutableStateFlow(false)
    /** True once the home server said it has the family's videos (the shelf and the "Ours" chip show then). */
    val available: StateFlow<Boolean> = _available

    private data class Cached(val key: String, val at: Long, val items: List<SourceItem>)
    @Volatile private var cached: Cached? = null

    override fun owns(url: String): Boolean = OurVideosParser.idOf(url, origin()) != null

    /** The family's videos, newest first ([fresh]: ask again now). Empty when there are none to ask. */
    fun all(fresh: Boolean = false): List<SourceItem> {
        // A guest is a visitor: the family's own videos are for the family (owner's rule: nothing outside the family).
        if (app.bipplay.data.Profiles.isGuest) return emptyList<SourceItem>().also { _available.value = false }
        val base = origin() ?: return emptyList<SourceItem>().also { _available.value = false }
        val key = who() + "@" + base
        cached?.let { if (!fresh && it.key == key && clock() - it.at < 60_000) return it.items }
        val (ok, items) = runCatching { OurVideosParser.list(fetch("/ours"), base) }.getOrDefault(false to emptyList())
        _available.value = ok && items.isNotEmpty()
        cached = Cached(key, clock(), items)
        return items
    }

    override fun search(query: String, kids: Boolean): List<SourceItem> = all().filter { OurVideosParser.matches(it, query) }

    override fun featured(kids: Boolean): List<SourceItem> = all()

    override fun details(url: String): SourceItem? {
        if (app.bipplay.data.Profiles.isGuest) return null
        val base = origin() ?: return null
        val vid = OurVideosParser.idOf(url, base) ?: return null
        return OurVideosParser.item(fetch(OurVideosParser.PATH + vid), base)
    }
}
