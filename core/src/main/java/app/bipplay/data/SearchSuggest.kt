package app.bipplay.data

import java.text.Normalizer

/**
 * Suggestions while typing, from this device only (owner, 2026-12-03: nothing is sent while typing).
 * Order: your searches (starting with what you typed, then a word starting with it, then containing it),
 * then your playlists, the channels you follow and the sources' names. Accents and case don't matter
 * ("ete" finds "Été"). Plain Kotlin, unit-tested.
 */
object SearchSuggest {
    enum class Kind { HISTORY, PLAYLIST, CHANNEL, SOURCE }

    /** [match]: the typed part inside [text] (start until end, exclusive), for highlighting; null = none. */
    data class Suggestion(val text: String, val kind: Kind, val match: IntRange?, val target: String? = null)

    /** A name to suggest, with what to open (a playlist id, a channel URL, a source filter name). */
    data class Named(val name: String, val target: String)

    /** One char folded on its own, so positions stay the same as in the original text. */
    private fun fold(c: Char): Char {
        val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).firstOrNull() ?: c
        return base.lowercaseChar()
    }

    fun fold(s: String): String = buildString(s.length) { s.forEach { append(fold(it)) } }

    /** 0 = starts with it, 1 = a word starts with it, 2 = contains it, null = no match; and where. */
    fun matchOf(text: String, typed: String): Pair<Int, IntRange>? {
        val t = fold(typed.trim())
        if (t.isEmpty()) return null
        val f = fold(text)
        if (f.startsWith(t)) return 0 to (0 until t.length)
        var i = f.indexOf(t)
        var first: Int? = null
        while (i >= 0) {
            if (first == null) first = i
            if (i > 0 && !f[i - 1].isLetterOrDigit()) return 1 to (i until i + t.length)
            i = f.indexOf(t, i + 1)
        }
        return first?.let { 2 to (it until it + t.length) }
    }

    fun suggest(
        typed: String,
        history: List<String>,
        playlists: List<Named> = emptyList(),
        channels: List<Named> = emptyList(),
        sources: List<Named> = emptyList(),
        limit: Int = 8,
    ): List<Suggestion> {
        val q = typed.trim()
        if (q.isEmpty()) return history.take(limit).map { Suggestion(it, Kind.HISTORY, null) }
        val out = ArrayList<Suggestion>()
        val seen = HashSet<String>()
        fun add(s: Suggestion) { if (out.size < limit && seen.add(fold(s.text))) out += s }

        // Your own searches first: the ones starting with it, then a word, then anywhere (newest first in each).
        history.mapNotNull { h -> matchOf(h, q)?.let { (rank, range) -> Triple(h, rank, range) } }
            .filterNot { fold(it.first) == fold(q) }
            .sortedBy { it.second }  // stable: newest first inside each rank
            .forEach { (h, _, range) -> add(Suggestion(h, Kind.HISTORY, range)) }

        fun names(list: List<Named>, kind: Kind) =
            list.mapNotNull { n -> matchOf(n.name, q)?.let { (rank, range) -> Triple(n, rank, range) } }
                .sortedBy { it.second }
                .forEach { (n, _, range) -> add(Suggestion(n.name, kind, range, n.target)) }
        names(playlists, Kind.PLAYLIST)
        names(channels, Kind.CHANNEL)
        names(sources, Kind.SOURCE)
        return out
    }

    // ------------------------------------------------------------------ "Did you mean"

    /** Edit distance with swapped neighbours counted once (Damerau, optimal string alignment). */
    fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    private val wordSplit = Regex("[^\\p{L}\\p{N}]+")

    /**
     * A corrected search from words already known on this device (your searches, titles you watched,
     * playlists, channels), or null. Each word of 4+ letters that isn't known is replaced by the most
     * frequent known word at most 1 edit away (2 for words of 7+ letters). No network, no dictionary.
     */
    fun didYouMean(query: String, known: List<String>): String? {
        val counts = HashMap<String, Int>()
        val spelled = HashMap<String, String>()
        known.forEach { text ->
            text.split(wordSplit).filter { it.length >= 3 }.forEach { w ->
                val k = fold(w)
                counts[k] = (counts[k] ?: 0) + 1
                spelled.putIfAbsent(k, w.lowercase())
            }
        }
        if (counts.isEmpty()) return null
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        var changed = false
        val fixed = words.map { w ->
            val k = fold(w)
            if (k.length < 4 || k in counts || k.any { it.isDigit() }) return@map w
            val max = if (k.length >= 7) 2 else 1
            val best = counts.keys.asSequence()
                .filter { kotlin.math.abs(it.length - k.length) <= max }
                .map { it to distance(k, it) }
                .filter { it.second in 1..max }
                .sortedWith(compareBy<Pair<String, Int>> { it.second }.thenByDescending { counts[it.first] ?: 0 })
                .firstOrNull()?.first
            if (best != null) { changed = true; spelled[best] ?: best } else w
        }
        return if (changed) fixed.joinToString(" ") else null
    }
}
