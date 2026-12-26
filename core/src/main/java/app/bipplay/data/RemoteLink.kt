package app.bipplay.data

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/** What a TV is playing, as reported to the home server. */
data class RemotePlayback(
    val url: String,
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    /** Up next on that device: (title, who added it from a phone). */
    val queue: List<Pair<String, String?>> = emptyList(),
)

data class RemoteDevice(
    val id: String,
    val name: String,
    val profile: String,
    val nowPlaying: RemotePlayback?,
    val kind: String = "tv",
    /** false: the TV's app is closed, but the home server can open it ([canWake]). */
    val online: Boolean = true,
    val canWake: Boolean = false,
    val supportsUpdate: Boolean = false,
)

/** "Continue here?": what this profile was watching on another device. */
data class RemoteLast(val playback: RemotePlayback, val deviceName: String, val kind: String)

/**
 * Phone <-> TV handoff and remote control through the home server.
 * TVs listen for commands (long-poll), and phones too while BipPlay is open (a TV can send its
 * video to a phone). Any device can send to any other: play here at 12:34, add to the queue...
 */
object RemoteLink {
    private const val TAG = "RemoteLink"
    private const val PREFS = "remote"
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    /** Stable id of this app install. */
    lateinit var deviceId: String
        private set

    /** Shown on the other devices ("Living room TV"). */
    var deviceName: String
        get() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name", null)
            ?: Build.MODEL.orEmpty().ifBlank { "BipPlay" }
        set(v) = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("name", v.trim().take(60)).apply()

    private val _commands = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
    /** Commands for this TV (collected by the TV interface). */
    val commands: SharedFlow<JSONObject> = _commands

    /** Handoff: where the next opening of a video starts (taken once by the player). */
    @Volatile private var startAt: Pair<String, Long>? = null

    fun startAt(url: String, positionMs: Long) { startAt = url to positionMs }

    fun takeStartPosition(url: String): Long? =
        startAt?.takeIf { it.first == url }?.second?.also { startAt = null }

    /** True while this TV is reachable for phones. */
    val listening = MutableStateFlow(false)

    /** Videos added to this device's queue from another device: url -> who added it. */
    val addedBy = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** What this device plays now, with its Up next (for the other devices' lists). */
    fun snapshot(): RemotePlayback? {
        val now = app.bipplay.player.PlayerConnection.nowPlaying.value ?: return null
        val c = app.bipplay.player.PlayerConnection.controller.value ?: return null
        val upNext = app.bipplay.player.PlayerConnection.queue.value.dropWhile { !it.current }.drop(1)
            .take(10).map { it.title to addedBy[it.url] }
        return RemotePlayback(now.url, now.title, now.uploader, now.artwork,
            c.currentPosition.coerceAtLeast(0), c.duration.takeIf { it > 0 } ?: 0, c.isPlaying, upNext)
    }

    /** This device's address on the home Wi-Fi (lets the home server open BipPlay on a TV). */
    private fun homeAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    fun init(context: Context) {
        appContext = context.applicationContext
        val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        deviceId = p.getString("id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("id", it).apply() }
    }

    /**
     * TV: keep listening for phone commands while the app is open. [snapshot] reports what is
     * playing; it is called on the main thread.
     */
    fun startListening(kind: String = "tv", snapshot: () -> RemotePlayback? = ::snapshot,
                       updateRequests: () -> Boolean = { false }) {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                if (!Settings.serverConfigured) { listening.value = false; delay(30_000); continue }
                try {
                    val (state, canUpdate) = withContext(Dispatchers.Main) { snapshot() to updateRequests() }
                    val cmds = ServerClient.remotePoll(deviceId, deviceName, kind, state,
                        if (kind == "tv") homeAddress() else null, canUpdate)
                    listening.value = true
                    cmds.forEach { _commands.emit(it) }
                } catch (e: Exception) {
                    listening.value = false
                    Log.w(TAG, "remote poll failed: ${e.message}")
                    delay(5_000)
                }
            }
        }
    }

    fun stopListening() {
        loop?.cancel()
        loop = null
        listening.value = false
    }

    /** The TVs online right now ([kind] "all": TVs and phones, without this device). */
    suspend fun devices(kind: String = "tv"): List<RemoteDevice> = withContext(Dispatchers.IO) {
        ServerClient.remoteDevices(kind).filter { it.id != deviceId }
    }

    /** Sends a command to a device ("play", "enqueue", "pause", "key", "text", "rename"...).
     *  Returns true when the TV's app was closed and the home server is opening it. */
    suspend fun send(target: String, command: JSONObject): Boolean = withContext(Dispatchers.IO) {
        ServerClient.remoteCommand(command.put("target", target).put("from", deviceName))
    }

    /** "Continue here?": the video this profile was watching on another device (3 h), if any. */
    suspend fun last(): RemoteLast? = withContext(Dispatchers.IO) {
        runCatching { ServerClient.remoteLast(deviceId) }.getOrNull()
    }

    /** Sends [video] at [positionMs] to [target]; the TV/phone continues there. */
    suspend fun sendPlay(target: String, url: String, title: String, uploader: String, thumbnail: String?,
                         positionMs: Long): Boolean =
        send(target, JSONObject().put("type", "play").put("url", url).put("title", title).put("uploader", uploader)
            .put("thumbnail", thumbnail ?: "").put("positionMs", positionMs.coerceAtLeast(0)))

    /** Adds [url] to [target]'s Up next. */
    suspend fun sendEnqueue(target: String, url: String, title: String, uploader: String, thumbnail: String?): Boolean =
        send(target, JSONObject().put("type", "enqueue").put("url", url).put("title", title)
            .put("uploader", uploader).put("thumbnail", thumbnail ?: ""))
}
