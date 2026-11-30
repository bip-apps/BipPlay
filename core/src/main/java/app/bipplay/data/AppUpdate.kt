package app.bipplay.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * "Update available" on the phone: the home server keeps the newest signed BipPlay (fetched from
 * GitHub by its TV updater). The phone compares build numbers and installs with one tap through
 * Android's installer. The TVs are updated by the home server itself.
 */
object AppUpdate {
    data class Offer(val version: String, val build: Long, val size: Long, val sha256: String?)

    private const val PHONE_PACKAGE = "app.bipplay"
    private lateinit var appContext: Context
    private var lastCheck = 0L

    private val _offer = MutableStateFlow<Offer?>(null)
    val offer: StateFlow<Offer?> = _offer
    /** 0..1 while downloading, else null. */
    val progress = MutableStateFlow<Float?>(null)
    val message = MutableStateFlow<String?>(null)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** The phone app (not the TV app, not a side-by-side test copy). */
    val supported: Boolean get() = ::appContext.isInitialized && appContext.packageName == PHONE_PACKAGE

    fun installedBuild(): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(appContext.packageManager.getPackageInfo(appContext.packageName, 0))
    }.getOrDefault(Long.MAX_VALUE)

    /** Asks the home server (at most every 6 hours unless [force]). */
    suspend fun check(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!supported || !Settings.serverConfigured) return@withContext
        val now = System.currentTimeMillis()
        if (!force && now - lastCheck < 6 * 3_600_000L) return@withContext
        lastCheck = now
        runCatching { ServerClient.appUpdate("phone") }
            .onSuccess { o -> _offer.value = o?.takeIf { it.build > installedBuild() } }
            .onFailure { if (force) message.value = "Couldn't check: ${it.message}" }
        if (force && _offer.value == null && message.value == null) message.value = "BipPlay is up to date"
    }

    /** Downloads the update from the home server, checks it, and opens Android's installer. */
    suspend fun downloadAndInstall(context: Context) {
        if (_offer.value == null || progress.value != null) return
        message.value = null
        progress.value = 0f
        val file = File(appContext.cacheDir, "updates/bipplay.apk")
        val result = runCatching {
            withContext(Dispatchers.IO) {
                file.parentFile?.mkdirs()
                // Owner, 2026-11-25: "the download is damaged". It wasn't: the offer (and its
                // checksum) was from an earlier check, and the server had a newer build by then. So
                // ask again right before downloading, and once more if the server changed meanwhile.
                var attempt = 0
                while (true) {
                    val o = runCatching { ServerClient.appUpdate("phone") }.getOrNull()
                        ?.takeIf { it.build > installedBuild() } ?: _offer.value ?: error("no update")
                    _offer.value = o
                    ServerClient.downloadUpdate("phone", file) { done ->
                        if (o.size > 0) progress.value = (done.toFloat() / o.size).coerceIn(0f, 1f)
                    }
                    val want = o.sha256 ?: break
                    if (sha256(file).equals(want, ignoreCase = true)) break
                    file.delete()
                    if (++attempt >= 2) error("the download is damaged (checksum). Try again on home Wi-Fi")
                }
            }
        }
        progress.value = null
        result.onSuccess { install(context, file) }
            .onFailure { message.value = "Update failed: ${it.message}" }
    }

    private fun install(context: Context, file: File) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            // Once: Android asks the owner to allow BipPlay to install its own updates.
            message.value = "Allow BipPlay to install updates, then tap Update again"
            context.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
