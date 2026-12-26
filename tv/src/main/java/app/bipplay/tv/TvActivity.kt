package app.bipplay.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.bipplay.data.RemoteLink
import kotlinx.coroutines.launch
import app.bipplay.data.RecEvents
import app.bipplay.data.SyncManager
import app.bipplay.player.PlayerConnection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

/** BipPlay TV entry point (Fire TV / Android TV home screen). */
/** Asks "Who's watching?" again (the TV app came back after a break). */
object TvWho {
    val ask = kotlinx.coroutines.flow.MutableStateFlow(0)
    fun askAgain() { ask.value++ }
}

class TvActivity : ComponentActivity() {
    private var stoppedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RecEvents.device = "tv" // the server ranks TV and phone viewing separately later
        PlayerConnection.connect(this)
        // Phone -> TV: "play here", pause, seek, arrows, text (only while BipPlay is open).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                RemoteLink.commands.collect { TvRemote.handle(this@TvActivity, it) }
            }
        }
        setContent {
            app.bipplay.ui.BipTheme(tv = true) {
                // Surface supplies the readable default text colour to every TV page.
                Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    androidx.compose.foundation.layout.Box {
                        TvApp()
                        // "Hi <name>!" for a moment after "Who's watching?".
                        app.bipplay.ui.WelcomeOverlay()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Back after a break (screensaver, other apps, TV off): "Who's watching?" again, so a kid
        // never carries on in a grown-up's profile (owner, 2026-11-30: kids searched in Dad's).
        if (stoppedAt > 0 && System.currentTimeMillis() - stoppedAt > 10 * 60_000) TvWho.askAgain()
        stoppedAt = 0
        PlayerConnection.onAppForegroundChanged(true)
        SyncManager.schedule(delayMs = 1_000)
        TvRemote.start()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) stoppedAt = System.currentTimeMillis()
        if (!isChangingConfigurations) { TvRemote.stop(); TvUpdate.dismiss() }
        // Leaving the TV app stops the video; nobody listens to a TV in the background.
        if (!isChangingConfigurations) {
            PlayerConnection.stop()
            PlayerConnection.onAppForegroundChanged(false)
        }
    }
}
