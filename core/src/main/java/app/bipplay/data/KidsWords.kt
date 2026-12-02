package app.bipplay.data

import android.content.Context

/**
 * The home server's kids word rules (server/bipplay_server/kidsafe.py), on the phone, for when the
 * server can't be reached (owner, 2026-11-25: kids keep searching away from home). The lists are
 * the server's own, copied into assets/kids_words.json (a server test checks they're equal);
 * the matching ([WordRules]) works the same way: no accents, no case, letter tricks undone
 * ("s3xy"), harmless phrases ("killer whale") removed first, whole words only.
 *
 * The server also checks a video's meaning and its picture; the phone can't, so away from home the
 * safety score ([app.bipplay.sources.KidsScore]) leans on the source's trust and the
 * kid's level instead.
 */
object KidsWords {
    private lateinit var appContext: Context
    @Volatile private var rules: WordRules? = null

    fun init(context: Context) { appContext = context.applicationContext }

    /** The loaded lists (strict when they can't be read: then only approved channels pass). */
    val current: WordRules
        get() = rules ?: runCatching {
            WordRules.parse(appContext.assets.open("kids_words.json").bufferedReader().use { it.readText() })
        }.getOrElse { WordRules.STRICT }.also { rules = it }

    fun normalize(text: String): String = WordRules.normalize(text)

    /** A word that refuses a kid's search, or null. */
    fun hard(text: String): String? = current.hard(text)
    fun soft(text: String): String? = current.soft(text)
    fun kidSignal(text: String): Boolean = current.kidSignal(text)

    /** "volcanoes" -> "volcanoes for kids" (in the kid's language), like the server. */
    fun kidQuery(query: String, languages: List<String>): String = current.kidQuery(query, languages)

    /** Away from home: a video from another channel may show only if it looks made for kids and
     *  has no risky word in what the kid sees (title and channel name). */
    fun safeAway(title: String, uploader: String): Boolean {
        val text = "$title $uploader"
        return hard(text) == null && soft(text) == null && kidSignal(text)
    }
}
