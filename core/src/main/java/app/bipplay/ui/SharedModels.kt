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
import kotlinx.coroutines.Job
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
    private var recRows by mutableStateOf<List<Recommendation>>(emptyList())
    private var recProfile by mutableStateOf<String?>(null)
    val recs: List<Recommendation> get() =
        if (recProfile == app.bipplay.data.Profiles.currentId) recRows else emptyList()
    private var recJob: Job? = null
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var round = 0
    private var loadedKey: Any? = null

    fun refreshIfNeeded(key: Any, subs: List<String>) {
        if (key != loadedKey || recProfile != app.bipplay.data.Profiles.currentId) refresh(key, subs)
    }

    fun refresh(key: Any?, subs: List<String>) {
        app.bipplay.data.RecEvents.newRefresh()
        val profile = app.bipplay.data.Profiles.currentId
        recJob?.cancel()
        if (recProfile != profile) { recRows = emptyList(); error = null }
        recProfile = profile
        loadedKey = key
        val request = ++round
        loading = true
        refreshEpisodes()
        recJob = viewModelScope.launch {
            try {
                val found = Recommender.forYou(subs, request)
                if (request == round && profile == app.bipplay.data.Profiles.currentId) {
                    recRows = found; error = null
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (request == round && profile == app.bipplay.data.Profiles.currentId) error = e.friendly()
            } finally {
                if (request == round) loading = false
            }
        }
    }

    /** Series autopilot: resume / next episode (from the home server). */
    private var episodeRows by mutableStateOf<List<Pair<VideoItem, String>>>(emptyList())
    val continueItems: List<Pair<VideoItem, String>> get() =
        if (episodeProfile == app.bipplay.data.Profiles.current.value.id) episodeRows else emptyList()
    private var episodeProfile: String? = null
    private var episodeJob: Job? = null

    /** Quietly refresh Home's episode offers independently of the recommendation engine. */
    fun refreshEpisodes() {
        val profile = app.bipplay.data.Profiles.current.value
        if (episodeProfile != profile.id) {
            episodeJob?.cancel()
            episodeRows = emptyList()
            episodeProfile = profile.id
        }
        if (!Settings.serverConfigured || profile.isGuest) {
            episodeJob?.cancel()
            episodeRows = emptyList()
            return
        }
        if (episodeJob?.isActive == true) return
        episodeJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.bipplay.data.ServerClient.continueWatching() }.getOrNull()
            }
            if (app.bipplay.data.Profiles.current.value.id == profile.id && result != null)
                episodeRows = result
        }
    }

    fun hide(url: String) { recRows = recs.filterNot { it.video.url == url } }
    fun hideChannel(name: String) { recRows = recs.filterNot { it.video.uploader == name } }
}
