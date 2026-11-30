package app.bipplay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.app.PictureInPictureParams
import android.util.Rational
import app.bipplay.data.Pairing
import app.bipplay.data.Settings
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import app.bipplay.ui.UiFlags
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import app.bipplay.data.SyncManager
import app.bipplay.player.PlayerConnection
import app.bipplay.ui.ExternalLink
import app.bipplay.ui.BipPlayApp
import app.bipplay.ui.BipPlayTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService.LinkType

class MainActivity : ComponentActivity() {

    private val pendingLink = MutableStateFlow<ExternalLink?>(null)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** QR scanner for connecting to the home server. */
    private val qrScanner = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult // cancelled
        val offer = Pairing.parse(text)
        if (offer != null) Pairing.pending.value = offer
        else android.widget.Toast.makeText(this, "That's not a BipPlay QR code", android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        PlayerConnection.connect(this)
        addOnPictureInPictureModeChangedListener { info ->
            UiFlags.inPictureInPicture = info.isInPictureInPictureMode
        }
        askNotificationPermission()
        // Take it with you (phone only): refresh copies while charging on Wi-Fi.
        app.bipplay.data.OfflineCopies.supported = true
        app.bipplay.download.OfflineJob.schedule(this)
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Pairing.scanner = {
                qrScanner.launch(
                    ScanOptions()
                        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        .setPrompt("Point at the BipPlay QR code")
                        .setBeepEnabled(false)
                        .setOrientationLocked(false),
                )
            }
        }
        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            BipPlayTheme {
                BipPlayApp(pendingLink)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isChangingConfigurations) Pairing.scanner = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Home pressed while a video plays in the open player: keep watching in a floating window. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val playing = PlayerConnection.controller.value?.isPlaying == true
        if (Settings.pictureInPicture && UiFlags.playerExpanded && playing && !Settings.audioOnly &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build(),
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        PlayerConnection.onAppForegroundChanged(true)
        SyncManager.schedule(delayMs = 1_000)
        // While open, this phone is in the TVs' "Watch on…" list.
        app.bipplay.data.RemoteLink.startListening("phone")
    }

    override fun onStop() {
        super.onStop()
        // Keep playing in the background, but only fetch audio.
        if (!isChangingConfigurations) PlayerConnection.onAppForegroundChanged(false)
        if (!isChangingConfigurations) app.bipplay.data.RemoteLink.stopListening()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Handles YouTube links shared to the app or opened from a browser. */
    private fun handleIntent(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        // A parent alert (ntfy "Click"): bipplay://report opens the family report.
        if (text.startsWith("bipplay://report")) { setIntent(intent!!.putExtra("open", "report")); return }
        // A family invite: kept, and used as soon as the home server can be reached.
        app.bipplay.data.FamilyInvite.parse(text)?.let {
            app.bipplay.data.FamilyInvite.accept(it)
            android.widget.Toast.makeText(this, "Invite saved. BipPlay works now; it joins the family by itself " +
                "the first time this phone is on the home Wi-Fi.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        // A pairing link (home server QR code): ask before connecting.
        Pairing.parse(text)?.let { Pairing.pending.value = it; return }
        val url = Regex("https?://\\S+").find(text)?.value ?: return
        val service = ServiceList.YouTube
        pendingLink.value = runCatching {
            when (service.getLinkTypeByUrl(url)) {
                LinkType.STREAM -> ExternalLink.Video(url)
                LinkType.CHANNEL -> ExternalLink.Channel(url)
                LinkType.PLAYLIST -> ExternalLink.Playlist(url)
                else -> null
            }
        }.getOrNull()
    }
}
