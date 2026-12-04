package app.bipplay.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.bipplay.data.NavMemory
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * A list that opens where it was left, also after BipPlay was closed or restarted ([NavMemory]; not
 * after a crash loop). Inside one run the usual saved state wins (Android's own restore).
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun rememberRememberedListState(key: String): LazyListState {
    val (index, offset) = NavMemory.scroll(key)
    val state = rememberLazyListState(index, offset)
    LaunchedEffect(state, key) {
        androidx.compose.runtime.snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .distinctUntilChanged().debounce(600)
            .collect { (i, o) -> NavMemory.saveScroll(key, i, o) }
    }
    return state
}
