package app.bipplay.data

import org.json.JSONObject
import java.text.Normalizer

/**
 * The kids word lists and their matching (the home server's kidsafe.py, on the phone). Plain
 * Kotlin so the kids rules can be unit-tested; [KidsWords] loads it from assets/kids_words.json.
 * Matching as on the server: no accents, no case, letter tricks undone ("s3xy"), harmless phrases
 * ("killer whale") removed first, whole words only, "s e x" joined back.
 */
class WordRules(
    hard: List<String>,
    soft: List<String>,
    safe: List<String>,
    signals: List<String>,
    val suffix: Map<String, String>,
    /** No word lists could be read: every text counts as doubtful (only approved channels pass). */
    private val strict: Boolean = false,
) {
    private val hard = compile(hard)
    private val soft = compile(soft)
    private val safe = compile(safe)
    private val signals = compile(signals)

    private fun hit(text: String, words: List<String>): String? {
        var t = normalize(text)
        for (p in safe) t = t.replace(p, " ")
        val out = mutableListOf<String>()
        var run = ""
        for (tok in t.split(' ').filter { it.isNotEmpty() }) {
            if (tok.length == 1) run += tok else { if (run.isNotEmpty()) { out += run; run = "" }; out += tok }
        }
        if (run.isNotEmpty()) out += run
        val joined = " " + out.joinToString(" ") + " "
        return words.firstOrNull { it in t || it in joined }?.trim()
    }

    /** A word that is clearly not for kids (refuses a search, hides a video), or null. */
    fun hard(text: String): String? = hit(text, hard)

    /** A word that is often harmless, sometimes not (lowers a video's score), or null. */
    fun soft(text: String): String? = if (strict) "unchecked" else hit(text, soft)

    fun kidSignal(text: String): Boolean = hit(text, signals) != null

    /** "volcanoes" -> "volcanoes for kids" (in the kid's language), like the server. */
    fun kidQuery(query: String, languages: List<String>): String {
        if (kidSignal(query)) return query
        val lang = languages.firstOrNull { it in suffix } ?: "EN"
        return suffix[lang]?.let { "$query $it" } ?: query
    }

    companion object {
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

        private fun compile(words: List<String>) =
            words.map(::normalize).filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }

        /** From kids_words.json (the server's lists). */
        fun parse(json: String): WordRules {
            val o = JSONObject(json)
            fun words(key: String): List<String> = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }
            val s = o.getJSONObject("suffix")
            return WordRules(words("hard"), words("soft"), words("safe"), words("signals"),
                s.keys().asSequence().associateWith { s.getString(it) })
        }

        /** No lists: everything counts as doubtful, so only approved channels pass. */
        val STRICT = WordRules(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), strict = true)
    }
}
