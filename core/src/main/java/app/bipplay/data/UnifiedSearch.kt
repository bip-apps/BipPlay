package app.bipplay.data

import android.util.Log
import app.bipplay.sources.KidDecision
import app.bipplay.sources.KidVerdict
import app.bipplay.sources.KidsScore
import app.bipplay.sources.SearchFilter
import app.bipplay.sources.SourceId
import app.bipplay.sources.SourceItem
import app.bipplay.sources.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.Page
import java.io.IOException

/**
 * The kids rules for the legal sources (docs/SOURCES.md): the home server judges a kid's results
 * while it can be reached (it stays the authority), the phone's own score ([KidsScore]) when away.
 */
object KidsSearch {
    private const val TAG = "KidsSearch"

    class Judged(val refused: Boolean, val verdicts: List<Pair<SourceItem, KidVerdict>>)

    /** The word that makes a kid's search harmful, or null. */
    fun harmful(query: String): String? = KidsScore.harmfulQuery(query, KidsWords.current)

    private fun phone(query: String?, items: List<SourceItem>): Judged {
        val base = KidsGuard.kidLevel()
        val level = query?.let { KidsScore.searchLevel(it, base, KidsWords.current) } ?: base
        val family = KidsGuard.family()
        val verdicts = items.map { KidsScore.assess(KidsScore.candidate(it), level, KidsWords.current, family) }
        // A doubtful search: at most 3 at once (what the family approved isn't counted), as on the server.
        val capped = KidsScore.capDoubtful(query, verdicts, KidsWords.current) { i -> verdicts[i].score >= 100 }
        return Judged(false, items.zip(capped))
    }

    /** [purpose]: "search" (logged for the weekly report, server only), "play" or "browse". */
    fun judge(query: String?, items: List<SourceItem>, purpose: String): Judged {
        if (!Profiles.isKid) return Judged(false, items.map { it to KidVerdict(KidDecision.SHOW, 100, emptyList()) })
        if (Settings.serverConfigured) {
            try {
                val answer = ServerClient.kidsCheckItems(query, purpose, items)
                if (answer.refused) return Judged(true, emptyList())
                return Judged(false, items.map { item ->
                    val (d, note) = answer.decisions[item.url] ?: ("hide" to null)
                    val decision = when (d) {
                        "show" -> KidDecision.SHOW; "note" -> KidDecision.NOTE; "hold" -> KidDecision.HOLD
                        else -> KidDecision.HIDE
                    }
                    item to KidVerdict(decision, if (decision == KidDecision.HIDE) 0 else 50, listOf("home server"), note = note)
                })
            } catch (e: IOException) {
                // Server away (or too old for this check): the phone's own rules.
                Log.i(TAG, "kids check on the phone: ${e.message}")
            }
        }
        return phone(query, items)
    }

    /** Before a source item plays for a kid: shown → plays; held → "Ask a parent"; else refused. */
    fun checkPlay(item: SourceItem) {
        if (!Profiles.isKid) return
        val v = judge(null, listOf(item), "play").verdicts.firstOrNull()?.second
        when (v?.decision) {
            KidDecision.SHOW, KidDecision.NOTE -> return
            KidDecision.HOLD -> throw KidsGuard.NotForKids("This one needs a parent's OK first.", askParent = true)
            else -> throw KidsGuard.NotForKids("This video is not for kids.")
        }
    }

    /** Ideas when a search was harmful or found nothing safe: the kid's own topics, then everyday ones. */
    fun ideas(p: FamilyProfile = Profiles.current.value): List<String> {
        val french = p.languages.firstOrNull() == "FR"
        val mine = p.topics.map { KidsCatalog.topicLabel(it, french) }
        val everyday = if (french) listOf("espace", "animaux", "dinosaures", "volcans", "trains", "dessin")
        else listOf("space", "animals", "dinosaurs", "volcanoes", "trains", "drawing")
        return (mine + everyday).distinct().take(6)
    }
}

/**
 * Search across YouTube and the legal sources, merged and labelled by source, with the hybrid
 * kids rules (owner, 2026-12-02: kids can search; "Ask a parent" only when nothing safe is found).
 */
object UnifiedSearch {
    private const val TAG = "UnifiedSearch"

    /** Instead of an error for a kid: a gentle line, ideas to tap, and a few safe videos. */
    data class SomethingElse(val message: String, val ideas: List<String>, val featured: List<VideoItem>)

    data class Result(val items: List<ResultItem>, val nextPage: Page?, val somethingElse: SomethingElse? = null)

    private fun refusedByServer(e: Throwable?) = e is KidsGuard.NotForKids && !e.askParent ||
        (e is ServerClient.ServerException && !e.askParent && e.message.orEmpty().contains("something else"))

    suspend fun search(
        query: String,
        filter: SearchFilter,
        onPrimary: suspend (List<ResultItem>) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val kid = Profiles.isKid
        if (kid && KidsSearch.harmful(query) != null) {
            // Tells the parents as a refused search would (best effort), never an error for the kid.
            if (Settings.serverConfigured) runCatching { ServerClient.kidsCheckItems(query, "search", emptyList()) }
            return@withContext Result(emptyList(), null, somethingElse("Let's look for something else!"))
        }
        coroutineScope {
            val yt = if (filter.includesYouTube) async { runCatching { YouTube.search(query) } } else null
            val src = if (filter.sources.isNotEmpty()) async { runCatching { sources(query, filter.sources, kid) } } else null
            val ytRes = yt?.await()
            // For adults only: deliver useful primary results while remaining sources are still
            // loading. Kids always wait for the combined safety decision before anything is shown.
            if (!kid && src != null) {
                val primary = ytRes?.getOrNull()?.items.orEmpty()
                    .filterNot { it is ResultItem.Video && it.item.held }
                if (primary.isNotEmpty()) onPrimary(primary)
            }
            val srcRes = src?.await()
            if (kid && (refusedByServer(ytRes?.exceptionOrNull()) || srcRes?.getOrNull()?.refused == true)) {
                return@coroutineScope Result(emptyList(), null, somethingElse("Let's look for something else!"))
            }
            if ((ytRes == null || ytRes.isFailure) && (srcRes == null || srcRes.isFailure)) {
                throw (ytRes?.exceptionOrNull() ?: srcRes?.exceptionOrNull() ?: IOException("Nothing to search"))
            }
            ytRes?.exceptionOrNull()?.let { Log.w(TAG, "YouTube search failed: ${it.message}") }
            val ytItems = ytRes?.getOrNull()?.items.orEmpty()
            val found = srcRes?.getOrNull()
            val ytShown = ytItems.filterNot { it is ResultItem.Video && it.item.held }
            val ytHeld = ytItems.filter { it is ResultItem.Video && it.item.held }
            val shown = merge(ytShown, found?.shown.orEmpty().map { ResultItem.Video(it) })
            when {
                !kid -> Result(shown, ytRes?.getOrNull()?.nextPage)
                shown.isNotEmpty() -> Result(shown, ytRes?.getOrNull()?.nextPage)
                // Nothing safe: the held-back ones, each with "Ask a parent".
                ytHeld.isNotEmpty() || found?.held.orEmpty().isNotEmpty() ->
                    Result(ytHeld + found?.held.orEmpty().map { ResultItem.Video(it) }, null)
                else -> Result(emptyList(), null, somethingElse("I couldn't find something safe for that. How about one of these?"))
            }
        }
    }

    /** The TV: the legal sources' results that may be shown (all sources; kids rules applied). */
    suspend fun sourceVideos(query: String): List<VideoItem> {
        if (Profiles.isKid && KidsSearch.harmful(query) != null) return emptyList()
        return sources(query, SourceId.entries, Profiles.isKid).shown
    }

    private class Found(val shown: List<VideoItem>, val held: List<VideoItem>, val refused: Boolean = false)

    private suspend fun sources(query: String, ids: List<SourceId>, kid: Boolean): Found {
        val items = Sources.search(query, ids, kids = kid)
        if (!kid) return Found(items.map { Sources.toVideo(it) }, emptyList())
        val judged = KidsSearch.judge(query, items, "search")
        if (judged.refused) return Found(emptyList(), emptyList(), refused = true)
        return Found(
            judged.verdicts.filter { it.second.shown }.map { (item, v) -> Sources.toVideo(item, v.note) },
            judged.verdicts.filter { it.second.decision == KidDecision.HOLD }.map { (item, _) -> Sources.toVideo(item).copy(held = true) },
        )
    }

    /** YouTube first, then one source result after every two YouTube ones (all of them, in turn). */
    fun <T> merge(youtube: List<T>, others: List<T>): List<T> {
        if (youtube.isEmpty()) return others
        if (others.isEmpty()) return youtube
        val out = ArrayList<T>(youtube.size + others.size)
        var o = 0
        youtube.forEachIndexed { i, y ->
            out += y
            if (i % 2 == 1 && o < others.size) out += others[o++]
        }
        while (o < others.size) out += others[o++]
        return out
    }

    private suspend fun somethingElse(message: String): SomethingElse {
        val featured = runCatching {
            val items = Sources.featured(listOf(SourceId.BLENDER, SourceId.NASA), kids = true)
            KidsSearch.judge(null, items, "browse").verdicts.filter { it.second.shown }.map { Sources.toVideo(it.first) }.take(8)
        }.getOrDefault(emptyList())
        return SomethingElse(message, KidsSearch.ideas(), featured)
    }
}
