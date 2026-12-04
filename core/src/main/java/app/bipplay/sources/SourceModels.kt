package app.bipplay.sources

import app.bipplay.data.StreamKind

/**
 * Legal, safe video and audio sources besides YouTube (see docs/SOURCES.md). Each one is a
 * [Source]: search, featured, item details, playable streams, licence and attribution, whether
 * downloads are allowed, and what the kids rules need to know. Plain Kotlin (parsers are
 * unit-tested with recorded answers in core/src/test/resources/sources).
 *
 * Not here on purpose (docs/SOURCES.md, "Left out"): Vimeo, Dailymotion, Odysee/LBRY, Rumble,
 * BitChute, Khan Academy direct, British Pathé, paid services.
 */
enum class SourceId(val label: String) {
    NASA("NASA"),
    BLENDER("Blender open movies"),
    ARCHIVE("Internet Archive"),
    COMMONS("Wikimedia Commons"),
    PEERTUBE("PeerTube"),
    PODCAST("Podcast"),
    /** The family's own videos, from its BipPic photo library through the home server (family only, [OurVideos]). */
    OURS("Our videos"),
    ;

    companion object {
        fun of(name: String?): SourceId? = entries.firstOrNull { it.name == name }
    }
}

/** The search screen's filter: everything, YouTube only, or one source. */
enum class SearchFilter(val label: String, val source: SourceId?) {
    ALL("All", null),
    YOUTUBE("YouTube", null),
    NASA("NASA", SourceId.NASA),
    ARCHIVE("Archive", SourceId.ARCHIVE),
    COMMONS("Commons", SourceId.COMMONS),
    PEERTUBE("PeerTube", SourceId.PEERTUBE),
    PODCASTS("Podcasts", SourceId.PODCAST),
    OURS("Ours", SourceId.OURS),
    ;

    val includesYouTube: Boolean get() = this == ALL || this == YOUTUBE

    /** The sources this filter searches (Blender's films come with "All"). */
    val sources: List<SourceId>
        get() = when (this) {
            ALL -> SourceId.entries
            YOUTUBE -> emptyList()
            else -> listOfNotNull(source)
        }
}

enum class LicenceKind(val free: Boolean) {
    PUBLIC_DOMAIN(true),
    CC0(true),
    CC_BY(true),
    CC_BY_SA(true),
    CC_BY_ND(true),
    CC_BY_NC(true),
    CC_BY_NC_SA(true),
    CC_BY_NC_ND(true),
    /** Shown freely by the collection that holds it (e.g. Prelinger Archives on the Internet Archive). */
    COLLECTION_PERMISSION(false),
    /** Published by its own creator for anyone to watch or hear (PeerTube, podcast feeds). */
    CREATOR_PUBLISHED(false),
    /** The family's own video ("Our videos"): no licence to show, never shared outside the family. */
    FAMILY_OWN(false),
}

data class Licence(val kind: LicenceKind, val name: String, val url: String? = null) {
    val free: Boolean get() = kind.free

    companion object {
        val NASA = Licence(LicenceKind.PUBLIC_DOMAIN, "Public domain (NASA media)",
            "https://www.nasa.gov/nasa-brand-center/images-and-media/")

        /** "Our videos": the family's own (no licence line is shown for it). */
        val FAMILY = Licence(LicenceKind.FAMILY_OWN, "Your family's video")

        /**
         * A Creative Commons or Public Domain Mark licence from its URL, or null when the URL is
         * anything else (an item with no clear free licence is not shown, see [ArchiveParser]).
         */
        fun fromUrl(raw: String?): Licence? {
            val url = raw?.trim().orEmpty()
            if (url.isEmpty()) return null
            val u = url.lowercase().removePrefix("https://").removePrefix("http://").removePrefix("www.")
            if (!u.startsWith("creativecommons.org/")) return null
            val path = u.removePrefix("creativecommons.org/").trimEnd('/')
            val clean = "https://creativecommons.org/$path/"
            return when {
                path.startsWith("publicdomain/mark") -> Licence(LicenceKind.PUBLIC_DOMAIN, "Public Domain Mark", clean)
                path.startsWith("publicdomain/zero") -> Licence(LicenceKind.CC0, "CC0", clean)
                path.startsWith("licenses/publicdomain") -> Licence(LicenceKind.PUBLIC_DOMAIN, "Public domain (CC dedication)", clean)
                path.startsWith("licenses/") -> {
                    val parts = path.removePrefix("licenses/").split('/')
                    val kind = ccKind(parts.getOrNull(0).orEmpty()) ?: return null
                    val version = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                    Licence(kind, "CC " + parts[0].uppercase() + (version?.let { " $it" } ?: ""), clean)
                }
                else -> null
            }
        }

        private fun ccKind(code: String): LicenceKind? = when (code) {
            "by" -> LicenceKind.CC_BY
            "by-sa" -> LicenceKind.CC_BY_SA
            "by-nd" -> LicenceKind.CC_BY_ND
            "by-nc" -> LicenceKind.CC_BY_NC
            "by-nc-sa" -> LicenceKind.CC_BY_NC_SA
            "by-nc-nd" -> LicenceKind.CC_BY_NC_ND
            else -> null
        }

        /** Wikimedia's short names ("CC BY-SA 4.0", "Public domain", "CC0"), with the URL if known. */
        fun fromShortName(name: String?, url: String?): Licence? {
            val n = name?.trim().orEmpty()
            if (n.isEmpty()) return null
            fromUrl(url)?.let { return it.copy(name = n) }
            val low = n.lowercase()
            return when {
                low.startsWith("cc0") -> Licence(LicenceKind.CC0, n, url)
                low.startsWith("public domain") || low == "pd" || low.startsWith("pd-") -> Licence(LicenceKind.PUBLIC_DOMAIN, n, url)
                low.startsWith("cc by") || low.startsWith("cc-by") -> {
                    val code = low.removePrefix("cc").removePrefix("-").trim().substringBefore(' ')
                    Licence(ccKind(code) ?: LicenceKind.CC_BY, n, url)
                }
                // Other free licences on Commons (GFDL, FAL, OGL...): free, attribution shown.
                low.startsWith("gfdl") || low.startsWith("fal") || low.startsWith("ogl") || low.startsWith("attribution") ->
                    Licence(LicenceKind.CC_BY_SA, n, url)
                else -> null
            }
        }
    }
}

/** Who made it, under which licence, and the words to show in the player. */
data class Credit(
    val source: SourceId,
    val author: String,
    val licence: Licence,
    /** Where the item lives (opened from the credit line). */
    val pageUrl: String,
    /** The full line shown under the player, e.g. "Sintel · © Blender Foundation · CC BY 3.0 · via …". */
    val attribution: String,
    /** Offline copies are allowed for this item (licence or the source says so). */
    val downloadAllowed: Boolean,
    /** Plain words, e.g. "Contains sponsor messages" or "Downloads are turned off by the creator". */
    val note: String? = null,
)

/** What the kids rules need to know about an item (see [KidsScore]). */
data class KidsInfo(
    /** How much the source / collection / instance / feed is trusted, 0..100. */
    val trust: Int,
    /** The source itself marks it adult or sensitive (PeerTube nsfw / nsfwFlags, itunes:explicit). */
    val adult: Boolean = false,
    val adultReason: String? = null,
    /** The source says it is made for kids (a kids collection, an allowlisted kids category...). */
    val madeForKids: Boolean = false,
    /** Structurally inside the kids pool of this source (Commons kids categories, ad-free kids feeds,
     *  PeerTube local videos of a kids-allowed instance...). False = never for kids unless a parent approves. */
    val kidsPool: Boolean = true,
    /** The youngest level it is for ("little", "kid", "older"), when the source knows (Blender films). */
    val minLevel: String? = null,
    val hasAds: Boolean = false,
)

/** One playable file or manifest. */
data class SourceStream(
    val url: String,
    val kind: StreamKind,
    val mime: String = "",
    val height: Int = 0,
    val width: Int = 0,
    val codec: String = "",
    val bitrate: Int = 0,
    val size: Long = -1,
    /** An HLS manifest (PeerTube without plain files). */
    val hls: Boolean = false,
    /** A label for the download dialog, e.g. "480p WebM" or "MP3". */
    val label: String = "",
)

data class SourceItem(
    /** The item's own page (the key everywhere: history, likes, the player). */
    val url: String,
    val source: SourceId,
    val title: String,
    val author: String,
    /** The author's page or collection / feed (what a parent approves). */
    val authorUrl: String?,
    val thumbnail: String?,
    val durationSec: Long,
    val description: String,
    val publishedText: String?,
    val publishedMs: Long?,
    val credit: Credit,
    val kids: KidsInfo,
    /** Known already (Blender, podcasts); otherwise found with [Source.details]. */
    val streams: List<SourceStream> = emptyList(),
    val tags: List<String> = emptyList(),
    val isLive: Boolean = false,
)

/** One legal source. Implementations do their own polite networking ([SourceHttp]). */
interface Source {
    val id: SourceId

    /** True for this source's item pages. */
    fun owns(url: String): Boolean

    /** First page of results (null = nothing to look for, e.g. no podcast feeds added yet). */
    fun search(query: String, kids: Boolean): List<SourceItem>

    /** A few good items to start with (no query). */
    fun featured(kids: Boolean): List<SourceItem>

    /** Full details and streams of one item, or null if it is gone / no longer passes the rules. */
    fun details(url: String): SourceItem?
}

/** Text helpers shared by the parsers. */
internal object SourceText {
    private val TAG = Regex("<[^>]+>")
    private val SPACES = Regex("\\s+")

    /** HTML (Commons artist, PeerTube / podcast descriptions) to one line of plain text. */
    fun plain(html: String?): String {
        if (html.isNullOrBlank()) return ""
        val t = TAG.replace(html, " ")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        return SPACES.replace(t, " ").trim()
    }

    /** Plain HTTPS only (the app never makes clear-text requests): http:// is upgraded. */
    fun https(url: String?): String? {
        val u = url?.trim().orEmpty()
        return when {
            u.startsWith("https://") -> u
            u.startsWith("http://") -> "https://" + u.removePrefix("http://")
            u.startsWith("//") -> "https:$u"
            else -> null
        }
    }

    /** [https], with characters a URL can't carry as they are (NASA's file names have spaces) escaped. */
    fun httpsEscaped(url: String?): String? = https(url)?.replace(" ", "%20")?.replace("\"", "%22")
        ?.replace("<", "%3C")?.replace(">", "%3E")?.replace("|", "%7C")

    fun year(date: String?): String? = date?.trim()?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }

    fun epochMs(iso: String?): Long? = runCatching { java.time.Instant.parse(iso!!.trim()).toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDate.parse(iso!!.trim().take(10)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
}
