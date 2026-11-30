package app.bipplay.engine

import android.content.Context
import android.util.Log
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import org.json.JSONObject

/**
 * Identity of a YouTube app that the BipPlay engine imitates when talking to InnerTube
 * (YouTube's internal API). Built-in values work out of the box; when the home server is
 * set up, fresher values are pulled from yt-dlp (which tracks YouTube app versions) once a day.
 */
data class ClientProfile(
    val key: String,
    val clientName: String,
    val clientVersion: String,
    val clientId: String,
    val userAgent: String,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int = 0,
    val platform: String? = "MOBILE",
)

object ClientProfiles {
    private const val TAG = "ClientProfiles"
    private const val PREFS = "engine"
    private const val KEY_JSON = "client_profiles"
    private const val KEY_TIME = "client_profiles_time"
    private const val REFRESH_MS = 24 * 60 * 60 * 1000L

    private val builtIn = mapOf(
        "visionos" to ClientProfile(
            key = "visionos",
            clientName = "VISIONOS",
            clientVersion = "1.04",
            clientId = "101",
            userAgent = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; US)",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
            osName = "visionOS",
            osVersion = "26.6.0.23O770",
        ),
        "android_vr" to ClientProfile(
            key = "android_vr",
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            clientId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 " +
                "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            osName = "Android",
            osVersion = "12L",
            androidSdkVersion = 32,
        ),
        "web" to ClientProfile(
            key = "web",
            clientName = "WEB",
            clientVersion = "2.20260708.00.00",
            clientId = "1",
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0",
            platform = "DESKTOP",
        ),
    )

    @Volatile
    private var remote: Map<String, ClientProfile> = emptyMap()
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_JSON, null)?.let { remote = runCatching { parse(JSONObject(it)) }.getOrDefault(emptyMap()) }
    }

    fun get(key: String): ClientProfile {
        val base = builtIn.getValue(key)
        val fresh = remote[key] ?: return base
        // Keep built-in fields the server didn't send.
        return fresh.copy(platform = base.platform)
    }

    /** Pulls current client versions from the home server (at most daily). Blocking. */
    fun refreshIfStale() {
        if (!Settings.serverConfigured || !::appContext.isInitialized) return
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(KEY_TIME, 0) < REFRESH_MS) return
        try {
            val json = ServerClient.clients()
            val parsed = parse(json)
            if (parsed.isNotEmpty()) {
                remote = parsed
                prefs.edit().putString(KEY_JSON, json.toString()).putLong(KEY_TIME, System.currentTimeMillis()).apply()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not refresh client profiles", e)
        }
    }

    private fun parse(json: JSONObject): Map<String, ClientProfile> {
        val clients = json.optJSONObject("clients") ?: return emptyMap()
        val out = mutableMapOf<String, ClientProfile>()
        builtIn.keys.forEach { key ->
            val c = clients.optJSONObject(key) ?: return@forEach
            val name = c.optString("clientName")
            val version = c.optString("clientVersion")
            val ua = c.optString("userAgent")
            if (name.isBlank() || version.isBlank()) return@forEach
            val base = builtIn.getValue(key)
            out[key] = ClientProfile(
                key = key,
                clientName = name,
                clientVersion = version,
                clientId = c.optString("clientId").ifBlank { base.clientId },
                userAgent = ua.ifBlank { base.userAgent },
                deviceMake = c.optString("deviceMake").ifBlank { null },
                deviceModel = c.optString("deviceModel").ifBlank { null },
                osName = c.optString("osName").ifBlank { null },
                osVersion = c.optString("osVersion").ifBlank { null },
                androidSdkVersion = c.optInt("androidSdkVersion", 0),
            )
        }
        return out
    }
}
