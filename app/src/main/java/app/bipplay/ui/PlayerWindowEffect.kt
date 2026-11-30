package app.bipplay.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.provider.Settings as SystemSettings
import android.view.OrientationEventListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

private enum class Lock { NONE, LANDSCAPE, PORTRAIT }

/**
 * Single owner of player orientation + Android system bars.
 *
 * Never put orientation policy in PlayerView, VideoScreen, or NavHost.
 * A configuration change cannot send the player back to the browser.
 *
 * Policy while the player is expanded:
 *  - The window follows the device (FULL_USER: sensor when auto-rotate is on, the user's
 *    chosen rotation when it is off). Landscape => fullscreen, portrait => normal player.
 *  - The fullscreen / exit-fullscreen buttons force landscape / portrait. That lock is
 *    released as soon as the phone is physically held that way, so rotating it back
 *    afterwards works again (same as the YouTube app).
 */
@Composable
fun PlayerWindowEffect(expanded: Boolean, fullscreen: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val orientation = LocalConfiguration.current.orientation
    val landscape = orientation == Configuration.ORIENTATION_LANDSCAPE
    var lock by remember { mutableStateOf(Lock.NONE) }

    // Window rotated (sensor or user rotation) => follow it with fullscreen.
    LaunchedEffect(orientation, expanded) {
        if (!expanded) { lock = Lock.NONE; return@LaunchedEffect }
        // The small PiP window is "landscape" too; that is not a rotation.
        if (lock != Lock.NONE || UiFlags.inPictureInPicture) return@LaunchedEffect
        if (UiFlags.fullscreen != landscape) {
            android.util.Log.d("BipPlayUX", "rotation_fullscreen landscape=$landscape")
            UiFlags.fullscreen = landscape
        }
    }

    // Fullscreen toggled while the window is the other way round => a button did it: force it.
    LaunchedEffect(fullscreen) {
        if (!expanded) { lock = Lock.NONE; return@LaunchedEffect }
        if (fullscreen != landscape) lock = if (fullscreen) Lock.LANDSCAPE else Lock.PORTRAIT
    }

    // Physical orientation (independent of the window): releases a button lock once the
    // phone is held the requested way. Only with auto-rotate on, else the lock stays.
    DisposableEffect(activity, expanded) {
        val owner = activity
        if (owner == null || !expanded) return@DisposableEffect onDispose { }
        val listener = object : OrientationEventListener(owner) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN || lock == Lock.NONE) return
                val autoRotate = SystemSettings.System.getInt(
                    owner.contentResolver, SystemSettings.System.ACCELEROMETER_ROTATION, 0) == 1
                if (!autoRotate) return
                val physicalPortrait = degrees <= 25 || degrees >= 335 || degrees in 155..205
                val physicalLandscape = degrees in 65..115 || degrees in 245..295
                if ((lock == Lock.LANDSCAPE && physicalLandscape) ||
                    (lock == Lock.PORTRAIT && physicalPortrait)) {
                    android.util.Log.d("BipPlayUX", "orientation_lock_released was=$lock")
                    lock = Lock.NONE
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }

    LaunchedEffect(activity, expanded, fullscreen, lock) {
        val owner = activity ?: return@LaunchedEffect
        owner.requestedOrientation = when {
            !expanded -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            lock == Lock.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            lock == Lock.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        val insets = WindowCompat.getInsetsController(owner.window, owner.window.decorView)
        if (fullscreen) {
            insets.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
        android.util.Log.d("BipPlayUX",
            "window_mode expanded=$expanded fullscreen=$fullscreen lock=$lock")
    }

    DisposableEffect(activity) {
        onDispose {
            activity?.let {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(it.window, it.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}
