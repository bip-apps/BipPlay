package app.bipplay.data

import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

/** A recommended video and why it was picked ("Because you like Science"). */
data class Recommendation(val video: VideoItem, val reason: String, val score: Double, val mood: String? = null)

/**
 * BipPlay's own "For you" algorithm. Runs on the phone; nothing leaves it except the
 * YouTube searches themselves.
 *
 * 1. Taste profile = the interests the user picked, re-weighted by watch history
 *    (watched to the end ++, more than half +, closed in the first seconds −) and
 *    per-channel affinity from the same history.
 * 2. Candidates = searches for the strongest interests (rotated every refresh, plus a
 *    couple of exploration picks) + latest uploads of subscribed channels.
 * 3. Score = interest match × freshness + popularity + channel affinity; then remove
 *    watched / "not interested" / blocked, and keep at most 2 per channel in the top 20.
 */
object Recommender {
    private const val TAG = "Recommender"

    /** New interests the home server noticed (shown as "Add … to your interests?"). */
    val suggestions = kotlinx.coroutines.flow.MutableStateFlow<List<ServerClient.SuggestedInterest>>(emptyList())

    /** Mood shelves of the server's feed (😌 Chill, 🎓 Learn, ...), empty without the server. */
    val moodShelves = kotlinx.coroutines.flow.MutableStateFlow<List<ServerClient.MoodShelf>>(emptyList())
    private const val DAY_MS = 86_400_000.0

    /** Interest weights and channel affinities learned from watch history. */
    data class Profile(val interestWeight: Map<String, Double>, val channelWeight: Map<String, Double>)

    fun profile(
        interests: List<Interest>,
        history: List<HistoryEntry>,
        likes: Collection<LikedVideo> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): Profile {
        val weights = interests.associate { it.id to 1.0 }.toMutableMap()
        val channels = mutableMapOf<String, Double>()
        for (h in history) {
            val ageDays = (now - h.watchedAt) / DAY_MS
            if (ageDays > 90) continue
            val decay = exp(-ageDays / 30.0) // last month counts most
            val ratio = if (h.durationMs > 0) h.positionMs.toDouble() / h.durationMs else 0.0
            val signal = when {
                ratio >= 0.9 -> 2.0
                ratio >= 0.5 -> 1.0
                h.durationMs > 60_000 && h.positionMs in 1..10_000 -> -1.0 // closed quickly
                else -> 0.2
            } * decay
            val title = h.title.lowercase()
            interests.forEach { i -> if (i.keywords.any { it.isNotBlank() && it in title }) weights[i.id] = weights.getValue(i.id) + signal }
            if (h.uploader.isNotBlank()) channels[h.uploader] = (channels[h.uploader] ?: 0.0) + signal
        }
        // An explicit like/dislike says more than any watch: +3 / -3, fading over ~2 months.
        for (l in likes) {
            val decay = exp(-((now - l.updatedAt) / DAY_MS) / 60.0)
            val signal = (if (l.rating > 0) 3.0 else -3.0) * decay
            val title = l.title.lowercase()
            interests.forEach { i -> if (i.keywords.any { it.isNotBlank() && it in title }) weights[i.id] = weights.getValue(i.id) + signal }
            if (l.uploader.isNotBlank()) channels[l.uploader] = (channels[l.uploader] ?: 0.0) + signal
        }
        return Profile(weights.mapValues { it.value.coerceAtLeast(0.1) }, channels)
    }

    /**
     * Builds the "For you" list. [round] changes which searches are used, so each refresh
     * brings new videos.
     */
    suspend fun forYou(subscriptionUrls: List<String>, round: Int): List<Recommendation> {
        if (Profiles.isKid) return forKid(round)
        if (Profiles.isGuest) {
            // A guest gets a feed from their own picks on this phone, never the household's.
            suggestions.value = emptyList()
            moodShelves.value = emptyList()
            return onPhone(subscriptionUrls, round)
        }
        // The home server prepares a bigger feed in the background; use it when available.
        if (Settings.syncEnabled && Settings.serverConfigured) {
            val prepared = runCatching { fromServer(refresh = round > 1, round = round) }
                .onFailure { Log.w(TAG, "server feed unavailable: ${it.message}") }
                .getOrNull()
            if (!prepared.isNullOrEmpty()) return prepared
        }
        return onPhone(subscriptionUrls, round)
    }

    /** Server feed, re-filtered with what changed on the phone since it was built. */
    private suspend fun fromServer(refresh: Boolean, round: Int): List<Recommendation>? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val feed = ServerClient.feed(refresh)
            val dismissed = InterestStore.state.value.dismissedSuggestions
            val custom = InterestStore.state.value.custom.map { it.lowercase() }.toSet()
            suggestions.value = feed.suggestions.filter { it.label !in dismissed && it.query.lowercase() !in custom }
            moodShelves.value = feed.shelves
            val ageH = (System.currentTimeMillis() - feed.generatedAt) / 3_600_000.0
            if (feed.generatedAt <= 0 || ageH > 24) return@withContext null
            val state = InterestStore.state.value
            val likes = LikeStore.likes.value
            val watched = HistoryStore.history.value
                .filter { it.durationMs > 0 && it.positionMs > it.durationMs * 0.8 }.map { it.url }.toSet()
            val random = Random(round * 31L)
            val n = feed.items.size.coerceAtLeast(1)
            val recs = feed.items.mapIndexedNotNull { index, (video, reason) ->
                val skip = video.url in watched || video.url in state.notInterested ||
                    (likes[video.url]?.rating ?: 0) < 0 || video.uploader in state.blockedChannels
                // Keep the server's order, with a little shuffle so each refresh feels new.
                if (skip) null else Recommendation(video, reason, (n - index).toDouble() / n + random.nextDouble() * 0.25,
                    mood = feed.moods[video.url])
            }
            Log.i(TAG, "for-you from server: ${recs.size} items, ${"%.1f".format(ageH)} h old, building=${feed.building}")
            diversify(recs.sortedByDescending { it.score })
        }

    private suspend fun onPhone(subscriptionUrls: List<String>, round: Int): List<Recommendation> = coroutineScope {
        val state = InterestStore.state.value
        val interests = InterestStore.interests(state)
        val history = HistoryStore.history.value
        val likes = LikeStore.likes.value
        val profile = profile(interests, history, likes.values)
        val random = Random(round * 7919L + System.currentTimeMillis() / DAY_MS.toLong())

        // Strongest interests first, rotated by round; plus 2 random ones for exploration.
        val ranked = interests.sortedByDescending { profile.interestWeight[it.id] ?: 1.0 }
        val strong = ranked.take(5)
        val explore = (ranked - strong.toSet()).shuffled(random).take(2)
        val searches = (strong + explore).mapNotNull { i ->
            if (i.queries.isEmpty()) null else i to i.queries[(round + random.nextInt(i.queries.size)) % i.queries.size]
        }

        val gate = Semaphore(4)
        val fromInterests = searches.map { (interest, query) ->
            async {
                gate.withPermit {
                    runCatching {
                        YouTube.search(query).items.filterIsInstance<ResultItem.Video>().map { interest to it.item }
                    }.onFailure { Log.w(TAG, "search failed for ${interest.id}: ${it.message}") }
                        .getOrDefault(emptyList())
                }
            }
        }
        val fromSubs = async {
            if (subscriptionUrls.isEmpty()) emptyList()
            else runCatching { YouTube.feed(subscriptionUrls.shuffled(random).take(15)).take(40) }.getOrDefault(emptyList())
        }

        val watched = history.filter { it.durationMs > 0 && it.positionMs > it.durationMs * 0.8 }.map { it.url }.toSet()
        val now = System.currentTimeMillis()
        val candidates = LinkedHashMap<String, Recommendation>()

        fun consider(video: VideoItem, interest: Interest?, fromSubscription: Boolean) {
            if (video.url in watched || video.url in state.notInterested) return
            if ((likes[video.url]?.rating ?: 0) < 0) return
            if (video.uploader in state.blockedChannels) return
            if (video.durationSec <= 0) return // live streams / unknown
            if (Settings.hideShorts && video.isShort) return
            val title = video.title.lowercase()
            // Credit the best matching interest even for subscription videos.
            val match = interest ?: interests.filter { i -> i.keywords.any { it.isNotBlank() && it in title } }
                .maxByOrNull { profile.interestWeight[it.id] ?: 1.0 }
            val interestScore = match?.let { profile.interestWeight[it.id] ?: 1.0 } ?: if (fromSubscription) 1.0 else 0.3
            val ageDays = video.uploadedEpochMs?.let { (now - it) / DAY_MS }
            val freshness = ageDays?.let { exp(-it / 45.0) } ?: 0.4
            val popularity = if (video.views > 0) (ln(video.views + 10.0) / ln(10.0) / 7.0).coerceAtMost(1.2) else 0.2
            val channel = ((profile.channelWeight[video.uploader] ?: 0.0) / 4.0).coerceIn(-0.5, 1.0)
            val score = interestScore * (0.55 + 0.45 * freshness) + 0.35 * popularity + 0.5 * channel +
                (if (fromSubscription) 0.4 else 0.0) + random.nextDouble() * 0.15
            val reason = when {
                fromSubscription -> "New from ${video.uploader}"
                channel > 0.3 -> "From ${video.uploader}, a channel you watch"
                match != null -> "Because you like ${match.label}"
                else -> "Suggested for you"
            }
            val previous = candidates[video.url]
            if (previous == null || previous.score < score) candidates[video.url] = Recommendation(video, reason, score)
        }

        fromInterests.awaitAll().flatten().forEach { (interest, video) -> consider(video, interest, false) }
        fromSubs.await().forEach { consider(it, null, true) }

        diversify(candidates.values.sortedByDescending { it.score }).also {
            Log.i(TAG, "for-you interests=${interests.size} searches=${searches.size} candidates=${candidates.size} shown=${it.size}")
        }
    }

    /**
     * A kid's "For you": the home server's feed (built from the kid's channels and topics), or,
     * when the server can't be reached or has nothing yet, the same idea on the phone: the
     * latest videos of the kid's channels, topics they like first, channels they watch next.
     * Nothing outside the kid's channels is ever searched.
     */
    private suspend fun forKid(round: Int): List<Recommendation> {
        if (Settings.serverConfigured) {
            val prepared = runCatching { fromServer(refresh = round > 1, round = round) }
                .onFailure { Log.w(TAG, "kid feed from server unavailable: ${it.message}") }
                .getOrNull()
            if (!prepared.isNullOrEmpty()) return prepared
        }
        return kidOnPhone(Profiles.current.value, round)
    }

    private suspend fun kidOnPhone(me: FamilyProfile, round: Int): List<Recommendation> {
        val channels = KidsCatalog.channels(me)
        if (channels.isEmpty()) return emptyList()
        val history = HistoryStore.history.value
        val likes = LikeStore.likes.value
        val state = InterestStore.state.value
        val taste = profile(emptyList(), history, likes.values)
        // Topics a parent chose, plus up to 3 learned from what the kid enjoys (same rule as the server).
        val learned = channels.flatMap { c ->
            val w = taste.channelWeight[c.name] ?: 0.0
            if (w > 0) c.topics.map { it to w } else emptyList()
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
            .filterValues { it >= 1.5 }.entries.sortedByDescending { it.value }.take(3).map { it.key }
        val liked = me.topics.toSet() + learned
        val random = Random(round * 7919L + System.currentTimeMillis() / DAY_MS.toLong())
        fun affinity(name: String) = ((taste.channelWeight[name] ?: 0.0) / 4.0).coerceIn(-0.5, 1.0)
        // At most 15 channel lookups: liked topics and watched channels first, then a varied mix.
        val chosen = channels.sortedByDescending { c ->
            (if (c.topics.any { it in liked }) 1.5 else 0.0) + affinity(c.name) + random.nextDouble()
        }.take(15)
        val byUrl = chosen.associateBy { it.url.trimEnd('/') }
        val videos = YouTube.feed(chosen.map { it.url })
        val watched = history.filter { it.durationMs > 0 && it.positionMs > it.durationMs * 0.8 }.map { it.url }.toSet()
        val now = System.currentTimeMillis()
        val recs = videos.mapNotNull { v ->
            if (v.url in watched || v.url in state.notInterested || (likes[v.url]?.rating ?: 0) < 0) return@mapNotNull null
            if (v.durationSec <= 0 || (Settings.hideShorts && v.isShort)) return@mapNotNull null
            val c = byUrl[v.uploaderUrl?.trimEnd('/')] ?: chosen.firstOrNull { it.name.equals(v.uploader, ignoreCase = true) }
            val topic = c?.topics?.firstOrNull { it in liked }
            val freshness = v.uploadedEpochMs?.let { exp(-((now - it) / DAY_MS) / 45.0) } ?: 0.4
            val popularity = if (v.views > 0) (ln(v.views + 10.0) / ln(10.0) / 7.0).coerceAtMost(1.2) else 0.2
            val score = (if (topic != null) 1.0 else 0.5) * (0.55 + 0.45 * freshness) + 0.35 * popularity +
                0.5 * affinity(v.uploader) + random.nextDouble() * 0.15
            val reason = when {
                topic != null -> "Because you like ${KidsCatalog.topicLabel(topic).lowercase()} · ${v.uploader}"
                c?.pick == true -> "Picked for you: ${c.name}"
                else -> "New from ${v.uploader}"
            }
            Recommendation(v, reason, score)
        }
        return diversify(recs.sortedByDescending { it.score }).also {
            Log.i(TAG, "kid for-you on phone: channels=${chosen.size} videos=${videos.size} shown=${it.size}")
        }
    }

    /** At most 2 videos per channel in the top 20; the rest follow in score order. */
    private fun diversify(sorted: List<Recommendation>): List<Recommendation> {
        val top = mutableListOf<Recommendation>()
        val rest = mutableListOf<Recommendation>()
        val perChannel = mutableMapOf<String, Int>()
        for (r in sorted) {
            val n = perChannel[r.video.uploader] ?: 0
            if (top.size < 20 && n < 2) { top += r; perChannel[r.video.uploader] = n + 1 } else rest += r
        }
        return top + rest
    }
}
