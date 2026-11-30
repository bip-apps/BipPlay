package app.bipplay.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.bipplay.data.Settings
import app.bipplay.data.SyncManager

/**
 * Lets the home server set up BipPlay TV without typing on the TV: after installing the app
 * over adb, the server's TV updater sends the server address and token here.
 *
 * Security: the manifest protects this receiver with WRITE_SECURE_SETTINGS, a permission
 * that normal apps can never get; only adb (shell) and the system hold it. So no other app on
 * the TV can redirect BipPlay TV to another server.
 *
 *   adb shell am broadcast -a app.bipplay.tv.PROVISION \
 *       -n app.bipplay.tv/.ProvisionReceiver --es server_url https://… --es token … \
 *       [--es lan_address 192.168.1.20] [--es pin <sha256 of the server certificate, 64 hex>]
 */
class ProvisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val url = intent.getStringExtra("server_url")?.trim().orEmpty()
        val token = intent.getStringExtra("token")?.trim().orEmpty()
        if (!url.startsWith("https://") || token.length < 24) {
            Log.w(TAG, "provisioning ignored: https:// address and a token of 24+ characters required")
            resultCode = 2
            return
        }
        // "Home Wi-Fi only" server (no domain): its certificate's SHA-256 fingerprint, pinned (optional).
        val pinRaw = intent.getStringExtra("pin")?.trim().orEmpty()
        val pin = app.bipplay.data.CertPin.normalize(pinRaw)
        if (pinRaw.isNotEmpty() && pin == null) {
            Log.w(TAG, "provisioning ignored: pin must be 64 hex characters (SHA-256 of the certificate)")
            resultCode = 2
            return
        }
        Settings.serverUrl = url
        Settings.serverToken = token
        Settings.setServerPin(runCatching { java.net.URI(url).host }.getOrNull(), pin)
        // Home-network IP of the server when the TV has no Tailscale (optional).
        Settings.serverLanAddress = intent.getStringExtra("lan_address")?.trim().orEmpty()
        Settings.syncEnabled = true
        SyncManager.schedule(delayMs = 1_000)
        Log.i(TAG, "home server configured by the TV updater") // never log the token
        resultCode = 1
    }

    companion object {
        const val ACTION = "app.bipplay.tv.PROVISION"
        private const val TAG = "BipPlayTV"
    }
}
