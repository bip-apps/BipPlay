package app.bipplay.data

/**
 * Plain words for problems and empty screens (owner, 2026-12-04: "easy, friendly, never stuck").
 * Phone and TV both draw these with [app.bipplay.ui.ErrorMessage] / [app.bipplay.ui.EmptyMessage].
 * Plain Kotlin, so the wording rules are unit-tested.
 */
object Friendly {
    /**
     * One problem, said kindly. [canCheck]: "Check everything" may help (a connection or engine problem,
     * not a video that simply isn't available). [tech]: the original text, shown only behind "Details".
     */
    data class Problem(
        val emoji: String,
        val title: String,
        val detail: String,
        val canCheck: Boolean = true,
        val tech: String? = null,
    )

    /** An empty screen: a picture, a short title, and what to do next. */
    data class Empty(val emoji: String, val title: String, val hint: String?)

    private val TECHNICAL = Regex(
        """exception|http \d{3}|server error \d|errno|java\.|kotlin\.|org\.|\bnull\b|\bjson\b|stack|socket""",
        RegexOption.IGNORE_CASE,
    )

    fun problem(message: String?): Problem {
        val raw = message?.trim().orEmpty()
        val m = raw.lowercase()
        fun has(vararg words: String) = words.any { it in m }
        val keep = raw.takeIf { it.isNotEmpty() }
        return when {
            has("no internet", "unable to resolve host", "failed to connect", "network is unreachable",
                "timeout", "timed out", "connection reset", "connection refused") ->
                Problem("📶", "No connection right now",
                    "Check the Wi-Fi or mobile data, then try again.", tech = keep)
            has("captcha", "not a bot", "blocking this network", "too many requests", "rate limiting", "asking for verification") ->
                Problem("⏳", "YouTube needs a short break",
                    "Too many requests from this network. BipPlay already tried its other ways; " +
                        "try again in a few minutes, or pick another video.", tech = keep)
            has("age-restricted") ->
                Problem("🔞", "This video is age-restricted",
                    "It can't be watched without a YouTube account.", canCheck = false)
            has("not available in your country") ->
                Problem("🌍", "Not available in your country",
                    "The owner of this video doesn't show it here.", canCheck = false)
            has("viewer discretion") ->
                Problem("🙈", "Not played", raw, canCheck = false)
            has("private video", "video is private", "has been removed", "was removed", "video unavailable",
                "content is not available", "this content is not available") ->
                Problem("🙈", "This video isn't available",
                    "It may be private, or removed by its owner.", canCheck = false, tech = keep)
            has("token") && has("rejected") ->
                Problem("🔑", "The home server doesn't know this device",
                    "Pair this device again: Settings → Home server.", tech = keep)
            has("home server is not set up") ->
                Problem("🏠", "No home server yet",
                    "This needs the home server. BipPlay still plays videos without it.", tech = keep)
            has("home server unreachable", "server error 502", "server error 503", "server error 504", "home server error") ->
                Problem("🏠", "The home server didn't answer",
                    "It may be restarting. BipPlay keeps working without it; try again in a minute.", tech = keep)
            raw.isEmpty() || TECHNICAL.containsMatchIn(raw) || raw.length > 160 ->
                Problem("🤔", "That didn't work",
                    "Something went wrong on the way. Try again; if it keeps happening, Check everything.",
                    tech = keep)
            // Already a plain sentence (kids rules, parent messages…): say it as it is.
            else -> Problem("🤔", "That didn't work", raw, canCheck = false)
        }
    }

    /** "No playlists yet.\n\nMake one here…" → title + hint, with a picture that fits the words. */
    fun empty(message: String): Empty {
        val text = message.trim()
        val split = text.indexOf("\n\n").takeIf { it > 0 }
            ?: text.indexOf('\n').takeIf { it > 0 }
            ?: text.indexOf(". ").takeIf { it > 0 }?.plus(1)
        val title = (if (split != null) text.substring(0, split) else text).trim()
        val hint = split?.let { text.substring(it).trim().ifEmpty { null } }
        val m = text.lowercase()
        fun has(vararg words: String) = words.any { it in m }
        val emoji = when {
            has("parent") -> "🙋"
            has("liked", "like") -> "👍"
            has("playlist") -> "🎵"
            has("download") -> "⬇️"
            has("podcast") -> "🎙️"
            has("subscri", "channel") -> "📺"
            has("result", "nothing called", "search") -> "🔍"
            has("server") -> "🏠"
            has("history") -> "🕘"
            has("deleted") -> "🗑️"
            else -> "🌱"
        }
        return Empty(emoji, title, hint)
    }
}
