package app.bipplay.sources

import app.bipplay.data.WordRules

/** How strict the kids rules are for one kid (a parent's choice, else from the age). */
enum class KidLevel(val id: String) {
    LITTLE("little"),
    KID("kid"),
    OLDER("older"),
    ;

    /** One step stricter (a doubtful search gets the kids' side of it). */
    val stricter: KidLevel get() = when (this) { OLDER -> KID; else -> LITTLE }

    companion object {
        fun of(id: String?): KidLevel = entries.firstOrNull { it.id == id } ?: KID
    }
}

enum class KidDecision {
    /** Shown at once. */
    SHOW,
    /** Older kids: shown, with a small note ("Some scenes may be intense"). */
    NOTE,
    /** Not shown in results; listed with "Ask a parent" only when nothing safe was found. */
    HOLD,
    /** Never shown. */
    HIDE,
}

data class KidVerdict(
    val decision: KidDecision,
    val score: Int,
    val reasons: List<String>,
    /** A strong reason (adult flag, HARD word, age limit, a parent's block): never near the line. */
    val strong: Boolean = false,
    val note: String? = null,
) {
    val shown: Boolean get() = decision == KidDecision.SHOW || decision == KidDecision.NOTE

    /** Close to the line (for the parents' weekly report): shown with a note, held, or hidden for a weak reason. */
    val nearLine: Boolean get() = decision == KidDecision.NOTE || decision == KidDecision.HOLD ||
        (decision == KidDecision.HIDE && !strong && score >= 20)
}

/** What the score looks at for one video (from YouTube or a [Source]). */
data class KidCandidate(
    val url: String,
    val title: String,
    val channel: String,
    val channelUrl: String?,
    /** "youtube" or a [SourceId] name. */
    val source: String,
    /** The source / collection / instance / feed trust, 0..100 (unknown YouTube channel: 50). */
    val trust: Int,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val adult: Boolean = false,
    val adultReason: String? = null,
    val ageLimit: Int = 0,
    val madeForKids: Boolean = false,
    /** Inside the source's kids pool (Commons kids categories, ad-free kids feeds, local PeerTube videos...). */
    val kidsPool: Boolean = true,
    val minLevel: String? = null,
    val isLive: Boolean = false,
)

/** What the family already decided (parent approvals and blocks, the kid's topics). */
data class FamilySignals(
    /** Channels / feeds / collections a parent approved, and the kid's BipPlay picks: (url, name). */
    val approved: List<Pair<String, String>> = emptyList(),
    /** Single videos a parent allowed. */
    val approvedItems: Set<String> = emptySet(),
    /** Channels or videos a parent blocked (urls or names). */
    val blocked: Set<String> = emptySet(),
    /** Words of the kid's favourite topics ("space", "animals"...). */
    val topics: List<String> = emptyList(),
)

/**
 * The hybrid kids search (owner, 2026-12-02: "a large pool: all is permitted, only the restricted
 * is not allowed"; "safe for kids but not forbidding everything; hold back only for a real reason").
 * One safety score per result, from the kids word rules, the source's own flags, the source's
 * trust, the channel's reputation in the family, and the kid's level:
 *
 * - little (3-6): approved first; anything else only with a very high score.
 * - kid (7-12): everything in the included sources; only clear risks hidden; unknown channels pass
 *   with a good score.
 * - older (13-17): open with blocks: everything except clearly unsafe; borderline gets a note.
 *
 * The home server stays the authority when it can be reached (it adds the meaning model and the
 * thumbnail check); this is the phone's own judgement, used when it is away, and for the sources.
 * Plain Kotlin, unit-tested (KidsScoreTest). Mirrored on the server in sources_safety.py.
 */
object KidsScore {
    /** Never for kids, whatever else (also never added as sources: see docs/SOURCES.md). */
    val EXCLUDED_SOURCES = setOf("vimeo", "dailymotion", "odysee", "lbry", "rumble", "bitchute", "khanacademy",
        "britishpathe", "nebula", "curiositystream")

    const val LITTLE_SHOW = 85
    const val LITTLE_HOLD = 60
    const val KID_SHOW = 55
    const val KID_HOLD = 35
    const val OLDER_NOTE = 35

    /** The word that makes a kid's search harmful (then: "Let's look for something else"), or null. */
    fun harmfulQuery(query: String, words: WordRules): String? = words.hard(query)

    /** A doubtful search ("scary stories") runs one level stricter, as on the server. */
    fun searchLevel(query: String, level: KidLevel, words: WordRules): KidLevel =
        if (words.soft(query) != null) level.stricter else level

    /** A doubtful search shows at most this many results at once (as the server's DOUBTFUL_SHOWN). */
    const val DOUBTFUL_SHOWN = 3

    /**
     * A doubtful [query]: of the [verdicts] shown, keep the [DOUBTFUL_SHOWN] best scores (what the family
     * approved isn't counted); the rest are hidden quietly, no parent asked. Same order as given.
     */
    fun capDoubtful(query: String?, verdicts: List<KidVerdict>, words: WordRules,
                    approved: (Int) -> Boolean = { false }): List<KidVerdict> {
        if (query == null || words.soft(query) == null) return verdicts
        val shown = verdicts.indices.filter { i ->
            !approved(i) && verdicts[i].decision.let { it == KidDecision.SHOW || it == KidDecision.NOTE }
        }
        val keep = shown.sortedWith(compareBy({ -verdicts[it].score }, { it })).take(DOUBTFUL_SHOWN).toSet()
        return verdicts.mapIndexed { i, v ->
            if (i in shown && i !in keep) v.copy(decision = KidDecision.HIDE,
                reasons = v.reasons + "doubtful search: only $DOUBTFUL_SHOWN at once") else v
        }
    }

    private fun key(s: String?) = s.orEmpty().trim().trimEnd('/').lowercase()

    private fun matches(list: Collection<Pair<String, String>>, url: String?, name: String): Boolean {
        val u = key(url)
        val n = key(name)
        return list.any { (lu, ln) -> (u.isNotEmpty() && key(lu) == u) || (n.isNotEmpty() && key(ln) == n) }
    }

    fun assess(c: KidCandidate, level: KidLevel, words: WordRules, family: FamilySignals = FamilySignals()): KidVerdict {
        val blockedKeys = family.blocked.map(::key).toSet()
        if (key(c.url) in blockedKeys || key(c.channelUrl).let { it.isNotEmpty() && it in blockedKeys } ||
            key(c.channel).let { it.isNotEmpty() && it in blockedKeys }) {
            return KidVerdict(KidDecision.HIDE, 0, listOf("a parent blocked it"), strong = true)
        }
        if (c.source.lowercase() in EXCLUDED_SOURCES) return KidVerdict(KidDecision.HIDE, 0, listOf("excluded source"), strong = true)
        // The family's own videos ("Our videos", the family TV set BipPic already curated): a trusted family
        // source, like a parent's approval (a parent's block above, or a clearly-not-for-kids word, still hide it).
        if (c.source == SourceId.OURS.name) {
            val hardWord = words.hard(listOf(c.title, c.channel, c.description).joinToString(" "))
            return if (hardWord != null) KidVerdict(KidDecision.HIDE, 0, listOf("word: $hardWord"), strong = true)
            else KidVerdict(KidDecision.SHOW, 100, listOf("the family's own video"))
        }
        if (c.adult) return KidVerdict(KidDecision.HIDE, 0, listOf(c.adultReason ?: "marked adult by the source"), strong = true)
        if (c.ageLimit > 0) return KidVerdict(KidDecision.HIDE, 0, listOf("age limit"), strong = true)

        val visible = listOf(c.title, c.channel, c.tags.joinToString(" ")).joinToString(" ")
        val hard = words.hard(visible)
        // A parent's yes (the channel, the feed, the collection, or this video) beats the score,
        // never the clear "no" above or a clearly-not-for-kids word.
        if (c.url in family.approvedItems || matches(family.approved, c.channelUrl, c.channel)) {
            return if (hard != null) KidVerdict(KidDecision.HIDE, 0, listOf("word: $hard"), strong = true)
            else KidVerdict(KidDecision.SHOW, 100, listOf("a parent approved it"))
        }
        if (hard != null) return KidVerdict(KidDecision.HIDE, 0, listOf("word: $hard"), strong = true)
        if (!c.kidsPool) return KidVerdict(KidDecision.HIDE, 10, listOf("not in this source's kids pool"))
        val min = c.minLevel?.let(KidLevel::of)
        if (min != null && level.ordinal < min.ordinal) {
            return KidVerdict(KidDecision.HIDE, 30, listOf("for ${min.id} kids and up"))
        }

        val reasons = mutableListOf<String>()
        var score = c.trust.coerceIn(0, 100)
        reasons += "trust ${c.trust}"
        val soft = words.soft(visible)
        if (soft != null) { score -= 35; reasons += "word: $soft" }
        if (c.description.isNotBlank()) {
            words.hard(c.description)?.let { score -= 40; reasons += "description: $it" }
                ?: words.soft(c.description)?.let { score -= 10; reasons += "description: $it" }
        }
        val signal = words.kidSignal(visible)
        if (signal) { score += 15; reasons += "kid signal" }
        if (c.madeForKids) { score += 20; reasons += "made for kids (source)" }
        val lifts = family.approved.map { it.second }.filter { it.length >= 4 } + family.topics.filter { it.length >= 3 }
        val text = WordRules.normalize(visible)
        if (lifts.any { WordRules.normalize(it).trim().let { w -> w.isNotEmpty() && " $w " in text } }) {
            score += 10; reasons += "close to what the family approved"
        }
        if (c.isLive) { score -= 15; reasons += "live" }
        score = score.coerceIn(0, 100)

        return when (level) {
            KidLevel.LITTLE -> when {
                score >= LITTLE_SHOW && soft == null -> KidVerdict(KidDecision.SHOW, score, reasons)
                score >= LITTLE_HOLD -> KidVerdict(KidDecision.HOLD, score, reasons + "not clearly for little kids")
                else -> KidVerdict(KidDecision.HIDE, score, reasons)
            }
            KidLevel.KID -> when {
                score >= KID_SHOW && soft == null -> KidVerdict(KidDecision.SHOW, score, reasons)
                score >= KID_HOLD -> KidVerdict(KidDecision.HOLD, score, reasons)
                else -> KidVerdict(KidDecision.HIDE, score, reasons)
            }
            KidLevel.OLDER -> when {
                soft != null || score < OLDER_NOTE ->
                    KidVerdict(KidDecision.NOTE, score, reasons, note = if (soft != null) "May include: $soft" else "Not checked by a parent yet")
                else -> KidVerdict(KidDecision.SHOW, score, reasons)
            }
        }
    }

    /** A [SourceItem] as the score sees it. */
    fun candidate(item: SourceItem) = KidCandidate(
        url = item.url, title = item.title, channel = item.author, channelUrl = item.authorUrl,
        source = item.source.name, trust = item.kids.trust, description = item.description, tags = item.tags,
        adult = item.kids.adult, adultReason = item.kids.adultReason, madeForKids = item.kids.madeForKids,
        kidsPool = item.kids.kidsPool, minLevel = item.kids.minLevel, isLive = item.isLive,
    )

    /** What a kid's search shows: what passes; the held ones only when nothing passed ("Ask a parent"). */
    data class Outcome<T>(val shown: List<Pair<T, KidVerdict>>, val held: List<Pair<T, KidVerdict>>, val nearLine: List<Pair<T, KidVerdict>>)

    fun <T> sort(items: List<T>, verdictOf: (T) -> KidVerdict): Outcome<T> {
        val judged = items.map { it to verdictOf(it) }
        val shown = judged.filter { it.second.shown }
        val held = judged.filter { it.second.decision == KidDecision.HOLD }
        return Outcome(shown, if (shown.isEmpty()) held else emptyList(), judged.filter { it.second.nearLine })
    }
}
