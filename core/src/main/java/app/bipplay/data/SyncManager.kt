package app.bipplay.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Keeps subscriptions, history, likes and interests in step with the home server (and so with your other devices). */
object SyncManager {
    private const val TAG = "SyncManager"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var pending: Job? = null

    private val _status = MutableStateFlow("Not synced yet")
    val status: StateFlow<String> = _status

    fun init() {
        SubscriptionStore.onLocalChange = { schedule(delayMs = 3_000) }
        // Positions change every few seconds while playing: batch them, don't keep postponing.
        HistoryStore.onLocalChange = { schedule(delayMs = 60_000, restart = false) }
        LikeStore.onLocalChange = { schedule(delayMs = 3_000) }
        MyPlaylistStore.onLocalChange = { schedule(delayMs = 3_000) }
        InterestStore.onChange = { schedule(delayMs = 3_000) }
    }

    /** Pushes after a quiet period so bursts of changes go out together. */
    fun schedule(delayMs: Long = 3_000, restart: Boolean = true) {
        if (!enabled()) return
        if (!restart && pending?.isActive == true) return
        pending?.cancel()
        pending = scope.launch {
            delay(delayMs)
            syncNow()
        }
    }

    // A guest's subscriptions, history and likes stay on this device until the next guest.
    private fun enabled() = Settings.syncEnabled && Settings.serverConfigured && !Profiles.isGuest

    /** Safe to call from the UI: the network work always runs on a background thread. */
    suspend fun syncNow(): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) { syncNowIo() }

    private suspend fun syncNowIo(): Boolean {
        if (!enabled()) return false
        return mutex.withLock {
            try {
                val state = JSONObject()
                    .put("subscriptions", SubscriptionStore.toJson())
                    .put("history", HistoryStore.toJson())
                    .put("likes", LikeStore.toJson())
                    .put("playlists", MyPlaylistStore.toJson())
                val merged = ServerClient.sync(state)
                SubscriptionStore.applyMerged(merged.optJSONObject("subscriptions"))
                HistoryStore.applyMerged(merged.optJSONObject("history"))
                // Older servers don't know "likes": keep the phone's likes then.
                merged.optJSONObject("likes")?.let { LikeStore.applyMerged(it) }
                // My playlists: the same (an older server keeps none, so the phone's stay as they are).
                merged.optJSONObject("playlists")?.let { MyPlaylistStore.applyMerged(it) }
                // The server prepares the "For you" feed from these interests.
                if (InterestStore.state.value.onboarded) {
                    runCatching { ServerClient.saveProfile(InterestStore.profileJson()) }
                        .onFailure { Log.w(TAG, "Profile upload failed: ${it.message}") }
                }
                // What was shown / opened in "For you": the server's ranking model learns from it.
                for ((profile, events) in RecEvents.drain()) {
                    runCatching { ServerClient.events(events, profile) }
                        .onFailure { RecEvents.restore(profile, events); Log.w(TAG, "Events upload failed: ${it.message}") }
                }
                // Engine health autopilot: share how the engines did, learn how they do elsewhere.
                val reports = EngineReports.drain()
                if (reports.length() > 0) runCatching { ServerClient.engineReport(reports, RecEvents.device) }
                    .onFailure { EngineReports.restore(reports); Log.w(TAG, "Engine report failed: ${it.message}") }
                // A crash since last time: tell the home server once (Settings → Privacy can turn it off).
                CrashLog.unsent()?.takeIf { Settings.sendCrashReports }?.let { report ->
                    runCatching { ServerClient.crashReport(report, RecEvents.device) }
                        .onSuccess { CrashLog.markSent() }
                        .onFailure { Log.w(TAG, "Crash report failed: ${it.message}") }
                }
                runCatching { EngineStats.applyHousehold(ServerClient.engineHealth()) }
                runCatching { HomeCache.apply(ServerClient.prefetchStatus()) }
                runCatching { Profiles.refresh() }
                _status.value = "Synced at " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                    .format(java.util.Date())
                true
            } catch (e: Exception) {
                Log.w(TAG, "Sync failed", e)
                _status.value = "Sync failed: ${e.message}"
                false
            }
        }
    }
}
