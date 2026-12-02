package app.bipplay

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.bipplay.data.CrashLog
import app.bipplay.data.EngineStats
import app.bipplay.data.HistoryStore
import app.bipplay.data.InterestStore
import app.bipplay.data.Profiles
import app.bipplay.data.LikeStore
import app.bipplay.data.Http
import app.bipplay.data.OkHttpDownloader
import app.bipplay.data.Settings
import app.bipplay.data.SubscriptionStore
import app.bipplay.data.SyncManager
import app.bipplay.download.DownloadManager
import app.bipplay.engine.ClientProfiles
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.Locale

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Settings.init(this)
        EngineStats.init(this)
        app.bipplay.data.OfflineCopies.init(this)
        ClientProfiles.init(this)
        app.bipplay.engine.EngineRules.init(this) // after EngineStats: the ways-in health

        // Tell NewPipeExtractor how to make HTTP requests and which language/country to use.
        val locale = Locale.getDefault()
        val localization = runCatching { Localization.fromLocale(locale) }
            .getOrDefault(Localization.DEFAULT)
        val country = if (locale.country.isNullOrBlank()) ContentCountry.DEFAULT
        else ContentCountry(locale.country)
        NewPipe.init(OkHttpDownloader(Http.client), localization, country)

        Profiles.init(this) // before the stores: each profile has its own copy
        app.bipplay.data.KidsCatalog.init(this)
        app.bipplay.data.KidsGuard.init(this)
        app.bipplay.data.KidsWords.init(this)
        app.bipplay.sources.Sources.init(this) // the legal sources besides YouTube (docs/SOURCES.md)
        SubscriptionStore.init(this)
        HistoryStore.init(this)
        InterestStore.init(this)
        LikeStore.init(this)
        app.bipplay.data.MyPlaylistStore.init(this)
        SyncManager.init()
        app.bipplay.data.RemoteLink.init(this)
        DownloadManager.init(this)

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(DOWNLOAD_CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(app.bipplay.data.WeeklyReport.CHANNEL, "Family week",
                NotificationManager.IMPORTANCE_DEFAULT),
        )
        app.bipplay.data.AppUpdate.init(this)
        app.bipplay.data.WeeklyReport.schedule(this)
        app.bipplay.data.KidAlerts.schedule(this)
        app.bipplay.data.FamilyInvite.init(this)
        app.bipplay.data.FriendCircles.init(this)   // circles (public app only; nothing in the family build)
        // Home or away: re-check the home Wi-Fi route whenever the network changes.
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        app.bipplay.data.HomeLink.reset()
                        app.bipplay.data.FamilyInvite.tryNow() // maybe just arrived home
                    }
                    override fun onLost(network: android.net.Network) = app.bipplay.data.HomeLink.reset()
                },
            )
        }
    }

    companion object {
        const val DOWNLOAD_CHANNEL = "downloads"
    }
}
