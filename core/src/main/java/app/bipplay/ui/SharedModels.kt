package app.bipplay.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.bipplay.data.Dislikes
import app.bipplay.data.Recommendation
import app.bipplay.data.Recommender
import app.bipplay.data.Resolved
import app.bipplay.data.Resolver
import app.bipplay.data.Settings
import app.bipplay.data.VideoItem
import app.bipplay.data.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// View models and types shared by the phone app and the TV app.

/** A link opened from another Android application. */
sealed interface ExternalLink {
    data class Video(val url: String) : ExternalLink
    data class Channel(val url: String) : ExternalLink
    data class Playlist(val url: String) : ExternalLink
}

class VideoViewModel(private val url: String) : ViewModel() {
    var info by mutableStateOf<Resolved?>(null)
    var dislikes by mutableStateOf<Long?>(null)
    var error by mutableStateOf<String?>(null)
    /** Kids: the home server held this video back; "Ask a parent" is shown instead of the error. */
    var askParent by mutableStateOf(false)

    /** Grown-ups: YouTube marks this video for viewer discretion; the dialog asks before anything plays. */
    var discretionFor by mutableStateOf<String?>(null)

    init { load() }

    fun load() {
        error = null
        askParent = false
        discretionFor = null
        viewModelScope.launch {
            runCatching { Resolver.resolve(url) }
                .onSuccess { r ->
                    info = r
                    if (Settings.showDislikes) {
                        dislikes = withContext(Dispatchers.IO) { runCatching { Dislikes.count(url) }.getOrNull() }
                    }
                }
                .onFailure {
                    error = it.friendly()
                    askParent = it.asksParent()
                    discretionFor = it.viewerDiscretionVideo()
                }
        }
    }

    /** "Play" in the viewer-discretion dialog: confirm for this video only, then look it up again. */
    fun playAnyway() {
        discretionFor?.let { app.bipplay.engine.ViewerDiscretion.confirm(it) }
        load()
    }

    /** "Cancel": nothing plays; the retry button asks again. */
    fun declineDiscretion() {
        discretionFor = null
        error = "Not played: YouTube marks this video for viewer discretion."
    }
}

class FeedViewModel : ViewModel() {
    var videos by mutableStateOf<List<VideoItem>>(emptyList())
    var refreshing by mutableStateOf(false)
    private var loadedFor: List<String>? = null

    fun refreshIfNeeded(urls: List<String>) {
        if (urls != loadedFor) refresh(urls)
    }

    fun refresh(urls: List<String>) {
        loadedFor = urls
        if (urls.isEmpty()) {
            videos = emptyList()
            return
        }
        refreshing = true
        viewModelScope.launch {
            videos = YouTube.feed(urls)
            refreshing = false
        }
    }
}

/** Loads the "For you" recommendations (see [Recommender]). */
class ForYouViewModel : ViewModel() {
    var recs by mutableStateOf<List<Recommendation>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var round = 0
    private var loadedKey: Any? = null

    fun refreshIfNeeded(key: Any, subs: List<String>) {
        if (key != loadedKey) refresh(key, subs)
    }

    fun refresh(key: Any?, subs: List<String>) {
        app.bipplay.data.RecEvents.newRefresh()
        loadedKey = key
        round++
        loading = true
        viewModelScope.launch {
            runCatching { Recommender.forYou(subs, round) }
                .onSuccess { recs = it; error = null }
                .onFailure { error = it.friendly() }
            continueItems = if (Settings.serverConfigured) withContext(Dispatchers.IO) {
                runCatching { app.bipplay.data.ServerClient.continueWatching() }.getOrDefault(emptyList())
            } else emptyList()
            loading = false
        }
    }

    /** Series autopilot: resume / next episode (from the home server). */
    var continueItems by mutableStateOf<List<Pair<VideoItem, String>>>(emptyList())

    fun hide(url: String) { recs = recs.filterNot { it.video.url == url } }
    fun hideChannel(name: String) { recs = recs.filterNot { it.video.uploader == name } }
}
