package app.bipplay.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Content languages offered in the interest picker. */
enum class ContentLanguage(val label: String) {
    EN("English"), FR("Français"), AR("العربية"), KAB("Taqbaylit (Kabyle)"),
}

/**
 * One thing a user can like. [queries] are YouTube searches per language (KAB falls back to
 * the French query + "kabyle"). [keywords] (lowercase, any language) match video titles,
 * so watching a video can be credited to this interest.
 */
data class Subtopic(
    val id: String,
    val label: String,
    val queries: Map<ContentLanguage, String>,
    val keywords: List<String>,
)

data class Topic(val id: String, val label: String, val emoji: String, val subtopics: List<Subtopic>)

private fun sub(id: String, label: String, en: String, fr: String, ar: String, vararg keywords: String) =
    Subtopic(
        id, label,
        mapOf(ContentLanguage.EN to en, ContentLanguage.FR to fr, ContentLanguage.AR to ar),
        (keywords.toList() + en.lowercase() + fr.lowercase() + ar).distinct(),
    )

object InterestCatalog {
    val topics: List<Topic> = listOf(
        Topic("music", "Music", "🎵", listOf(
            sub("music.lofi", "Lofi & chill", "lofi chill beats", "musique lofi chill", "موسيقى لوفي هادئة", "lofi", "lo-fi", "chill"),
            sub("music.rap", "Rap & hip-hop", "rap music", "rap français", "راب عربي", "rap", "hip hop", "hip-hop"),
            sub("music.rock", "Rock & metal", "rock music", "musique rock", "موسيقى روك", "rock", "metal"),
            sub("music.pop", "Pop hits", "pop hits", "tubes pop", "أغاني بوب", "pop", "hits"),
            sub("music.classical", "Classical", "classical music", "musique classique", "موسيقى كلاسيكية", "classical", "classique", "piano", "mozart", "beethoven"),
            sub("music.maghreb", "Kabyle, Raï & Chaâbi", "kabyle music", "chanson kabyle", "أغاني قبائلية", "kabyle", "raï", "rai", "chaabi", "chaâbi", "amazigh"),
            sub("music.arabic", "Arabic music", "arabic music", "musique arabe", "أغاني عربية", "arabic", "arabe", "طرب"),
        )),
        Topic("gaming", "Gaming", "🎮", listOf(
            sub("gaming.news", "Game news & reviews", "video game review", "test jeu vidéo", "مراجعة لعبة", "review", "test", "gameplay"),
            sub("gaming.fps", "Shooters", "fps gameplay", "gameplay fps", "ألعاب تصويب", "fps", "call of duty", "valorant", "counter-strike"),
            sub("gaming.minecraft", "Minecraft", "minecraft", "minecraft fr", "ماين كرافت", "minecraft"),
            sub("gaming.fifa", "Football games", "ea fc gameplay", "ea fc gameplay fr", "فيفا", "fifa", "ea fc", "efootball"),
            sub("gaming.retro", "Retro games", "retro gaming", "rétro gaming", "ألعاب قديمة", "retro", "rétro", "nintendo", "snes"),
        )),
        Topic("tech", "Tech", "💻", listOf(
            sub("tech.phones", "Phones & gadgets", "smartphone review", "test smartphone", "مراجعة هاتف", "smartphone", "iphone", "samsung", "pixel", "review"),
            sub("tech.ai", "Artificial intelligence", "artificial intelligence explained", "intelligence artificielle", "الذكاء الاصطناعي", "ai", "ia", "chatgpt", "claude", "llm"),
            sub("tech.coding", "Programming", "programming tutorial", "tuto programmation", "تعلم البرمجة", "programming", "coding", "python", "kotlin", "javascript"),
            sub("tech.pc", "PC building", "pc build", "montage pc", "تجميع كمبيوتر", "pc", "gpu", "nvidia", "amd"),
        )),
        Topic("science", "Science", "🔬", listOf(
            sub("science.space", "Space", "space documentary", "documentaire espace", "وثائقي الفضاء", "space", "espace", "nasa", "planet", "planète"),
            sub("science.physics", "Physics", "physics explained", "physique expliquée", "الفيزياء", "physics", "physique", "quantum", "quantique"),
            sub("science.nature", "Nature & animals", "nature documentary", "documentaire animalier", "وثائقي طبيعة", "nature", "animals", "animaux", "wildlife"),
            sub("science.history", "History", "history documentary", "documentaire histoire", "وثائقي تاريخ", "history", "histoire", "تاريخ"),
        )),
        Topic("cooking", "Cooking", "🍳", listOf(
            sub("cooking.quick", "Quick recipes", "easy recipes", "recette facile", "وصفات سهلة", "recipe", "recette", "وصفة"),
            sub("cooking.maghreb", "Algerian & Maghreb food", "algerian food", "cuisine algérienne", "أكلات جزائرية", "algerian", "algérienne", "couscous", "جزائرية"),
            sub("cooking.baking", "Baking & desserts", "baking desserts", "pâtisserie", "حلويات", "baking", "pâtisserie", "cake", "gâteau"),
            sub("cooking.street", "Street food", "street food", "street food", "أكل الشارع", "street food"),
        )),
        Topic("sports", "Sports", "⚽", listOf(
            sub("sports.football", "Football", "football highlights", "résumé foot", "ملخص مباراة", "football", "foot", "goal", "but", "ملخص"),
            sub("sports.f1", "Formula 1", "f1 highlights", "f1 résumé", "فورمولا 1", "f1", "formula 1", "grand prix"),
            sub("sports.basketball", "Basketball", "nba highlights", "nba résumé", "كرة السلة", "nba", "basketball"),
            sub("sports.combat", "MMA & boxing", "ufc highlights", "ufc mma", "ملاكمة", "ufc", "mma", "boxing", "boxe"),
            sub("sports.tennis", "Tennis", "tennis highlights", "tennis résumé", "تنس", "tennis"),
        )),
        Topic("news", "News", "📰", listOf(
            sub("news.world", "World news", "world news", "actualité internationale", "أخبار العالم", "news", "actualité", "أخبار"),
            sub("news.algeria", "Algeria", "algeria news", "actualité algérie", "أخبار الجزائر", "algeria", "algérie", "الجزائر"),
            sub("news.economy", "Economy & business", "economy explained", "économie expliquée", "الاقتصاد", "economy", "économie", "business", "bourse"),
        )),
        Topic("comedy", "Comedy", "😂", listOf(
            sub("comedy.standup", "Stand-up", "stand up comedy", "stand up humour", "ستاند اب كوميدي", "stand up", "stand-up", "humour"),
            sub("comedy.sketch", "Sketches", "funny sketch", "sketch drôle", "سكيتش مضحك", "sketch", "funny", "drôle"),
        )),
        Topic("learning", "Learning", "🎓", listOf(
            sub("learning.languages", "Languages", "learn english", "apprendre l'anglais", "تعلم اللغة الإنجليزية", "learn", "apprendre", "تعلم"),
            sub("learning.maths", "Maths", "math explained", "maths expliquées", "الرياضيات", "math", "maths", "رياضيات"),
            sub("learning.productivity", "Productivity", "productivity tips", "productivité conseils", "الإنتاجية", "productivity", "productivité"),
        )),
        Topic("travel", "Travel", "✈️", listOf(
            sub("travel.vlogs", "Travel vlogs", "travel vlog", "vlog voyage", "فلوق سفر", "travel", "voyage", "vlog", "سفر"),
            sub("travel.algeria", "Discover Algeria", "algeria travel", "voyage algérie", "سياحة في الجزائر", "algeria", "algérie", "kabylie", "الجزائر"),
        )),
        Topic("fitness", "Fitness", "💪", listOf(
            sub("fitness.workout", "Home workouts", "home workout", "entraînement maison", "تمارين منزلية", "workout", "entraînement", "تمارين"),
            sub("fitness.running", "Running", "running tips", "course à pied conseils", "الجري", "running", "course"),
        )),
        Topic("movies", "Movies & series", "🎬", listOf(
            sub("movies.trailers", "Trailers", "official trailer", "bande annonce vf", "إعلان فيلم", "trailer", "bande annonce"),
            sub("movies.reviews", "Reviews & analysis", "movie review", "critique film", "مراجعة فيلم", "review", "critique"),
            sub("movies.anime", "Anime", "anime", "anime vf", "أنمي", "anime", "manga", "أنمي"),
        )),
        Topic("cars", "Cars", "🚗", listOf(
            sub("cars.reviews", "Car reviews", "car review", "essai voiture", "مراجعة سيارة", "car", "voiture", "سيارة"),
            sub("cars.ev", "Electric cars", "electric car", "voiture électrique", "سيارة كهربائية", "ev", "electric", "électrique", "tesla"),
        )),
        Topic("diy", "DIY & crafts", "🛠️", listOf(
            sub("diy.home", "Home improvement", "diy home improvement", "bricolage maison", "أعمال منزلية", "diy", "bricolage"),
            sub("diy.3dprint", "3D printing", "3d printing", "impression 3d", "طباعة ثلاثية الأبعاد", "3d print", "impression 3d"),
        )),
        Topic("podcasts", "Podcasts & talks", "🎙️", listOf(
            sub("podcasts.interviews", "Interviews", "podcast interview", "podcast interview fr", "بودكاست", "podcast", "interview"),
            sub("podcasts.ted", "Talks", "ted talk", "conférence ted fr", "محاضرة ملهمة", "ted", "talk", "conférence"),
        )),
    )

    private val byId: Map<String, Subtopic> = topics.flatMap { it.subtopics }.associateBy { it.id }
    fun subtopic(id: String): Subtopic? = byId[id]
    fun topicOf(subtopicId: String): Topic? = topics.firstOrNull { t -> t.subtopics.any { it.id == subtopicId } }
}

/** A single thing the recommender searches for and credits watches to. */
data class Interest(val id: String, val label: String, val queries: List<String>, val keywords: List<String>)

/** What the user said they like + explicit feedback. Stored on the phone only. */
object InterestStore {
    private const val PREFS = "interests"
    private lateinit var appContext: Context

    data class State(
        val onboarded: Boolean = false,
        val subtopics: Set<String> = emptySet(),
        val custom: List<String> = emptyList(),
        val languages: Set<ContentLanguage> = setOf(ContentLanguage.EN),
        val blockedChannels: Set<String> = emptySet(),
        val notInterested: Set<String> = emptySet(),
        /** Server suggestions the user said no to. */
        val dismissedSuggestions: Set<String> = emptySet(),
    )

    /** Called after the user changes interests or feedback (SyncManager uploads them). */
    var onChange: (() -> Unit)? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun init(context: Context) {
        appContext = context.applicationContext
        load(Profiles.currentId)
        Profiles.whenSwitched { id -> load(id) }
    }

    /** Each family profile has its own interests ("home" keeps the original ones). */
    private fun load(id: String) {
        val json = appContext.getSharedPreferences(Profiles.scoped(PREFS, id), Context.MODE_PRIVATE)
            .getString("state", null)
        _state.value = json?.let { runCatching { parse(JSONObject(it)) }.getOrNull() } ?: State()
    }

    fun save(subtopics: Set<String>, custom: List<String>, languages: Set<ContentLanguage>) =
        update { it.copy(onboarded = true, subtopics = subtopics, custom = custom.map(String::trim).filter(String::isNotEmpty).distinct(), languages = languages.ifEmpty { setOf(ContentLanguage.EN) }) }

    fun skip() = update { it.copy(onboarded = true) }

    /** Adds an interest typed by the user or accepted from a server suggestion. */
    fun addCustom(interest: String) = update {
        val t = interest.trim()
        if (t.isEmpty() || it.custom.any { c -> c.equals(t, ignoreCase = true) }) it
        else it.copy(onboarded = true, custom = it.custom + t)
    }

    fun dismissSuggestion(label: String) = update { it.copy(dismissedSuggestions = it.dismissedSuggestions + label) }

    fun notInterested(url: String) = update { it.copy(notInterested = (it.notInterested + url).toList().takeLast(500).toSet()) }

    fun blockChannel(name: String) = update { it.copy(blockedChannels = it.blockedChannels + name) }

    /** The interests to search for: picked subtopics in each chosen language, plus typed ones. */
    fun interests(s: State = _state.value): List<Interest> {
        val picked = s.subtopics.mapNotNull { InterestCatalog.subtopic(it) }.map { st ->
            val queries = s.languages.mapNotNull { lang ->
                when (lang) {
                    ContentLanguage.KAB -> st.queries[ContentLanguage.FR]?.let { "$it kabyle" }
                    else -> st.queries[lang]
                }
            }
            Interest(st.id, st.label, queries, st.keywords)
        }
        val typed = s.custom.map { c ->
            Interest("custom:$c", c, listOf(c), c.lowercase().split(' ').filter { it.length > 2 } + c.lowercase())
        }
        return picked + typed
    }

    private fun update(change: (State) -> State) {
        val next = change(_state.value)
        _state.value = next
        if (::appContext.isInitialized) {
            appContext.getSharedPreferences(Profiles.scoped(PREFS), Context.MODE_PRIVATE).edit()
                .putString("state", toJson(next).toString()).apply()
        }
        onChange?.invoke()
    }

    /** What the home server needs to build the feed: resolved queries, not catalog ids. */
    fun profileJson(): JSONObject {
        val s = _state.value
        val arr = JSONArray()
        interests(s).forEach { i ->
            arr.put(JSONObject().put("id", i.id).put("label", i.label)
                .put("queries", JSONArray(i.queries)).put("keywords", JSONArray(i.keywords.take(40))))
        }
        return JSONObject().put("interests", arr)
            .put("notInterested", JSONArray(s.notInterested.toList().takeLast(1000)))
            .put("blockedChannels", JSONArray(s.blockedChannels.toList()))
            // The server ranks videos in other languages lower (e.g. an English-only kids' TV).
            .put("languages", JSONArray(s.languages.map { it.name }))
    }

    private fun toJson(s: State) = JSONObject()
        .put("onboarded", s.onboarded)
        .put("subtopics", JSONArray(s.subtopics.toList()))
        .put("custom", JSONArray(s.custom))
        .put("languages", JSONArray(s.languages.map { it.name }))
        .put("blocked", JSONArray(s.blockedChannels.toList()))
        .put("notInterested", JSONArray(s.notInterested.toList()))
        .put("dismissedSuggestions", JSONArray(s.dismissedSuggestions.toList()))

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    private fun parse(o: JSONObject) = State(
        onboarded = o.optBoolean("onboarded"),
        subtopics = o.optJSONArray("subtopics").strings().toSet(),
        custom = o.optJSONArray("custom").strings(),
        languages = o.optJSONArray("languages").strings()
            .mapNotNull { n -> ContentLanguage.entries.firstOrNull { it.name == n } }.toSet()
            .ifEmpty { setOf(ContentLanguage.EN) },
        blockedChannels = o.optJSONArray("blocked").strings().toSet(),
        notInterested = o.optJSONArray("notInterested").strings().toSet(),
        dismissedSuggestions = o.optJSONArray("dismissedSuggestions").strings().toSet(),
    )
}
