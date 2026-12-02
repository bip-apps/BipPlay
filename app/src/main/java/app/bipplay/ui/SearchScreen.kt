package app.bipplay.ui

import app.bipplay.data.Profiles
import app.bipplay.data.Settings
import androidx.compose.runtime.collectAsState
import app.bipplay.data.isShort
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.bipplay.data.ResultItem
import app.bipplay.data.YouTube
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page

class SearchViewModel : ViewModel() {
    var query by mutableStateOf("")
    var suggestions by mutableStateOf<List<String>>(emptyList())
    var results by mutableStateOf<List<ResultItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var showingResults by mutableStateOf(false)
    /** Which sources to search: All · YouTube · NASA · Archive · Commons · PeerTube · Podcasts. */
    var filter by mutableStateOf(app.bipplay.sources.SearchFilter.ALL)
    /** A kid's harmful search, or nothing safe found: ideas instead of an error. */
    var somethingElse by mutableStateOf<app.bipplay.data.UnifiedSearch.SomethingElse?>(null)
    private var searchedQuery = ""
    private var nextPage: Page? = null
    private var loadingMore = false
    private var suggestJob: Job? = null

    fun onQueryChange(value: String) {
        query = value
        showingResults = false
        if (value.isNotBlank()) Bip.typing()
        suggestJob?.cancel()
        if (value.isBlank()) {
            suggestions = emptyList()
            return
        }
        suggestJob = viewModelScope.launch {
            delay(250)
            suggestions = YouTube.suggestions(value)
        }
    }

    fun search(q: String = query) {
        if (q.isBlank()) return
        query = q
        searchedQuery = q
        suggestJob?.cancel()
        suggestions = emptyList()
        showingResults = true
        loading = true
        error = null
        somethingElse = null
        Bip.searching()
        val f = filter
        viewModelScope.launch {
            runCatching { app.bipplay.data.UnifiedSearch.search(q, f) }
                .onSuccess {
                    results = it.items
                    nextPage = it.nextPage
                    somethingElse = it.somethingElse
                    // A kid's search for something not for kids: Bip shakes his head, gently, with ideas.
                    if (it.somethingElse != null && Profiles.isKid) Bip.refused()
                    else Bip.found(q, it.items.size, it.items.count { r -> r is ResultItem.Video && r.item.held })
                }
                .onFailure {
                    error = it.friendly()
                    // A kid's search for something not for kids: Bip shakes his head and says so.
                    if (Profiles.isKid && (it is app.bipplay.data.KidsGuard.NotForKids ||
                            (it is app.bipplay.data.ServerClient.ServerException && !it.askParent &&
                                it.message.orEmpty().contains("something else")))) Bip.refused()
                    else Bip.react(Bip.Move.IDLE)
                }
            loading = false
        }
    }

    fun pick(f: app.bipplay.sources.SearchFilter) {
        if (f == filter) return
        filter = f
        if (showingResults && searchedQuery.isNotBlank()) search(searchedQuery)
    }

    fun loadMore() {
        val page = nextPage ?: return
        if (!filter.includesYouTube) return
        if (loadingMore) return
        loadingMore = true
        viewModelScope.launch {
            runCatching { YouTube.searchMore(searchedQuery, page) }
                .onSuccess {
                    results = results + it.items
                    nextPage = it.nextPage
                }
            loadingMore = false
        }
    }
}

@Composable
fun SearchScreen(
    openVideo: (String) -> Unit,
    openChannel: (String) -> Unit,
    openPlaylist: (String) -> Unit,
    // One search screen per profile: a switch never shows the last person's query or results.
    vm: SearchViewModel = viewModel(key = "search:" + Profiles.current.collectAsState().value.id),
) {
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    // Bip has an idea for a kid who hasn't typed anything yet (tap his bubble to search it).
    LaunchedEffect(Unit) {
        delay(3_500)
        if (vm.query.isBlank() && !vm.showingResults) Bip.suggest { q -> focus.clearFocus(); vm.search(q) }
    }

    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 5
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { nearEnd }.collect { if (it && vm.showingResults) vm.loadMore() }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = vm.query,
            onValueChange = vm::onQueryChange,
            placeholder = { Text("Search videos and podcasts") },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (vm.query.isNotEmpty()) {
                    IconButton(onClick = { vm.onQueryChange("") }) { Icon(Icons.Default.Clear, "Clear") }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focus.clearFocus()
                vm.search()
            }),
            modifier = Modifier
                .fillMaxWidth()
                // Room for Bip, who watches the search from the top corner.
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = if (Bip.enabled) 84.dp else 12.dp),
        )

        SourceFilterRow(vm.filter, vm::pick)

        when {
            !vm.showingResults && vm.suggestions.isNotEmpty() -> LazyColumn {
                items(vm.suggestions) { s ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                focus.clearFocus()
                                vm.search(s)
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(16.dp))
                        Text(s)
                    }
                }
            }
            vm.loading -> Loading()
            vm.showingResults && vm.somethingElse != null ->
                SomethingElsePanel(vm.somethingElse!!, onIdea = { focus.clearFocus(); vm.search(it) }, openVideo = openVideo)
            vm.error != null -> ErrorMessage(vm.error!!) { vm.search() }
            vm.showingResults && vm.results.isEmpty() -> EmptyMessage("No results")
            vm.showingResults -> LazyColumn(state = listState) {
                items(vm.results.filter { !(Settings.hideShorts && it is ResultItem.Video && it.item.isShort) }) { item ->
                    when (item) {
                        is ResultItem.Video -> if (item.item.held) {
                            HeldVideoRow(item.item, onOpen = { Bip.askedParent(); openVideo(item.item.url) })
                        } else {
                            VideoRowWithMenu(
                                item.item,
                                onClick = { openVideo(item.item.url) },
                            )
                        }
                        is ResultItem.Channel -> ChannelRow(item.item, onClick = { openChannel(item.item.url) })
                        is ResultItem.Playlist -> PlaylistRow(item.item, onClick = { openPlaylist(item.item.url) })
                    }
                }
            }
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Text(
                    "Search YouTube, NASA, the Internet Archive, Wikimedia Commons, PeerTube and your podcasts",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
                FeaturedSources(Profiles.isKid, openVideo)
            }
        }
    }
}

@Composable
fun SmallSpinner() {
    CircularProgressIndicator(Modifier.padding(16.dp))
}
