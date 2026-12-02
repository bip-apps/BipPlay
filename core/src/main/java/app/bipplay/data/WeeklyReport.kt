package app.bipplay.data

import android.Manifest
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
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

/**
 * Sunday evening on a parent's phone: "Your family's week on BipPlay", each kid's watch time,
 * learning stars and favourite channel. Once a week (Sunday from 17:00, or Monday if missed).
 * Never on a kid's or guest profile, never on the TV.
 */
object WeeklyReport {
    const val CHANNEL = "family"
    private const val PREFS = "weekly_report"
    private const val NOTIFICATION_ID = 7310

    fun schedule(context: Context) {
        if (context.packageName != "app.bipplay") return
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        // Hourly since 0.18 (the evening summary): re-schedule an older 3-hour job once.
        scheduler.getPendingJob(WeeklyReportJob.ID)?.let { if (it.intervalMillis <= 60 * 60 * 1000L) return }
        scheduler.schedule(
            JobInfo.Builder(WeeklyReportJob.ID, ComponentName(context, WeeklyReportJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(60 * 60 * 1000L)
                .build(),
        )
    }

    /** Each evening (from 19:00): today for each kid: time, searches, anything refused or doubtful. */
    suspend fun maybeNotifyToday(context: Context, now: LocalDateTime = LocalDateTime.now(Settings.kidsZone)) = withContext(Dispatchers.IO) {
        if (!Settings.serverConfigured || Profiles.isKid || Profiles.isGuest || now.hour < 19) return@withContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = now.toLocalDate().toEpochDay()
        if (prefs.getLong("last_day", -1) == day) return@withContext
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return@withContext
        }
        val kids = ServerClient.weeklySummary(days = 1)
        prefs.edit().putLong("last_day", day).apply()
        val active = kids.filter { it.minutes > 0 || it.searches > 0 }
        if (active.isEmpty()) return@withContext
        val lines = active.map { k ->
            val time = if (k.minutes >= 60) "${k.minutes / 60} h ${k.minutes % 60} min" else "${k.minutes} min"
            listOfNotNull(
                (k.avatar?.let { "$it " } ?: "") + k.name, time,
                if (k.searches > 0) "${k.searches} searches" else null,
                if (k.refused > 0) "⚠️ ${k.refused} refused" else null,
                if (k.doubtful > 0) "${k.doubtful} needed you" else null,
                if (k.nearLine > 0) "${k.nearLine} near the line" else null,
                k.topChannel?.let { "mostly $it" },
            ).joinToString(" · ")
        }
        val open = PendingIntent.getActivity(
            context, 2,
            (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
                .putExtra("open", "report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle("Today on BipPlay")
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID + 1, n)
    }

    suspend fun maybeNotify(context: Context, now: LocalDateTime = LocalDateTime.now()) = withContext(Dispatchers.IO) {
        runCatching { maybeNotifyToday(context) }
        if (!Settings.serverConfigured || Profiles.isKid || Profiles.isGuest) return@withContext
        val due = (now.dayOfWeek == DayOfWeek.SUNDAY && now.hour >= 17) || now.dayOfWeek == DayOfWeek.MONDAY
        if (!due) return@withContext
        val sunday = now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)).toEpochDay()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong("last_week", -1) == sunday) return@withContext
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return@withContext
        }
        val kids = ServerClient.weeklySummary()
        prefs.edit().putLong("last_week", sunday).apply()
        if (kids.isEmpty()) return@withContext
        val lines = kids.map { k ->
            val time = if (k.minutes >= 60) "${k.minutes / 60} h ${k.minutes % 60} min" else "${k.minutes} min"
            listOfNotNull(
                (k.avatar?.let { "$it " } ?: "") + k.name, time,
                if (k.stars > 0) "⭐ ${k.stars}" else null,
                if (k.themes.isNotEmpty()) "mostly ${k.themes.joinToString(", ")}" else k.topChannel?.let { "loved $it" },
            ).joinToString(" · ")
        }
        val open = PendingIntent.getActivity(
            context, 0,
            (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
                .putExtra("open", "report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle("Your family's week on BipPlay")
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }

    /** Lets a test or the next week start over (not used by the app itself). */
    internal fun forget(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
}

/** Wakes up every few hours (Android decides exactly when) to see if the weekly summary is due. */
class WeeklyReportJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            runCatching { WeeklyReport.maybeNotify(this@WeeklyReportJob) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        const val ID = 4208
    }
}
