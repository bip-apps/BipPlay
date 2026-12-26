package app.bipplay.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A family member as the home server knows them. "home" is the original, default profile. */
data class FamilyProfile(
    val id: String,
    val name: String,
    val kind: String = "adult",
    val color: String = "#4EE9FA",
    val languages: List<String> = emptyList(),
    val hasPin: Boolean = false,
    /** Kids only: channels (url, name) a parent allowed. */
    val allowedChannels: List<Pair<String, String>> = emptyList(),
    val dailyMinutes: Int = 0,
    val bedtimeFrom: String? = null,
    val bedtimeTo: String? = null,
    /** Kids only: age turns on "BipPlay picks" (kid-safe channels for that age, see [KidsCatalog]). */
    val age: Int? = null,
    /** Kids only: false = only the channels added by hand. */
    val suggestions: Boolean = true,
    /** Kids only: topics they like (rank those videos first), ids from kids_catalog.json. */
    val topics: List<String> = emptyList(),
    /** Kids only: BipPlay picks a parent removed. */
    val blockedPicks: List<String> = emptyList(),
    /** Kids only: how strict for videos from other channels: "little", "kid", "older" (null = from the age). */
    val level: String? = null,
    /** Profile picture: one emoji (null = the initial on the colour). */
    val avatar: String? = null,
    /** Kids: learning stars this week (from the home server; +1 here when a learning video ends). */
    val stars: Int = 0,
) {
    val isKid get() = kind == "kid"
    /** "Guest": a fresh, temporary profile on this device only (nothing synced or kept). */
    val isGuest get() = id == GUEST_ID
    val initial get() = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("kind", kind)
        .put("color", color).put("languages", JSONArray(languages)).put("hasPin", hasPin)
        .put("avatar", avatar ?: JSONObject.NULL).put("stars", stars)
        .put("kids", JSONObject()
            .put("allowedChannels", JSONArray(allowedChannels.map { JSONObject().put("url", it.first).put("name", it.second) }))
            .put("dailyMinutes", dailyMinutes)
            // Bedtime is checked in this device's local time.
            .put("utcOffsetMin", java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000)
            // The time zone itself (summer time included); the offset is kept for older servers.
            .put("timeZone", java.util.TimeZone.getDefault().id)
            .put("bedtime", if (bedtimeFrom != null && bedtimeTo != null) JSONObject().put("from", bedtimeFrom).put("to", bedtimeTo) else JSONObject.NULL)
            .put("age", age ?: JSONObject.NULL)
            .put("suggestions", suggestions)
            .put("topics", JSONArray(topics))
            .put("blockedPicks", JSONArray(blockedPicks))
            .put("level", level ?: JSONObject.NULL))

    companion object {
        val HOME = FamilyProfile("home", "Home")
        const val GUEST_ID = "guest"
        val GUEST = FamilyProfile(GUEST_ID, "Guest", color = "#9AA3B8")

        fun fromJson(o: JSONObject): FamilyProfile {
            val kids = o.optJSONObject("kids")
            val channels = kids?.optJSONArray("allowedChannels") ?: JSONArray()
            val bed = kids?.optJSONObject("bedtime")
            val langs = o.optJSONArray("languages") ?: JSONArray()
            val topics = kids?.optJSONArray("topics") ?: JSONArray()
            val blocked = kids?.optJSONArray("blockedPicks") ?: JSONArray()
            return FamilyProfile(
                id = o.getString("id"), name = o.optString("name", o.getString("id")),
                kind = o.optString("kind", "adult"), color = o.optString("color", "#4EE9FA"),
                languages = (0 until langs.length()).map { langs.getString(it) },
                hasPin = o.optBoolean("hasPin"),
                allowedChannels = (0 until channels.length()).map { channels.getJSONObject(it) }
                    .map { it.optString("url") to it.optString("name") },
                dailyMinutes = kids?.optInt("dailyMinutes") ?: 0,
                bedtimeFrom = bed?.optString("from")?.takeIf { it.isNotBlank() },
                bedtimeTo = bed?.optString("to")?.takeIf { it.isNotBlank() },
                age = kids?.takeIf { it.has("age") && !it.isNull("age") }?.optInt("age")?.takeIf { it in 3..17 },
                suggestions = kids?.optBoolean("suggestions", true) ?: true,
                topics = (0 until topics.length()).map { topics.getString(it) },
                blockedPicks = (0 until blocked.length()).map { blocked.getString(it) },
                level = kids?.optString("level")?.takeIf { it in setOf("little", "kid", "older") },
                avatar = o.optString("avatar").takeIf { it.isNotBlank() && it != "null" },
                stars = o.optInt("stars"),
            )
        }
    }
}

/**
 * Who is using this device. Each profile has its own likes, history, subscriptions, interests and
 * "For you" on this device and on the home server. A phone remembers its profile; the TV asks
 * "Who's watching?". Kid profiles play through the home server only, where their rules apply.
 */
object Profiles {
    private const val TAG = "Profiles"
    private const val PREFS = "family"
    private lateinit var appContext: Context

    private val _current = MutableStateFlow(FamilyProfile.HOME)
    val current: StateFlow<FamilyProfile> = _current
    private val _all = MutableStateFlow(listOf(FamilyProfile.HOME))
    val all: StateFlow<List<FamilyProfile>> = _all
    private val _parentPinSet = MutableStateFlow(false)
    val parentPinSet: StateFlow<Boolean> = _parentPinSet

    /** Why a kid can't watch right now (bedtime, time used up), or null. */
    val kidLock = MutableStateFlow<String?>(null)

    /** The profile just picked in "Who's watching?": the apps greet them by name for a moment. */
    val welcome = MutableStateFlow<FamilyProfile?>(null)

    /** Has anyone chosen a profile on this device yet (the TV asks at first start). */
    var chosenOnThisDevice: Boolean = false
        private set

    val currentId: String get() = _current.value.id
    val isKid: Boolean get() = _current.value.isKid
    val isGuest: Boolean get() = _current.value.isGuest

    /** Stores that keep one copy per profile (subscriptions, history, likes, interests). */
    private val onSwitch = mutableListOf<(String) -> Unit>()
    fun whenSwitched(action: (String) -> Unit) { onSwitch += action }

    fun init(context: Context) {
        appContext = context.applicationContext
        OfflineProfileAccess.init(appContext)
        val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        chosenOnThisDevice = p.getBoolean("chosen", false)
        runCatching { p.getString("current", null)?.let { _current.value = FamilyProfile.fromJson(JSONObject(it)) } }
        runCatching {
            p.getString("all", null)?.let { json ->
                val arr = JSONArray(json)
                _all.value = (0 until arr.length()).map { FamilyProfile.fromJson(arr.getJSONObject(it)) }
            }
        }
        // Cached parent protection must survive a reboot before the server becomes reachable.
        _parentPinSet.value = p.getBoolean("parentPinSet", false) || _all.value.any { !it.isKid && it.hasPin }
    }

    /** Loads the household's profiles from the home server (keeps the cached list offline). */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        if (!Settings.serverConfigured) return@withContext false
        runCatching { ServerClient.profiles() }.onSuccess { (list, pinSet) ->
            _all.value = list
            _parentPinSet.value = pinSet
            list.firstOrNull { it.id == currentId }?.let { _current.value = it } // rules may have changed
            save()
        }.onFailure { Log.w(TAG, "profiles unavailable: ${it.message}") }.isSuccess
    }

    /** Makes [profile] the active one on this device and reloads its data. */
    fun switchTo(profile: FamilyProfile) {
        // A guest always starts fresh: forget what the previous guest watched, liked or picked.
        if (profile.isGuest) wipeGuestData()
        val changed = profile.id != currentId || profile.isGuest
        _current.value = profile
        chosenOnThisDevice = true
        kidLock.value = null
        welcome.value = profile
        save()
        if (changed) onSwitch.forEach { it(profile.id) }
        SyncManager.schedule(delayMs = 500)
    }

    /** Deletes the guest's copies of the per-profile stores (files and preferences). */
    private fun wipeGuestData() {
        if (!::appContext.isInitialized) return
        val tag = "-" + FamilyProfile.GUEST_ID
        appContext.filesDir.listFiles()?.filter { it.name.contains("$tag.") }
            ?.forEach { runCatching { it.delete() } }
        java.io.File(appContext.applicationInfo.dataDir, "shared_prefs").listFiles()
            ?.map { it.name.removeSuffix(".xml") }?.filter { it.endsWith(tag) }
            ?.forEach { name -> appContext.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }
    }

    /** A kid finished a learning video: one more star now (the server confirms on the next refresh). */
    fun addStar() {
        val me = _current.value
        if (!me.isKid) return
        val updated = me.copy(stars = me.stars + 1)
        _current.value = updated
        _all.value = _all.value.map { if (it.id == me.id) updated else it }
    }

    /** Applies a profile list change made on this device (Settings → Family). */
    fun replaceAll(list: List<FamilyProfile>) {
        _all.value = list
        list.firstOrNull { it.id == currentId }?.let { _current.value = it }
        save()
    }

    /** File / preferences name for a per-profile copy: "home" keeps the original names. */
    fun scoped(base: String, id: String = currentId): String =
        if (id == "home") base else base.substringBeforeLast('.') + "-" + id +
            (if ('.' in base) "." + base.substringAfterLast('.') else "")

    private fun save() {
        if (!::appContext.isInitialized) return
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("chosen", chosenOnThisDevice)
            .putBoolean("parentPinSet", _parentPinSet.value)
            .putString("current", _current.value.toJson().toString())
            .putString("all", JSONArray(_all.value.map { it.toJson() }).toString())
            .apply()
    }
}
