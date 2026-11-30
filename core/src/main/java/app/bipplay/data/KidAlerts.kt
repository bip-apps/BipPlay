package app.bipplay.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * On a parent's phone: "Yanis searched “…” on BipPlay — blocked". The home server refuses a kid's
 * search for something not for kids and keeps an alert; this checks for new ones every ~15 minutes
 * (and when the app opens). Never on a kid's or guest profile, never on the TV.
 */
object KidAlerts {
    const val CHANNEL = "kid_alerts"
    private const val PREFS = "kid_alerts"

    fun schedule(context: Context) {
        if (context.packageName != "app.bipplay") return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Kids safety", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "When a kid searches for something not for kids, or asks to watch a video" },
        )
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(KidAlertsJob.ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(KidAlertsJob.ID, ComponentName(context, KidAlertsJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .build(),
        )
    }

    suspend fun check(context: Context) = withContext(Dispatchers.IO) {
        if (context.packageName != "app.bipplay") return@withContext
        if (!Settings.serverConfigured || Profiles.isKid || Profiles.isGuest) return@withContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val since = prefs.getInt("since", 0)
        val (alerts, last) = ServerClient.kidAlerts(since)
        prefs.edit().putInt("since", last).apply()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return@withContext
        }
        // First time on this phone: only what happened in the last day, not the whole past.
        val dayAgo = System.currentTimeMillis() / 1000 - 24 * 3600
        val fresh = alerts.filter { since > 0 || it.at >= dayAgo }
        if (fresh.isEmpty()) return@withContext
        val open = PendingIntent.getActivity(
            context, 1,
            (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
                .putExtra("open", "report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val nm = context.getSystemService(NotificationManager::class.java)
        // "Ask a parent": one notification per kid, listing what they asked for.
        fresh.filter { it.kind == "ask" }.groupBy { it.name }.forEach { (name, list) ->
            val titles = list.map { "“${it.text}”" }
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(if (list.size == 1) "$name asks to watch a video" else "$name asks to watch ${list.size} videos")
                .setContentText(titles.joinToString(", "))
                .setStyle(NotificationCompat.BigTextStyle().bigText(titles.joinToString("\n") + "\nTap to allow or say no."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(("kid-ask-$name").hashCode(), n)
        }
        // A confusing search (most results need a parent): the requests are already waiting.
        fresh.filter { it.kind == "doubtful_search" }.groupBy { it.name }.forEach { (name, list) ->
            val lines = list.map { a -> "“${a.text}”: ${a.held} videos wait" + (if (a.channels.isNotEmpty()) " (${a.channels.joinToString(", ")})" else "") }
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(if (list.size == 1) "$name's search needs you" else "$name's searches need you")
                .setContentText(lines.first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n") + "\nTap: allow the channel, this video, or say no."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(("kid-doubt-$name").hashCode(), n)
        }
        // One notification per kid, listing what was blocked.
        fresh.filter { it.kind == "blocked_search" }.groupBy { it.name }.forEach { (name, list) ->
            val words = list.map { "“${it.text}”" }
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("$name searched for something not for kids")
                .setContentText(words.joinToString(", ") + " · blocked, nothing was shown")
                .setStyle(NotificationCompat.BigTextStyle().bigText(
                    list.joinToString("\n") { "“${it.text}” at ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it.at * 1000))}" } +
                        "\nBipPlay blocked ${if (list.size == 1) "this search" else "these searches"}: nothing was shown."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(("kid-alert-$name").hashCode(), n)
        }
    }
}

class KidAlertsJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            runCatching { KidAlerts.check(this@KidAlertsJob) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        const val ID = 4209
    }
}
