package app.bipplay.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.bipplay.data.LinkDetect
import app.bipplay.data.Profiles
import app.bipplay.data.ResultItem
import app.bipplay.data.SearchEntry
import app.bipplay.data.SearchHistoryBook
import app.bipplay.data.SearchHistoryStore
import app.bipplay.data.SearchRequestGate
import app.bipplay.data.SearchSuggest
import app.bipplay.data.Settings
import app.bipplay.data.YouTube
import app.bipplay.data.isShort
import app.bipplay.sources.SearchFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

/**
 * The search screen's state. The query, the filter and "showing results" survive the app being
 * closed by Android (SavedStateHandle); the results are fetched again then. Suggestions while typing
 * come from this phone only (owner, 2026-12-03): nothing is sent until you search.
 */
class SearchViewModel(private val saved: SavedStateHandle) : ViewModel() {
    var query by mutableStateOf(saved.get<String>("q") ?: SearchHistoryStore.lastQuery)
        private set
    var suggestions by mutableStateOf<List<SearchSuggest.Suggestion>>(emptyList())
    var results by mutableStateOf<List<ResultItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var showingResults by mutableStateOf(false)
    /** Which sources to search; remembered per profile (owner, 2026-12-03). */
    var filter by mutableStateOf(
        (saved.get<String>("f") ?: SearchHistoryStore.filter)?.let { n -> SearchFilter.entries.firstOrNull { it.name == n } } ?: SearchFilter.ALL,
    )
    /** A kid's harmful search, or nothing safe found: ideas instead of an error. */
    var somethingElse by mutableStateOf<app.bipplay.data.UnifiedSearch.SomethingElse?>(null)
    /** "Did you mean …?" from this phone's own words, when a search found little. */
    var didYouMean by mutableStateOf<String?>(null)
    /** A pasted link we can open directly. */
    var link by mutableStateOf<LinkDetect.Link?>(null)
    private var searchedQuery = ""
    private var nextPage by mutableStateOf<Page?>(null)
    val hasMore: Boolean get() = nextPage != null
    var loadingMore by mutableStateOf(false)
        private set
    var pageError by mutableStateOf<String?>(null)
        private set
    private var searchJob: Job? = null
    private var pageJob: Job? = null
    private val ownerId = Profiles.currentId
    private val gate = SearchRequestGate(ownerId)

    private fun invalidateRequests() {
        gate.invalidate()
        searchJob?.cancel()
        pageJob?.cancel()
        nextPage = null
        loading = false
        loadingMore = false
        pageError = null
    }

    init {
        // Profile-specific ViewModels remain in memory. Never allow an in-flight request to
        // populate them after a switch (the search engines read the active profile).
        viewModelScope.launch {
            Profiles.current.collect { profile ->
                if (profile.id != ownerId) {
                    invalidateRequests()
                    showingResults = false
                    saved["shown"] = false
                    results = emptyList()
                    somethingElse = null
                    error = null
                }
            }
        }
        // Back after Android closed the app: the same search again.
        if (saved.get<Boolean>("shown") == true && query.isNotBlank()) search(query)
        else refreshSuggestions()
    }

    fun onQueryChange(value: String) {
        if (Profiles.currentId != ownerId) return
        invalidateRequests()
        query = value
        saved["q"] = value
        showingResults = false
        saved["shown"] = false
        error = null
        somethingElse = null
        didYouMean = null
        if (value.isNotBlank()) Bip.typing()
        refreshSuggestions()
    }

    fun refreshSuggestions() {
        if (Profiles.currentId != ownerId) return
        link = LinkDetect.detect(query, app.bipplay.sources.Sources.peertubeInstances.map { it.host })
        suggestions = if (link != null) emptyList() else LocalSearch.suggest(query)
    }

    fun search(q: String = query) {
        if (q.isBlank() || Profiles.currentId != ownerId) return
        invalidateRequests()
        val request = gate.current
        val clean = q.trim()
        query = clean
        saved["q"] = clean
        saved["shown"] = true
        searchedQuery = clean
        link = null
        suggestions = emptyList()
        showingResults = true
        loading = true
        error = null
        somethingElse = null
        didYouMean = null
        SearchHistoryStore.record(clean)
        SearchHistoryStore.lastQuery = clean
        Bip.searching()
        val f = filter
        results = emptyList()
        searchJob = viewModelScope.launch {
            runCatching {
                app.bipplay.data.UnifiedSearch.search(clean, f) { primary ->
                    withContext(Dispatchers.Main) {
                        if (gate.accepts(request, Profiles.currentId)) results = primary.distinctBy(::resultKey)
                    }
                }
            }.onSuccess {
                    if (!gate.accepts(request, Profiles.currentId)) return@onSuccess
                    results = it.items.distinctBy(::resultKey)
                    nextPage = it.nextPage
                    somethingElse = it.somethingElse
                    if (it.items.size < 3 && it.somethingElse == null) didYouMean = LocalSearch.didYouMean(clean)
                    // A kid's search for something not for kids: Bip shakes his head, gently, with ideas.
                    if (it.somethingElse != null && Profiles.isKid) Bip.refused()
                    else Bip.found(clean, it.items.size, it.items.count { r -> r is ResultItem.Video && r.item.held })
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    if (!gate.accepts(request, Profiles.currentId)) return@onFailure
                    error = it.friendly()
                    didYouMean = LocalSearch.didYouMean(clean)
                    // A kid's search for something not for kids: Bip shakes his head and says so.
                    if (Profiles.isKid && (it is app.bipplay.data.KidsGuard.NotForKids ||
                            (it is app.bipplay.data.ServerClient.ServerException && !it.askParent &&
                                it.message.orEmpty().contains("something else")))) Bip.refused()
                    else Bip.react(Bip.Move.IDLE)
                }
            if (gate.accepts(request, Profiles.currentId)) loading = false
        }
    }

    fun pick(f: SearchFilter) {
        if (f == filter || Profiles.currentId != ownerId) return
        filter = f
        saved["f"] = f.name
        SearchHistoryStore.filter = f.name
        if (showingResults && searchedQuery.isNotBlank()) search(searchedQuery)
    }

    fun loadMore(retry: Boolean = false) {
        if (Profiles.currentId != ownerId || !showingResults || loading || error != null) return
        val page = nextPage ?: return
        if (!filter.includesYouTube || loadingMore || (pageError != null && !retry)) return
        val request = gate.current
        val queryAtRequest = searchedQuery
        loadingMore = true
        pageError = null
        pageJob = viewModelScope.launch {
            runCatching { YouTube.searchMore(queryAtRequest, page) }
                .onSuccess {
                    if (!gate.accepts(request, Profiles.currentId)) return@onSuccess
                    results = (results + it.items).distinctBy(::resultKey)
                    nextPage = it.nextPage
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    if (gate.accepts(request, Profiles.currentId)) pageError = it.friendly()
                }
            if (gate.accepts(request, Profiles.currentId)) loadingMore = false
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    openVideo: (String) -> Unit,
    openChannel: (String) -> Unit,
    openPlaylist: (String) -> Unit,
    openMyPlaylist: (String) -> Unit = {},
    // One search screen per profile: a switch never shows the last person's query or results.
    vm: SearchViewModel = viewModel(key = "search:" + Profiles.current.collectAsState().value.id),
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val historyState = rememberLazyListState()
    val field = remember { FocusRequester() }
    val me by Profiles.current.collectAsState()
    val history by SearchHistoryStore.entries.collectAsState()
    val kid = me.isKid
    // Filter already fetched results locally; all source and parental filters remain authoritative.
    var kind by androidx.compose.runtime.saveable.rememberSaveable(me.id) { mutableStateOf("All") }
    LaunchedEffect(vm.query) { kind = "All" }
    val shown = vm.results.filter { !(Settings.hideShorts && it is ResultItem.Video && it.item.isShort) }

    fun done() { focus.clearFocus(); keyboard?.hide() }
    fun open(l: LinkDetect.Link) {
        done()
        when (l.kind) {
            LinkDetect.Kind.VIDEO -> openVideo(l.url)
            LinkDetect.Kind.CHANNEL -> openChannel(l.url)
            LinkDetect.Kind.PLAYLIST -> openPlaylist(l.url)
        }
    }
    fun submit() {
        val l = vm.link
        if (l != null) open(l) else { done(); vm.search() }
    }
    fun pickSuggestion(s: SearchSuggest.Suggestion) {
        when (s.kind) {
            SearchSuggest.Kind.HISTORY -> { done(); vm.search(s.text) }
            SearchSuggest.Kind.PLAYLIST -> { done(); s.target?.let(openMyPlaylist) }
            SearchSuggest.Kind.CHANNEL -> { done(); s.target?.let(openChannel) }
            // A source's name: search only there, then type what to look for.
            SearchSuggest.Kind.SOURCE -> {
                SearchFilter.entries.firstOrNull { it.name == s.target }?.let(vm::pick)
                vm.onQueryChange("")
            }
        }
    }
    // Remove one search, with Undo (a kid's profile: a parent first).
    fun removeOne(q: String) {
        val change = SearchHistoryStore.remove(q)
        if (change is SearchHistoryBook.Change.Done && change.undo.isNotEmpty()) undoLater(scope, snackbar, "Search removed", change.undo)
        vm.refreshSuggestions()
    }
    fun clearAll() {
        val run = { parentOk: Boolean ->
            val change = SearchHistoryStore.clearAll(parentOk)
            if (change is SearchHistoryBook.Change.Done && change.undo.isNotEmpty())
                undoLater(scope, snackbar, "Search history cleared", change.undo)
            vm.refreshSuggestions()
        }
        if (kid) app.bipplay.data.ParentAccess.ask(app.bipplay.data.ParentPolicy.Risk.MEDIUM,
            "Clearing ${me.name}'s searches needs a parent") { run(true) }
        else run(false)
    }

    // Opening Search: the cursor in the box and the keyboard up (not when coming back to results).
    // Not while "Who's watching?" covers it (owner, 2026-12-04: the keyboard popped up over the profiles).
    LaunchedEffect(vm) { vm.refreshSuggestions() }
    LaunchedEffect(vm, UiFlags.profilesOpen) {
        if (UiFlags.profilesOpen) return@LaunchedEffect
        if (!vm.showingResults) runCatching { field.requestFocus(); keyboard?.show() }
    }
    // Bip has an idea for a kid who hasn't typed anything yet (tap his bubble to search it).
    LaunchedEffect(vm) {
        kotlinx.coroutines.delay(3_500)
        if (vm.query.isBlank() && !vm.showingResults) Bip.suggest { q -> done(); vm.search(q) }
    }
    // Scrolling the results or the history: the keyboard goes away.
    LaunchedEffect(listState) { snapshotFlow { listState.isScrollInProgress }.collect { if (it) done() } }
    LaunchedEffect(historyState) { snapshotFlow { historyState.isScrollInProgress }.collect { if (it) done() } }

    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 5
        }
    }
    LaunchedEffect(listState, vm) {
        snapshotFlow { Triple(nearEnd, vm.showingResults, vm.loading) }.collect { (near, shows, loading) ->
            if (near && shows && !loading) vm.loadMore()
        }
    }

    // 🎤: the phone's speech recogniser, offline when it can; hidden when there is none.
    val voiceAvailable = remember { LocalSearch.voiceAvailable(context) }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) LocalSearch.voiceResult(result.data)?.let { vm.onQueryChange(it); submit() }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = vm.query,
                onValueChange = vm::onQueryChange,
                placeholder = { Text("Search or paste a link") },
                shape = MaterialTheme.shapes.medium,
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    Row {
                        if (vm.query.isNotEmpty()) {
                            IconButton(onClick = { vm.onQueryChange(""); runCatching { field.requestFocus(); keyboard?.show() } }) {
                                Icon(Icons.Default.Clear, "Clear")
                            }
                        } else if (voiceAvailable) {
                            IconButton(onClick = {
                                runCatching { voice.launch(LocalSearch.voiceIntent()) }
                            }) { Icon(Icons.Default.Mic, "Search by voice") }
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(field)
                    // A hardware keyboard's Enter searches too.
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) { submit(); true } else false
                    },
            )
            Button(onClick = ::submit, enabled = vm.query.isNotBlank()) { Text("Search") }
            }

            SourceFilterRow(vm.filter, vm::pick)

            vm.link?.let { l ->
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    AssistChip(onClick = { open(l) }, leadingIcon = { Icon(Icons.Default.Link, null) }, label = {
                        Text(when (l.kind) {
                            LinkDetect.Kind.VIDEO -> "Open this video? (${l.site.label})"
                            LinkDetect.Kind.CHANNEL -> "Open this channel?"
                            LinkDetect.Kind.PLAYLIST -> "Open this playlist?"
                        })
                    })
                }
            }
            vm.didYouMean?.let { dm ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Did you mean ", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { done(); vm.search(dm) }) { Text(dm) }
                }
            }

            when {
                !vm.showingResults && vm.query.isNotBlank() && vm.suggestions.isNotEmpty() -> LazyColumn(state = historyState) {
                    items(vm.suggestions, key = { it.kind.name + ":" + it.text }) { s ->
                        SuggestionRow(s, onClick = { pickSuggestion(s) },
                            onRemove = if (s.kind == SearchSuggest.Kind.HISTORY && !kid) ({ removeOne(s.text) }) else null)
                    }
                }
                !vm.showingResults && vm.query.isBlank() && history.isNotEmpty() -> LazyColumn(state = historyState) {
                    item(key = "head") {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Recent searches", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = ::clearAll) { Text(if (kid) "Clear (grown-ups)" else "Clear all") }
                        }
                    }
                    items(history.take(30), key = { "h:" + it.query.lowercase() }) { h ->
                        val s = SearchSuggest.Suggestion(h.query, SearchSuggest.Kind.HISTORY, null)
                        if (kid) SuggestionRow(s, onClick = { pickSuggestion(s) }, onRemove = null)
                        else SwipeAway(onRemove = { removeOne(h.query) }) {
                            SuggestionRow(s, onClick = { pickSuggestion(s) }, onRemove = { removeOne(h.query) })
                        }
                    }
                    item(key = "featured") { FeaturedSources(kid, openVideo) }
                }
                vm.loading && vm.results.isEmpty() -> Loading()
                vm.showingResults && vm.somethingElse != null ->
                    SomethingElsePanel(vm.somethingElse!!, onIdea = { done(); vm.search(it) }, openVideo = openVideo)
                vm.error != null -> ErrorMessage(vm.error!!) { vm.search() }
                vm.showingResults && vm.results.isEmpty() -> EmptyMessage("No results")
                vm.showingResults -> LazyColumn(state = listState) {
                    item(key = "result-filters") {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Text(if (vm.loading) "${shown.size} results · checking other sources…" else "${shown.size} results loaded",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("All", "Videos", "Channels", "Playlists").forEach { label ->
                                    FilterChip(selected = kind == label, onClick = { kind = label },
                                        label = { Text(label) }, colors = activeChipColors())
                                }
                            }
                        }
                    }
                    val filtered = shown.filter { when (kind) {
                        "Videos" -> it is ResultItem.Video
                        "Channels" -> it is ResultItem.Channel
                        "Playlists" -> it is ResultItem.Playlist
                        else -> true
                    } }
                    if (filtered.isEmpty()) item(key = "no-type-results") {
                        Text("No matching results loaded yet.", modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(filtered, key = { resultKey(it) }) { item ->
                        when (item) {
                            is ResultItem.Video -> if (item.item.held) {
                                HeldVideoRow(item.item, onOpen = { Bip.askedParent(); openVideo(item.item.url) })
                            } else {
                                VideoRowWithMenu(
                                    item.item,
                                    onClick = { openVideo(item.item.url) },
                                    compact = true,
                                )
                            }
                            is ResultItem.Channel -> ChannelRow(item.item, onClick = { openChannel(item.item.url) })
                            is ResultItem.Playlist -> PlaylistRow(item.item, onClick = { openPlaylist(item.item.url) })
                        }
                    }
                    if (vm.hasMore && !vm.loadingMore && vm.pageError == null) item(key = "more-results") {
                        TextButton(onClick = { vm.loadMore() }, modifier = Modifier.fillMaxWidth()) { Text("Load more") }
                    }
                    if (vm.loadingMore) item {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    vm.pageError?.let { failure -> item {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text("Couldn't load more results", style = MaterialTheme.typography.titleMedium)
                            Text(failure, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { vm.loadMore(retry = true) }) { Text("Try again") }
                        }
                    } }
                }
                else -> LazyColumn(state = historyState, modifier = Modifier.fillMaxSize()) {
                    item {
                        Text(
                            if (me.isGuest) "Search YouTube, NASA, the Internet Archive, Wikimedia Commons, PeerTube and your podcasts. " +
                                "Guest searches are not saved."
                            else "Search YouTube, NASA, the Internet Archive, Wikimedia Commons, PeerTube and your podcasts",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    item { FeaturedSources(kid, openVideo) }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

private fun resultKey(item: ResultItem): String = when (item) {
    is ResultItem.Video -> "v:" + item.item.url
    is ResultItem.Channel -> "c:" + item.item.url
    is ResultItem.Playlist -> "p:" + item.item.url
}

/** "Removed" with Undo for a few seconds (instead of an "Are you sure?" dialog). */
private fun undoLater(scope: kotlinx.coroutines.CoroutineScope, host: SnackbarHostState, message: String, back: List<SearchEntry>) {
    scope.launch {
        host.currentSnackbarData?.dismiss()
        if (host.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed)
            SearchHistoryStore.restore(back)
    }
}

@Composable
private fun SwipeAway(onRemove: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd) {
                Icon(Icons.Default.Delete, "Remove", tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
        onDismiss = { onRemove() },
    ) { Box(Modifier.background(MaterialTheme.colorScheme.background)) { content() } }
}

@Composable
private fun SuggestionRow(s: SearchSuggest.Suggestion, onClick: () -> Unit, onRemove: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = when (s.kind) {
            SearchSuggest.Kind.HISTORY -> Icons.Default.History
            SearchSuggest.Kind.PLAYLIST -> Icons.AutoMirrored.Filled.PlaylistPlay
            SearchSuggest.Kind.CHANNEL -> Icons.Default.Person
            SearchSuggest.Kind.SOURCE -> Icons.Default.Public
        }
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(highlighted(s.text, s.match), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val hint = when (s.kind) {
                SearchSuggest.Kind.PLAYLIST -> "Your playlist"
                SearchSuggest.Kind.CHANNEL -> "Channel you follow"
                SearchSuggest.Kind.SOURCE -> "Search only here"
                SearchSuggest.Kind.HISTORY -> null
            }
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (onRemove != null) IconButton(onClick = onRemove) { Icon(Icons.Default.Close, "Remove from search history") }
        else Spacer(Modifier.width(12.dp))
    }
}

@Composable
fun SmallSpinner() {
    CircularProgressIndicator(Modifier.padding(16.dp))
}
