package app.bipplay.data

import android.content.Context

/** App preferences. The server token is kept separately, encrypted, in [SecureStore]. */
object Settings {
    private const val FILE = "settings"
    private lateinit var appContext: Context

    val heightChoices = listOf(0, 2160, 1440, 1080, 720, 480, 360, 240, 144)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private val prefs get() = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun bool(key: String, default: Boolean) = prefs.getBoolean(key, default)
    private fun setBool(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    // Playback
    var maxHeight: Int
        get() = prefs.getInt("max_height", 1080)
        set(v) = prefs.edit().putInt("max_height", v).apply()
    var audioOnly: Boolean
        get() = bool("audio_only", false)
        set(v) = setBool("audio_only", v)
    var resumePlayback: Boolean
        get() = bool("resume", true)
        set(v) = setBool("resume", v)

    var playbackSpeed: Float
        get() = prefs.getFloat("playback_speed", 1f)
        set(v) = prefs.edit().putFloat("playback_speed", v).apply()
    val speedChoices = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    /** When the queue runs out, continue with a related video. */
    var autoplay: Boolean
        get() = bool("autoplay", true)
        set(v) = setBool("autoplay", v)
    /** Pressing Home while a video plays opens a floating picture-in-picture window. */
    var pictureInPicture: Boolean
        get() = bool("pip", true)
        set(v) = setBool("pip", v)

    /** Leave YouTube Shorts (vertical clips of a minute or less) out of feed, search and channels. */
    var hideShorts: Boolean
        get() = bool("hide_shorts", false)
        set(v) = setBool("hide_shorts", v)

    /** The public "for friends" download page, kept from the last time the home server answered. */
    var friendsPage: String
        get() = prefs.getString("friends_page", "") ?: ""
        set(v) = prefs.edit().putString("friends_page", v).apply()

    /** TV with kids in the family: a grown-up's profile needs the parent PIN on "Who's watching?". */
    var tvGuardGrownUps: Boolean
        get() = bool("tv_guard_grown_ups", true)
        set(v) = setBool("tv_guard_grown_ups", v)

    /** Bip, the little robot companion: "kids" (kid profiles only), "everyone" or "off". */
    var bipCompanion: String
        get() = prefs.getString("bip_companion", "everyone") ?: "everyone"
        set(v) = prefs.edit().putString("bip_companion", v).apply()
    /** Bip says his lines out loud (kids only; adults always get the bubble only). */
    var bipTalks: Boolean
        get() = bool("bip_talks", true)
        set(v) = setBool("bip_talks", v)
    /** "<profile>:<day>" Bip last said good morning / afternoon / evening (once a day per profile). */
    var bipGreeted: String
        get() = prefs.getString("bip_greeted", "") ?: ""
        set(v) = prefs.edit().putString("bip_greeted", v).apply()
    /** "<profile>:<day>" Bip last said "five more minutes". */
    var bipWarned: String
        get() = prefs.getString("bip_warned", "") ?: ""
        set(v) = prefs.edit().putString("bip_warned", v).apply()
    /** Day (yyyy-mm-dd) Bip was hidden with a long press: back tomorrow. */
    var bipHiddenOn: String
        get() = prefs.getString("bip_hidden_on", "") ?: ""
        set(v) = prefs.edit().putString("bip_hidden_on", v).apply()

    // Take it with you: copies of home videos on the phone (charging + Wi-Fi)
    var takeItWithYou: Boolean
        get() = bool("take_it_with_you", true)
        set(v) = setBool("take_it_with_you", v)
    var takeItWithYouGb: Int
        get() = prefs.getInt("take_it_with_you_gb", 4)
        set(v) = prefs.edit().putInt("take_it_with_you_gb", v).apply()

    // Extras
    var sponsorBlock: Boolean
        get() = bool("sponsorblock", true)
        set(v) = setBool("sponsorblock", v)
    var showDislikes: Boolean
        get() = bool("dislikes", false)
        set(v) = setBool("dislikes", v)
    var keepHistory: Boolean
        get() = bool("history", true)
        set(v) = setBool("history", v)

    // Engines (the server engine additionally needs the server to be set up)
    fun engineEnabled(engine: Engine): Boolean = bool("engine_${engine.name}", true)
    fun setEngineEnabled(engine: Engine, value: Boolean) = setBool("engine_${engine.name}", value)

    // Home server
    var serverUrl: String
        get() = prefs.getString("server_url", "") ?: ""
        set(v) = prefs.edit().putString("server_url", v.trim().trimEnd('/')).apply()
    private var tokenCache: String? = null
    private var tokenLoaded = false
    var serverToken: String?
        get() {
            if (!tokenLoaded) {
                tokenCache = SecureStore.get(appContext, "server_token")
                tokenLoaded = true
            }
            return tokenCache
        }
        set(v) {
            val clean = v?.let(::cleanToken)
            SecureStore.put(appContext, "server_token", clean)
            tokenCache = clean?.ifEmpty { null }
            tokenLoaded = true
        }

    /**
     * Forgives copy/paste accidents: spaces and line breaks (wrapped lines), surrounding quotes,
     * and a pasted "BIPPLAY_TOKEN=" prefix from the server's .env. A real token has none of these.
     */
    fun cleanToken(raw: String): String =
        raw.filterNot { it.isWhitespace() }
            .removePrefix("BIPPLAY_TOKEN=")
            .trim('"', '\'', '`')

    /** Phone: open on "Who's watching?" (profiles, guest, settings) each time BipPlay starts. */
    var askProfileAtStart: Boolean
        get() = bool("ask_profile_at_start", true)
        set(v) = setBool("ask_profile_at_start", v)

    var syncEnabled: Boolean
        get() = bool("sync", true)
        set(v) = setBool("sync", v)

    /** Only HTTPS servers with a token are used (Tailscale `serve` provides the certificate). */
    /**
     * Optional home-network IP of the server (e.g. 192.168.1.20), for devices without Tailscale
     * such as the TVs: the server's name is then reached at this address. HTTPS and the
     * certificate check against the server's name stay exactly the same.
     */
    var serverLanAddress: String
        get() = prefs.getString("server_lan_address", "") ?: ""
        set(v) = prefs.edit().putString("server_lan_address", v.trim()).apply()

    /** The home's time zone (from the home server): kids rules follow home time, even on a device
     *  set to another zone. Empty = this device's zone. */
    var homeTimeZone: String
        get() = prefs.getString("home_time_zone", "") ?: ""
        set(v) = prefs.edit().putString("home_time_zone", v.trim()).apply()

    /** [homeTimeZone] when valid, else this device's zone. */
    val kidsZone: java.time.ZoneId
        get() = runCatching { java.time.ZoneId.of(homeTimeZone) }.getOrDefault(java.time.ZoneId.systemDefault())

    val serverConfigured: Boolean
        get() = serverUrl.startsWith("https://") && !serverToken.isNullOrBlank()
}
