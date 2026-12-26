package app.bipplay.tv

import androidx.activity.ComponentActivity
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import app.bipplay.data.RemoteLink
import app.bipplay.data.VideoItem
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Commands from a phone (relayed by the home server): "play this here at 12:34", pause,
 * seek, the remote's arrows / OK / Back, or text for the search box.
 */
object TvRemote {
    /** A video a phone sent here, opened by [TvApp]. */
    data class PlayRequest(val video: VideoItem, val positionMs: Long)

    val playRequest = MutableStateFlow<PlayRequest?>(null)
    /** Text a phone typed for the search box. */
    val searchText = MutableStateFlow<String?>(null)

    fun start() = RemoteLink.startListening("tv", updateRequests = { TvUpdate.canAccept })

    fun stop() = RemoteLink.stopListening()

    /** Runs one command on the main thread. */
    fun handle(activity: ComponentActivity, cmd: JSONObject) {
        // Do not let a phone emulate the OK/Back buttons on the local update or PIN confirmation.
        if (TvUpdate.active) return
        if (cmd.optString("type") == "requestUpdate") { TvUpdate.request(); return }
        val c = PlayerConnection.controller.value
        val from = cmd.optString("from").takeIf { it.isNotBlank() }
        when (cmd.optString("type")) {
            "play" -> {
                val url = cmd.getString("url")
                val position = cmd.optLong("positionMs").coerceAtLeast(0)
                RemoteLink.startAt(url, position)
                playRequest.value = PlayRequest(
                    VideoItem(url = url, title = cmd.optString("title"), uploader = cmd.optString("uploader"),
                        uploaderUrl = null, thumbnail = cmd.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" },
                        durationSec = 0, views = -1, uploadedText = null, uploadedEpochMs = null),
                    position,
                )
                // Same video already open here: just jump to the phone's position.
                if (c?.currentMediaItem?.mediaId == url) { c.seekTo(position); c.play(); RemoteLink.takeStartPosition(url) }
                from?.let { Toast.makeText(activity, "Playing from $it", Toast.LENGTH_SHORT).show() }
            }
            "pause" -> c?.pause()
            "resume" -> c?.play()
            "seek" -> c?.seekTo(cmd.optLong("positionMs").coerceAtLeast(0))
            "seekBy" -> c?.let {
                val d = it.duration.takeIf { d -> d > 0 } ?: Long.MAX_VALUE
                it.seekTo((it.currentPosition + cmd.optLong("deltaMs")).coerceIn(0, d))
            }
            "next" -> PlayerConnection.next()
            "previous" -> PlayerConnection.previous()
            "stop" -> PlayerConnection.stop()
            "key" -> press(activity, when (cmd.optString("key")) {
                "up" -> KeyEvent.KEYCODE_DPAD_UP
                "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                "left" -> KeyEvent.KEYCODE_DPAD_LEFT
                "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
                "back" -> KeyEvent.KEYCODE_BACK
                "playpause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                else -> return
            })
            "text" -> searchText.value = cmd.optString("text").take(200)
            // Watch together: someone added a video to this TV's Up next from their phone.
            "enqueue" -> {
                val url = cmd.getString("url")
                from?.let { RemoteLink.addedBy[url] = it }
                val video = VideoItem(url = url, title = cmd.optString("title"), uploader = cmd.optString("uploader"),
                    uploaderUrl = null, thumbnail = cmd.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" },
                    durationSec = 0, views = -1, uploadedText = null, uploadedEpochMs = null)
                if (c?.currentMediaItem == null) {
                    // Nothing playing: it starts now.
                    playRequest.value = PlayRequest(video, 0)
                } else {
                    PlayerConnection.enqueue(video)
                    Toast.makeText(activity, "${from ?: "A phone"} added “${video.title.take(40)}” to Up next",
                        Toast.LENGTH_SHORT).show()
                }
            }
            // A phone named this TV ("Bedroom TV").
            "rename" -> cmd.optString("name").trim().takeIf { it.isNotEmpty() }?.let {
                RemoteLink.deviceName = it
                Toast.makeText(activity, "This TV is now called “$it”", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Presses a remote key inside BipPlay (works like the real remote, only in this app). */
    private fun press(activity: ComponentActivity, code: Int) {
        if (code == KeyEvent.KEYCODE_BACK) {
            activity.onBackPressedDispatcher.onBackPressed()
            return
        }
        val t = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }
}
