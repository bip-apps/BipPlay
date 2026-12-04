package app.bipplay.data

import android.content.Context
import app.bipplay.sources.FamilySignals
import app.bipplay.sources.KidCandidate
import app.bipplay.sources.KidLevel
import app.bipplay.sources.KidVerdict
import app.bipplay.sources.KidsScore
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** A kid-safe channel: one a parent added, or a BipPlay pick from kids_catalog.json. */
data class KidChannel(
    val url: String,
    val name: String,
    val lang: String = "",
    val minAge: Int = 0,
    val maxAge: Int = 17,
    val topics: List<String> = emptyList(),
    /** true = BipPlay picked it for the kid's age (a parent can remove it). */
    val pick: Boolean = false,
)

/**
 * The kid-safe channel list BipPlay suggests by age, shared with the home server
 * (core/src/main/assets/kids_catalog.json == server/bipplay_server/kids_catalog.json).
 * The phone uses it when the home server can't be reached, so suggestions and the rules
 * keep working.
 */
object KidsCatalog {
    private lateinit var appContext: Context

    private class Data(val topics: Map<String, List<String>>, val channels: List<KidChannel>)

    @Volatile private var data: Data? = null

    fun init(context: Context) { appContext = context.applicationContext }

    private fun load(): Data = data ?: runCatching {
        val o = JSONObject(appContext.assets.open("kids_catalog.json").bufferedReader().use { it.readText() })
        val t = o.getJSONObject("topics")
        val topics = t.keys().asSequence().associateWith { k ->
            val arr = t.getJSONArray(k); (0 until arr.length()).map { arr.getString(it) }
        }
        val arr = o.getJSONArray("channels")
        val channels = (0 until arr.length()).map { arr.getJSONObject(it) }.map { c ->
            val ts = c.getJSONArray("topics")
            KidChannel(c.getString("url"), c.getString("name"), c.getString("lang"), c.getInt("minAge"),
                c.getInt("maxAge"), (0 until ts.length()).map { ts.getString(it) }, pick = true)
        }
        Data(topics, channels)
    }.getOrElse { Data(emptyMap(), emptyList()) }.also { data = it }

    /** Topic ids in catalog order. */
    val topicIds: List<String> get() = load().topics.keys.toList()

    /** Topics that earn learning stars (same list as the server's family.LEARNING_TOPICS). */
    val LEARNING = setOf("science", "space", "maths", "coding", "world", "languages", "stories", "animals", "building")

    fun topicLabel(id: String, french: Boolean = false): String =
        load().topics[id]?.let { if (french) it.getOrNull(1) ?: it[0] else it[0] } ?: id

    /** Every catalog channel for this age and these languages (empty languages = all). */
    fun forAge(age: Int, languages: Collection<String>): List<KidChannel> =
        load().channels.filter { age in it.minAge..it.maxAge && (languages.isEmpty() || it.lang in languages) }

    /** The picks this kid gets now: for their age and languages, minus the ones a parent removed. */
    fun picks(p: FamilyProfile): List<KidChannel> {
        val age = p.age
        if (!p.isKid || age == null || !p.suggestions) return emptyList()
        return forAge(age, p.languages).filter { it.url !in p.blockedPicks }
    }

    /** Everything a kid may watch: channels a parent added, then BipPlay picks (same as the server). */
    fun channels(p: FamilyProfile): List<KidChannel> {
        if (!p.isKid) return emptyList()
        val topics = load().channels.associate { it.url to it.topics }
        val added = p.allowedChannels.map { (url, name) -> KidChannel(url, name, topics = topics[url].orEmpty()) }
        val have = added.map { it.url.trimEnd('/') }.toSet()
        return added + picks(p).filter { it.url.trimEnd('/') !in have }
    }
}

/**
 * Kids rules on the phone. The home server enforces them when it answers; these checks make the
 * same rules hold when the phone's own engines are used because the server can't be reached:
 * only the kid's channels, nothing age-restricted, bedtime and the daily limit.
 */
object KidsGuard {
    /** [askParent]: the kid may ask a parent (held back for a weak reason), shown with "Ask a parent". */
    class NotForKids(message: String, val askParent: Boolean = false) : IOException(message)

    private const val PREFS = "kids_time"
    private lateinit var appContext: Context

    fun init(context: Context) { appContext = context.applicationContext }

    /** No home server (yet: a kid's invite not used yet), or it can't be reached: the phone takes
     *  over for a kid, with only the kid's channels. */
    val serverDown: Boolean get() = !Settings.serverConfigured || !ServerClient.reachable

    fun onList(channels: List<KidChannel>, uploader: String?, uploaderUrl: String?): Boolean {
        val url = uploaderUrl.orEmpty().trimEnd('/')
        val name = uploader.orEmpty().trim()
        return channels.any {
            (url.isNotEmpty() && it.url.trimEnd('/') == url) ||
                (name.isNotEmpty() && it.name.trim().equals(name, ignoreCase = true))
        }
    }

    private fun mine() = KidsCatalog.channels(Profiles.current.value)

    /** The kid's strictness, as on the server (safety.level_of): a parent's choice, else from the age. */
    fun level(p: FamilyProfile = Profiles.current.value): String = p.level ?: when (val a = p.age) {
        null -> "kid"; in 0..6 -> "little"; in 7..12 -> "kid"; else -> "older"
    }

    fun kidLevel(p: FamilyProfile = Profiles.current.value): KidLevel = KidLevel.of(level(p))

    /** What the family decided, for the safety score: the kid's channels (added by a parent, and
     *  BipPlay picks), the picks a parent removed, the kid's favourite topics. */
    fun family(p: FamilyProfile = Profiles.current.value): FamilySignals = FamilySignals(
        approved = KidsCatalog.channels(p).map { it.url to it.name },
        blocked = p.blockedPicks.toSet(),
        topics = p.topics.flatMap { listOf(it, KidsCatalog.topicLabel(it), KidsCatalog.topicLabel(it, french = true)) }.distinct(),
    )

    /**
     * Away from home: the hybrid kids score ([KidsScore], owner 2026-12-02: "safe for kids but not
     * forbidding everything") on a YouTube video. Its channel counts as unknown (trust 50) unless a
     * parent added it or it is one of the kid's picks; the phone can't check meaning and pictures
     * like the server, so a kid needs a sign it's made for kids, the youngest need a parent's yes,
     * and older kids see everything without a clear risk.
     */
    fun youtubeVerdict(url: String, title: String?, uploader: String?, uploaderUrl: String?, ageLimit: Int = 0,
                       isLive: Boolean = false, level: KidLevel = kidLevel()): KidVerdict =
        KidsScore.assess(
            KidCandidate(url = url, title = title.orEmpty(), channel = uploader.orEmpty(), channelUrl = uploaderUrl,
                source = "youtube", trust = 50, ageLimit = ageLimit, isLive = isLive),
            level, KidsWords.current, family(),
        )

    private fun okAway(v: VideoItem, level: KidLevel): VideoItem? =
        youtubeVerdict(v.url, v.title, v.uploader, v.uploaderUrl, level = level).takeIf { it.shown }?.let { v.copy(note = it.note) }

    /** A kid's search while the server is away: refused for a clearly-not-for-kids word,
     *  else steered towards kids content in their language (like the server). */
    fun awayQuery(query: String): String {
        if (!Profiles.isKid) return query
        if (KidsWords.hard(query) != null) throw NotForKids("Let's search for something else!")
        return KidsWords.kidQuery(query, Profiles.current.value.languages)
    }

    fun allowed(uploader: String?, uploaderUrl: String?): Boolean =
        !Profiles.isKid || onList(mine(), uploader, uploaderUrl)

    fun channelAllowed(url: String): Boolean =
        !Profiles.isKid || mine().any { it.url.trimEnd('/') == url.trimEnd('/') }

    fun videos(list: List<VideoItem>, query: String? = null): List<VideoItem> {
        if (!Profiles.isKid) return list
        val channels = mine()
        val level = query?.let { KidsScore.searchLevel(it, kidLevel(), KidsWords.current) } ?: kidLevel()
        var doubtfulLeft = if (query != null && KidsWords.current.soft(query) != null) KidsScore.DOUBTFUL_SHOWN else Int.MAX_VALUE
        return list.mapNotNull {
            if (onList(channels, it.uploader, it.uploaderUrl)) it
            // A doubtful search: at most 3 from channels the family didn't approve (as on the server).
            else okAway(it, level)?.takeIf { doubtfulLeft-- > 0 }
        }
    }

    /** A kid's results while the server is away (a doubtful [query] makes the level one step stricter). */
    fun results(list: List<ResultItem>, query: String? = null): List<ResultItem> {
        if (!Profiles.isKid) return list
        val channels = mine()
        val level = query?.let { KidsScore.searchLevel(it, kidLevel(), KidsWords.current) } ?: kidLevel()
        var doubtfulLeft = if (query != null && KidsWords.current.soft(query) != null) KidsScore.DOUBTFUL_SHOWN else Int.MAX_VALUE
        return list.mapNotNull { r ->
            when (r) {
                is ResultItem.Video -> if (onList(channels, r.item.uploader, r.item.uploaderUrl)) r
                    else okAway(r.item, level)?.takeIf { doubtfulLeft-- > 0 }?.let { ResultItem.Video(it) }
                is ResultItem.Channel -> r.takeIf { onList(channels, r.item.name, r.item.url) }
                is ResultItem.Playlist -> r.takeIf { onList(channels, r.item.uploader, null) }
            }
        }
    }

    /** Throws [NotForKids] if a kid may not play [r]; returns it with related videos filtered. */
    fun check(r: Resolved): Resolved {
        if (!Profiles.isKid) return r
        if (r.ageLimit > 0) throw NotForKids("This video is not for kids.")
        // From the home server: it already checked this video for this kid (it may be a safe video
        // from a new channel). Without the server, only the kid's channels play.
        if (r.engine == Engine.SERVER) return r.copy(related = videos(r.related))
        // The legal sources are checked before they play (KidsSearch.checkPlay).
        if (r.origin != null) return r
        if (!allowed(r.uploader, r.uploaderUrl) &&
            !youtubeVerdict(r.url, r.title, r.uploader, r.uploaderUrl, r.ageLimit, r.isLive).shown) {
            throw NotForKids("This channel isn't on your list. Ask a parent to add it.")
        }
        return r.copy(related = videos(r.related))
    }

    // ---- time rules while the server is away -------------------------------------------------

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun today() = LocalDate.now(Settings.kidsZone).toString()

    /** The server's count of today's minutes (it includes the other devices). */
    fun serverSaw(minutesUsed: Double?) {
        if (!::appContext.isInitialized || minutesUsed == null) return
        val id = Profiles.currentId
        prefs().edit().putString(id, JSONObject().put("day", today()).put("serverMin", minutesUsed).put("localSec", 0).toString()).apply()
    }

    /** Seconds watched on this device (counted locally too, for when the server is away). */
    fun addWatched(seconds: Int) {
        if (!::appContext.isInitialized || !Profiles.isKid || seconds <= 0) return
        val id = Profiles.currentId
        val o = runCatching { JSONObject(prefs().getString(id, "{}")!!) }.getOrDefault(JSONObject())
        val fresh = if (o.optString("day") == today()) o else JSONObject().put("day", today()).put("serverMin", 0.0).put("localSec", 0)
        fresh.put("localSec", fresh.optInt("localSec") + seconds)
        prefs().edit().putString(id, fresh.toString()).apply()
    }

    fun minutesUsedToday(id: String = Profiles.currentId): Double {
        if (!::appContext.isInitialized) return 0.0
        val o = runCatching { JSONObject(prefs().getString(id, "{}")!!) }.getOrDefault(JSONObject())
        if (o.optString("day") != today()) return 0.0
        return o.optDouble("serverMin", 0.0) + o.optInt("localSec") / 60.0
    }

    /** Bedtime and daily limit from the rules saved on this device (server away). */
    fun localStatus(p: FamilyProfile = Profiles.current.value, now: LocalTime = LocalTime.now(Settings.kidsZone)): ServerClient.KidStatus {
        if (!p.isKid) return ServerClient.KidStatus(true, null, null)
        val used = minutesUsedToday(p.id)
        val from = p.bedtimeFrom
        val to = p.bedtimeTo
        if (from != null && to != null) {
            val local = now.format(DateTimeFormatter.ofPattern("HH:mm"))
            val sleeping = if (from > to) local >= from || local < to else local >= from && local < to
            if (sleeping) return ServerClient.KidStatus(false, "Bedtime ($from to $to). See you tomorrow!", 0.0, used)
        }
        if (p.dailyMinutes > 0 && used >= p.dailyMinutes) {
            return ServerClient.KidStatus(false, "Today's ${p.dailyMinutes} minutes are used up. See you tomorrow!", 0.0, used)
        }
        return ServerClient.KidStatus(true, null, if (p.dailyMinutes > 0) p.dailyMinutes - used else null, used)
    }
}
