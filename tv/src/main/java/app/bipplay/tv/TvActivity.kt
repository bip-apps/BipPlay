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
            MaterialTheme(colorScheme = tvColors) {
                // Surface supplies the readable default text colour to every TV page.
                Surface(color = tvColors.background, contentColor = tvColors.onBackground) {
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
        if (!isChangingConfigurations) TvRemote.stop()
        // Leaving the TV app stops the video; nobody listens to a TV in the background.
        if (!isChangingConfigurations) {
            PlayerConnection.stop()
            PlayerConnection.onAppForegroundChanged(false)
        }
    }
}

// Bright accents retain their colour; foregrounds are paired explicitly for readability.
private val tvColors = darkColorScheme(
    primary = Color(0xFF4EE9FA),
    onPrimary = Color(0xFF071526),
    primaryContainer = Color(0xFF164553),
    onPrimaryContainer = Color(0xFFF5F8FF),
    secondary = Color(0xFFC7B4FF),
    onSecondary = Color(0xFF17102C),
    secondaryContainer = Color(0xFF34294F),
    onSecondaryContainer = Color(0xFFF5F8FF),
    tertiary = Color(0xFF93E6C0),
    onTertiary = Color(0xFF08271B),
    tertiaryContainer = Color(0xFF183F31),
    onTertiaryContainer = Color(0xFFF5F8FF),
    background = Color(0xFF0A1022),
    onBackground = Color(0xFFF5F8FF),
    surface = Color(0xFF0A1022),
    onSurface = Color(0xFFF5F8FF),
    surfaceVariant = Color(0xFF26324C),
    onSurfaceVariant = Color(0xFFCBD5EA),
    surfaceContainerLowest = Color(0xFF070C18),
    surfaceContainerLow = Color(0xFF111A30),
    surfaceContainer = Color(0xFF182242),
    surfaceContainerHigh = Color(0xFF202D4A),
    surfaceContainerHighest = Color(0xFF293852),
    surfaceTint = Color(0xFF4EE9FA),
    outline = Color(0xFF9BAAC5),
    outlineVariant = Color(0xFF63748F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF69302E),
    onErrorContainer = Color(0xFFFFEDEA),
    inverseSurface = Color(0xFFE3E9F5),
    inverseOnSurface = Color(0xFF121B2D),
    inversePrimary = Color(0xFF00535E),
)
