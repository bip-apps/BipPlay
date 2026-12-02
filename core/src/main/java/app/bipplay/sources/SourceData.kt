package app.bipplay.sources

import app.bipplay.data.StreamKind
import org.json.JSONArray
import org.json.JSONObject

/**
 * The source rules that are data, not code (the JSON files in core/src/main/assets/sources): Blender's film
 * list, the Internet Archive collection allowlist, PeerTube instances, suggested podcast feeds,
 * Wikimedia Commons kids categories. Plain parsing, unit-tested.
 */
data class ArchiveCollection(
    val id: String,
    val name: String,
    val trust: Int,
    val watchWithoutLicence: Boolean,
    val downloadWithoutLicence: Boolean,
    val kids: Boolean,
)

data class ArchiveRules(val licensedTrust: Int, val collections: List<ArchiveCollection>) {
    fun collection(ids: Collection<String>): ArchiveCollection? = collections.firstOrNull { it.id in ids }

    companion object {
        fun parse(json: String): ArchiveRules {
            val o = JSONObject(json)
            val arr = o.getJSONArray("collections")
            return ArchiveRules(o.optInt("licensedTrust", 50), (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                ArchiveCollection(it.getString("id"), it.getString("name"), it.optInt("trust", 50),
                    it.optBoolean("watchWithoutLicence"), it.optBoolean("downloadWithoutLicence"), it.optBoolean("kids"))
            })
        }
    }
}

data class PeerTubeInstance(val host: String, val name: String, val trust: Int, val kids: Boolean)

object PeerTubeInstances {
    fun parse(json: String): List<PeerTubeInstance> {
        val arr = JSONObject(json).getJSONArray("instances")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            PeerTubeInstance(it.getString("host").lowercase(), it.getString("name"), it.optInt("trust", 50), it.optBoolean("kids"))
        }
    }
}

data class PodcastSuggestion(
    val url: String,
    val aliases: List<String>,
    val name: String,
    val publisher: String,
    val ads: Boolean,
    val kids: Boolean,
) {
    fun matches(feedUrl: String): Boolean {
        val k = PodcastSuggestions.key(feedUrl)
        return PodcastSuggestions.key(url) == k || aliases.any { PodcastSuggestions.key(it) == k }
    }
}

object PodcastSuggestions {
    fun parse(json: String): List<PodcastSuggestion> {
        val arr = JSONObject(json).getJSONArray("suggested")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            PodcastSuggestion(it.getString("url"), strings(it.optJSONArray("aliases")), it.getString("name"),
                it.optString("publisher"), it.optBoolean("ads", true), it.optBoolean("kids"))
        }
    }

    /** Feed URLs compared without scheme, "www." or a trailing slash. */
    fun key(url: String): String = url.trim().lowercase().removePrefix("https://").removePrefix("http://")
        .removePrefix("www.").trimEnd('/')
}

/** Commons kids categories: an allow word in one category, no deny word in any. */
class CommonsKids(allow: List<String>, deny: List<String>) {
    private val allow = allow.map { it.lowercase().trim() }.filter { it.isNotEmpty() }
    private val deny = deny.map { it.lowercase().trim() }.filter { it.isNotEmpty() }

    private fun words(category: String): String =
        " " + category.lowercase().removePrefix("category:").replace(Regex("[^\\p{L}\\p{N}-]+"), " ").trim() + " "

    fun allowed(categories: List<String>): Boolean {
        if (categories.isEmpty()) return false
        val all = categories.map(::words)
        if (all.any { c -> deny.any { " $it " in c } }) return false
        return all.any { c -> allow.any { " $it " in c } }
    }

    companion object {
        fun parse(json: String): CommonsKids {
            val o = JSONObject(json)
            return CommonsKids(strings(o.getJSONArray("allow")), strings(o.getJSONArray("deny")))
        }
    }
}

/** Blender Foundation's open movies: a fixed list with direct links and a licence each. */
object BlenderFilms {
    fun parse(json: String): List<SourceItem> {
        val arr = JSONObject(json).getJSONArray("films")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { f ->
            val lic = f.getJSONObject("licence")
            val licence = Licence.fromUrl(lic.optString("url"))?.copy(name = lic.getString("name")) ?: return@mapNotNull null
            val streams = f.getJSONArray("streams").let { s ->
                (0 until s.length()).map { s.getJSONObject(it) }.mapNotNull { st ->
                    val url = SourceText.https(st.getString("url")) ?: return@mapNotNull null
                    SourceStream(url, StreamKind.MUXED, st.optString("mime"), st.optInt("height"), codec = st.optString("codec"),
                        size = st.optLong("size", -1), label = st.optString("label"))
                }
            }
            if (streams.isEmpty()) return@mapNotNull null
            val title = f.getString("title")
            val page = f.getString("page")
            val attribution = f.getString("attribution")
            SourceItem(
                url = page,
                source = SourceId.BLENDER,
                title = title,
                author = "Blender Foundation",
                authorUrl = "https://studio.blender.org/films/",
                thumbnail = f.optString("thumbnail").ifBlank { null },
                durationSec = f.optLong("durationSec"),
                description = f.optString("description"),
                publishedText = f.optInt("year").takeIf { it > 0 }?.toString(),
                publishedMs = null,
                credit = Credit(SourceId.BLENDER, "Blender Foundation", licence, page,
                    "$title · $attribution · ${licence.name}", downloadAllowed = true),
                kids = KidsInfo(trust = 95, madeForKids = f.optString("minLevel") == "little",
                    minLevel = f.optString("minLevel").ifBlank { null }),
                streams = streams,
            )
        }
    }
}

internal fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
