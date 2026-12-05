package app.bipplay.data

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** Saves the last crash to a file so it can be viewed/shared from Settings (nothing is sent anywhere). */
object CrashLog {
    private lateinit var file: File

    fun install(context: Context) {
        file = File(context.filesDir, "last_crash.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Two crashes within a minute: the next start opens fresh (no crash loop).
            runCatching { CrashGuard.recordCrash(context) }
            runCatching { File(context.filesDir, "last_crash.sent").delete() }
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }
                val version = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull()
                file.writeText(
                    "BipPlay $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\n" +
                        "Time: ${java.util.Date()}\nThread: ${thread.name}\n\n$trace",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun last(): String? = if (::file.isInitialized && file.exists()) file.readText() else null

    /** The last crash, if the home server hasn't been told yet. */
    fun unsent(): String? = last()?.takeIf { !sentMarker().exists() }

    fun markSent() {
        if (::file.isInitialized) runCatching { sentMarker().writeText(file.lastModified().toString()) }
    }

    private fun sentMarker() = File(file.parentFile, "last_crash.sent")

    fun clear() {
        if (::file.isInitialized) { file.delete(); sentMarker().delete() }
    }
}
