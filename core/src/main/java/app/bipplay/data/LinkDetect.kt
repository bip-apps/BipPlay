package app.bipplay.data

import app.bipplay.sources.ArchiveParser
import app.bipplay.sources.CommonsParser
import app.bipplay.sources.NasaParser
import app.bipplay.sources.PeerTubeParser

/**
 * A link pasted into the search box (owner, 2026-12-03): when it is a video we can play (YouTube,
 * an allowlisted PeerTube instance, the Internet Archive, NASA, Wikimedia Commons) the search screen
 * offers "Open this video?" instead of searching the link's text. Plain Kotlin, unit-tested.
 */
object LinkDetect {
    enum class Kind { VIDEO, CHANNEL, PLAYLIST }
    enum class Site(val label: String) { YOUTUBE("YouTube"), PEERTUBE("PeerTube"), ARCHIVE("Internet Archive"), NASA("NASA"), COMMONS("Wikimedia Commons") }

    data class Link(val url: String, val kind: Kind, val site: Site)

    private val ytId = Regex("^[A-Za-z0-9_-]{11}$")
    private val ytHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com", "www.youtube-nocookie.com")

    /** [text]: what was typed or pasted (one link, maybe with spaces around). [peertubeHosts]: the allowlist. */
    fun detect(text: String, peertubeHosts: Collection<String> = emptyList()): Link? {
        val raw = text.trim()
        if (raw.isEmpty() || raw.any { it.isWhitespace() }) return null
        val url = when {
            raw.startsWith("https://", ignoreCase = true) -> raw
            raw.startsWith("http://", ignoreCase = true) -> "https://" + raw.substring(7)   // HTTPS only
            Regex("^(www\\.|m\\.|music\\.)?(youtube\\.com|youtu\\.be)/", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> "https://$raw"
            else -> return null
        }
        val rest = url.substring(8)
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        val path = "/" + rest.substringAfter('/', "").substringBefore('#')
        youtube(host, path)?.let { return it }
        val clean = "https://$host" + path
        return when {
            NasaParser.idOf(clean) != null -> Link(clean.substringBefore('?'), Kind.VIDEO, Site.NASA)
            ArchiveParser.idOf(clean) != null -> Link(ArchiveParser.PAGE + ArchiveParser.idOf(clean), Kind.VIDEO, Site.ARCHIVE)
            CommonsParser.titleOf(clean) != null -> Link(clean.substringBefore('?'), Kind.VIDEO, Site.COMMONS)
            PeerTubeParser.idOf(clean, peertubeHosts.map { it.lowercase() }.toSet()) != null -> Link(clean.substringBefore('?'), Kind.VIDEO, Site.PEERTUBE)
            else -> null
        }
    }

    private fun param(path: String, name: String): String? =
        path.substringAfter('?', "").split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.takeIf { it.isNotEmpty() }

    private fun video(id: String?) = id?.takeIf { ytId.matches(it) }?.let { Link("https://www.youtube.com/watch?v=$it", Kind.VIDEO, Site.YOUTUBE) }

    private fun youtube(host: String, path: String): Link? {
        if (host == "youtu.be") return video(path.removePrefix("/").substringBefore('?').substringBefore('/'))
        if (host !in ytHosts) return null
        val p = path.substringBefore('?')
        return when {
            p == "/watch" -> video(param(path, "v"))
            p.startsWith("/shorts/") || p.startsWith("/live/") || p.startsWith("/embed/") || p.startsWith("/v/") ->
                video(p.split('/').getOrNull(2))
            p == "/playlist" -> param(path, "list")?.takeIf { Regex("^[A-Za-z0-9_-]+$").matches(it) }
                ?.let { Link("https://www.youtube.com/playlist?list=$it", Kind.PLAYLIST, Site.YOUTUBE) }
            p.startsWith("/@") -> p.split('/')[1].takeIf { it.length > 1 }
                ?.let { Link("https://www.youtube.com/$it", Kind.CHANNEL, Site.YOUTUBE) }
            p.startsWith("/channel/") -> p.split('/').getOrNull(2)?.takeIf { it.startsWith("UC") }
                ?.let { Link("https://www.youtube.com/channel/$it", Kind.CHANNEL, Site.YOUTUBE) }
            p.startsWith("/c/") || p.startsWith("/user/") -> p.split('/').getOrNull(2)?.takeIf { it.isNotEmpty() }
                ?.let { Link("https://www.youtube.com" + p.split('/').take(3).joinToString("/"), Kind.CHANNEL, Site.YOUTUBE) }
            else -> null
        }
    }
}
