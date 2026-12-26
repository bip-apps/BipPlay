package app.bipplay.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import app.bipplay.data.AppUpdate
import app.bipplay.data.ParentAccess
import app.bipplay.data.ParentPolicy
import app.bipplay.data.Profiles
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import app.bipplay.data.TvUpdatePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Phone requests a check; only a local TV remote may approve a verified home-server APK. */
object TvUpdate {
    private const val TV_PACKAGE = "app.bipplay.tv"
    enum class Phase { CHECKING, OFFER, DOWNLOADING, RESULT }
    data class Prompt(val id: Long, val phase: Phase, val offer: AppUpdate.Offer? = null,
                      val text: String = "", val progress: Int? = null)

    val prompt = MutableStateFlow<Prompt?>(null)
    private var counter = 0L
    private var screenReady = false
    private var downloading = false

    val active: Boolean get() = prompt.value != null || downloading
    val canAccept: Boolean get() = screenReady && !active && Settings.serverConfigured &&
        !Profiles.isKid && !Profiles.isGuest && ParentAccess.request.value == null

    fun setScreenReady(context: Context, ready: Boolean) {
        screenReady = ready && context.packageName == TV_PACKAGE
        if (!screenReady) dismiss()
    }

    fun dismiss() { prompt.value = null }
    fun request() {
        if (!canAccept) return
        prompt.value = Prompt(++counter, Phase.CHECKING)
    }

    private fun installed(context: Context): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)

    private fun signers(info: PackageInfo?): Set<String> =
        info?.signingInfo?.apkContentsSigners?.map { sha256(it.toByteArray()) }?.toSet() ?: emptySet()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun current(id: Long): Boolean = prompt.value?.id == id && screenReady &&
        !Profiles.isKid && !Profiles.isGuest && Settings.serverConfigured

    private fun result(id: Long, text: String) {
        if (current(id)) prompt.value = Prompt(id, Phase.RESULT, text = text)
    }

    suspend fun check(context: Context, id: Long) {
        if (!current(id)) return
        try {
            val (offer, build) = withContext(Dispatchers.IO) {
                ServerClient.appUpdate("tv") to PackageInfoCompat.getLongVersionCode(installed(context))
            }
            if (!current(id)) return
            when {
                offer == null -> result(id, "Your home server has no TV update available.")
                offer.build <= build -> result(id, "BipPlay TV is up to date.")
                !TvUpdatePolicy.usableOffer(offer, build) ->
                    result(id, "The update does not include a valid size or checksum. Ask your server administrator.")
                else -> prompt.value = Prompt(id, Phase.OFFER, offer)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            result(id, "Couldn't reach the home server. Try again when it is available.")
        }
    }

    suspend fun approve(context: Context, id: Long) {
        val p = prompt.value?.takeIf { it.id == id && it.phase == Phase.OFFER } ?: return
        val offer = p.offer ?: return
        if (!current(id) || downloading) return
        val pm = context.packageManager
        var openedInstaller = false
        var file: File? = null
        downloading = true
        try {
            if (!pm.canRequestPackageInstalls()) {
                result(id, "Allow BipPlay TV to install updates in Android settings, then request the update again.")
                context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")))
                return
            }
            prompt.value = Prompt(id, Phase.DOWNLOADING, offer, progress = 0)
            val dest = File(context.cacheDir, "updates/tv-update.apk")
            file = dest
            withContext(Dispatchers.IO) {
                // The approved offer is immutable. A changed server offer requires a new local confirmation.
                val fresh = ServerClient.appUpdate("tv")
                require(fresh == offer) { "The server update changed. Request it again." }
                val installed = installed(context)
                val build = PackageInfoCompat.getLongVersionCode(installed)
                require(TvUpdatePolicy.usableOffer(offer, build)) { "No newer valid update is available." }
                require(context.cacheDir.usableSpace > offer.size + 32 * 1024 * 1024) { "Not enough free space on the TV." }
                dest.parentFile?.mkdirs()
                ServerClient.downloadUpdate("tv", dest, maxBytes = offer.size) { bytes ->
                    prompt.update { current ->
                        if (current?.id == id && current.phase == Phase.DOWNLOADING)
                            current.copy(progress = ((bytes * 100 / offer.size).coerceIn(0L, 100L)).toInt())
                        else current
                    }
                }
                require(dest.length() == offer.size && sha256(dest).equals(offer.sha256, true)) { "Update checksum mismatch." }
                val candidate = pm.getPackageArchiveInfo(dest.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                require(TvUpdatePolicy.matchesInstalledPackage(context.packageName, candidate?.packageName, build,
                    candidate?.let { PackageInfoCompat.getLongVersionCode(it) } ?: -1, offer.build,
                    signers(installed), signers(candidate))) {
                    "The APK is not a compatible signed update. Keep your existing app; do not uninstall it."
                }
            }
            // If the owner cancelled, changed profile or left while downloading, never launch the installer.
            if (!current(id)) return
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", dest)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            openedInstaller = true
            result(id, "Android installer opened. Confirm installation on this TV.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result(id, e.message?.take(180) ?: "Update couldn't be opened. Try again.")
        } finally {
            if (!openedInstaller) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { file?.delete() }
            downloading = false
        }
    }
}

@Composable
fun TvUpdateHost() {
    val context = LocalContext.current
    val profile by Profiles.current.collectAsState()
    DisposableEffect(profile.id, profile.isKid, profile.isGuest) {
        TvUpdate.setScreenReady(context, !profile.isKid && !profile.isGuest)
        onDispose { TvUpdate.setScreenReady(context, false) }
    }
    val p by TvUpdate.prompt.collectAsState()
    val pinRequest by ParentAccess.request.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(p?.id) {
        val request = p
        if (request?.phase == TvUpdate.Phase.CHECKING) TvUpdate.check(context, request.id)
    }
    val request = p ?: return
    if (pinRequest != null) return // the local parent gate is above the TV; don't cover its PIN dialog
    AlertDialog(
        onDismissRequest = { TvUpdate.dismiss() },
        title = { Text("BipPlay TV update") },
        text = {
            Text(when (request.phase) {
                TvUpdate.Phase.CHECKING -> "A phone requested an update check. Contacting your home server…"
                TvUpdate.Phase.OFFER -> {
                    val offer = request.offer!!
                    "Version ${offer.version} · ${offer.size / 1_000_000} MB. Install it on this TV? " +
                        "The APK must match this app and its signing key. Android will ask for confirmation."
                }
                TvUpdate.Phase.DOWNLOADING -> "Checking and downloading your update… ${request.progress ?: 0}%"
                TvUpdate.Phase.RESULT -> request.text
            })
        },
        confirmButton = {
            when (request.phase) {
                TvUpdate.Phase.OFFER -> Button(onClick = {
                    ParentAccess.ask(ParentPolicy.Risk.HIGH, "Confirm a TV update", onCancel = {}) {
                        scope.launch { TvUpdate.approve(context, request.id) }
                    }
                }) { Text("Update") }
                TvUpdate.Phase.RESULT -> Button(onClick = { TvUpdate.dismiss() }) { Text("OK") }
                else -> {}
            }
        },
        dismissButton = { TextButton(onClick = { TvUpdate.dismiss() }) { Text("Cancel") } },
    )
}
