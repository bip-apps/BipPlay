package app.bipplay.data

import android.content.Context
import org.json.JSONObject
import java.text.Normalizer

/**
 * The home server's kids word rules (server/bipplay_server/kidsafe.py), on the phone, for when the
 * server can't be reached (owner, 2026-11-25: kids keep searching away from home). The lists are
 * the server's own, copied into assets/kids_words.json (a server test checks they're equal);
 * the matching works the same way: no accents, no case, letter tricks undone ("s3xy"), harmless
 * phrases ("killer whale") removed first, whole words only.
 *
 * The server also checks a video's meaning and its picture; the phone can't, so away from home it
 * is stricter on purpose: a video from a channel that isn't the kid's needs to look made for kids
 * and have no risky word at all (see [KidsGuard]).
 */
object KidsWords {
    private class Lists(val hard: List<String>, val soft: List<String>, val safe: List<String>,
                        val signals: List<String>, val suffix: Map<String, String>)

    private lateinit var appContext: Context
    @Volatile private var lists: Lists? = null

    fun init(context: Context) { appContext = context.applicationContext }

    private val LEET = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't',
        '@' to 'a', '$' to 's', '!' to 'i')
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}_+]+")
    private val MARKS = Regex("\\p{M}+")

    /** Same as kidsafe.normalize: " lower case words separated by one space ". */
    fun normalize(text: String): String {
        var t = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD).replace(MARKS, "")
        t = buildString(t.length) { t.forEach { append(LEET[it] ?: it) } }
        t = t.replace(NOT_WORD, " ").trim().replace(Regex("\\s+"), " ")
        return " $t "
    }

    private fun load(): Lists = lists ?: runCatching {
        val o = JSONObject(appContext.assets.open("kids_words.json").bufferedReader().use { it.readText() })
        fun words(key: String): List<String> {
            val a = o.getJSONArray(key)
            return (0 until a.length()).map { normalize(a.getString(it)) }.filter { it.isNotBlank() }
                .distinct().sortedByDescending { it.length }
        }
        val s = o.getJSONObject("suffix")
        Lists(words("hard"), words("soft"), words("safe"), words("signals"), s.keys().asSequence().associateWith { s.getString(it) })
    }.getOrElse {
        // No list: everything counts as doubtful, so only the kid's own channels pass.
        Lists(emptyList(), listOf(" "), emptyList(), emptyList(), emptyMap())
    }.also { lists = it }

    private fun hit(text: String, words: List<String>): String? {
        var t = normalize(text)
        for (p in load().safe) t = t.replace(p, " ")
        // "s e x": runs of single letters joined back into a word.
        val out = mutableListOf<String>()
        var run = ""
        for (tok in t.split(' ').filter { it.isNotEmpty() }) {
            if (tok.length == 1) run += tok else { if (run.isNotEmpty()) { out += run; run = "" }; out += tok }
        }
        if (run.isNotEmpty()) out += run
        val joined = " " + out.joinToString(" ") + " "
        return words.firstOrNull { it in t || it in joined }?.trim()
    }

    /** A word that refuses a kid's search, or null. */
    fun hard(text: String): String? = hit(text, load().hard)
    fun soft(text: String): String? = hit(text, load().soft)
    fun kidSignal(text: String): Boolean = hit(text, load().signals) != null

    /** "volcanoes" -> "volcanoes for kids" (in the kid's language), like the server. */
    fun kidQuery(query: String, languages: List<String>): String {
        if (kidSignal(query)) return query
        val sfx = load().suffix
        val lang = languages.firstOrNull { it in sfx } ?: "EN"
        return sfx[lang]?.let { "$query $it" } ?: query
    }

    /** Away from home: a video from another channel may show only if it looks made for kids and
     *  has no risky word in what the kid sees (title and channel name). */
    fun safeAway(title: String, uploader: String): Boolean {
        val text = "$title $uploader"
        return hard(text) == null && soft(text) == null && kidSignal(text)
    }
}
