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

    /** Show generous image-first cards by default. Compact browsing remains an optional local preference. */
    var largeFeedTiles: Boolean
        get() = bool("large_feed_tiles", true)
        set(v) = setBool("large_feed_tiles", v)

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

    // Take it with you: copies of home videos on the phone (charging + Wi-Fi). The default comes from
    // the build (Defaults.AUTO_COPIES: on in the family build, off in the public one); a saved choice wins.
    var takeItWithYou: Boolean
        get() = bool("take_it_with_you", Defaults.AUTO_COPIES)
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
    /** After a crash, send the saved report (versions, device, stack trace) to the family's home server once. */
    var sendCrashReports: Boolean
        get() = bool("send_crash_reports", true)
        set(v) = setBool("send_crash_reports", v)
    var keepHistory: Boolean
        get() = bool("history", true)
        set(v) = setBool("history", v)

    /** Public build: check GitHub once a day for engine rules (Settings → Video engines). Family build: unused. */
    var engineRulesOnline: Boolean
        get() = bool("engine_rules_online", true)
        set(v) = setBool("engine_rules_online", v)

    /** Grown-ups: ask before playing a video YouTube marks for viewer discretion (kids: always refused). */
    var askViewerDiscretion: Boolean
        get() = bool("ask_viewer_discretion", true)
        set(v) = setBool("ask_viewer_discretion", v)

    // Engines (the server engine additionally needs the server to be set up)
    fun engineEnabled(engine: Engine): Boolean = bool("engine_${engine.name}", true)
    fun setEngineEnabled(engine: Engine, value: Boolean) = setBool("engine_${engine.name}", value)

    /** Settings → Video engines: try this engine first (null = automatic, the router decides). */
    var preferredEngine: Engine?
        get() = prefs.getString("engine_preferred", null)?.let { n -> Engine.entries.firstOrNull { it.name == n } }
        set(v) = prefs.edit().putString("engine_preferred", v?.name).apply()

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

    /**
     * "Home Wi-Fi only" servers (no domain, self-signed certificate): the certificate fingerprint
     * this device trusts for that server's host, kept encrypted like the token as "host fingerprint".
     * Only that host is affected; see [CertPin].
     */
    @Volatile private var pinCache: Pair<String, String>? = null
    @Volatile private var pinLoaded = false

    private fun pinEntry(): Pair<String, String>? {
        if (!pinLoaded) {
            if (!::appContext.isInitialized) return null
            pinCache = SecureStore.get(appContext, "server_pin")?.split(' ')?.takeIf { it.size == 2 }
                ?.let { (host, fp) -> CertPin.normalize(fp)?.let { host to it } }
            pinLoaded = true
        }
        return pinCache
    }

    /** The pinned fingerprint for [host], or null (then the normal certificate checks apply). */
    fun pinFor(host: String): String? = pinEntry()?.takeIf { it.first.equals(host, ignoreCase = true) }?.second

    /** The pinned fingerprint for the current server, or null. */
    val serverPin: String?
        get() = runCatching { java.net.URI(serverUrl).host }.getOrNull()?.let(::pinFor)

    /** Stores (or with null [fingerprint], forgets) the certificate pinned for [host]. */
    fun setServerPin(host: String?, fingerprint: String?) {
        val fp = CertPin.normalize(fingerprint)
        val entry = if (host.isNullOrBlank() || fp == null) null else host.lowercase() to fp
        if (entry == pinEntry()) return
        SecureStore.put(appContext, "server_pin", entry?.let { "${it.first} ${it.second}" })
        pinCache = entry
        pinLoaded = true
        // Never resume a connection checked under the old rule.
        CertPin.forgetSessions()
        runCatching { Http.client.connectionPool.evictAll() }
    }

    /** Phone: open on "Who's watching?" (profiles, guest, settings) each time BipPlay starts. */
    var askProfileAtStart: Boolean
        get() = bool("ask_profile_at_start", true)
        set(v) = setBool("ask_profile_at_start", v)

    /** Phone: the first-use tour was shown (or skipped on purpose); Settings can show it again. */
    var tourSeen: Boolean
        get() = bool("tour_seen", false)
        set(v) = setBool("tour_seen", v)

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
