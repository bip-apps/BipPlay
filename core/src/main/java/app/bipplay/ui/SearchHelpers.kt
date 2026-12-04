package app.bipplay.ui

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import app.bipplay.data.HistoryStore
import app.bipplay.data.MyPlaylistStore
import app.bipplay.data.SearchHistoryStore
import app.bipplay.data.SearchSuggest
import app.bipplay.data.SubscriptionStore
import app.bipplay.sources.SearchFilter

/** Suggestions while typing, phone and TV: this device's own lists only, nothing sent anywhere. */
object LocalSearch {
    /** The sources' names (a tap picks that source's filter). */
    private fun sources(): List<SearchSuggest.Named> = SearchFilter.entries
        .filter { it != SearchFilter.ALL }
        .flatMap { f -> listOfNotNull(SearchSuggest.Named(f.label, f.name), f.source?.label?.takeIf { it != f.label }?.let { SearchSuggest.Named(it, f.name) }) }

    fun suggest(typed: String, limit: Int = 8, withNames: Boolean = true): List<SearchSuggest.Suggestion> = SearchSuggest.suggest(
        typed,
        history = SearchHistoryStore.entries.value.map { it.query },
        playlists = if (withNames) MyPlaylistStore.playlists.value.map { SearchSuggest.Named(it.title, it.id) } else emptyList(),
        channels = if (withNames) SubscriptionStore.subscriptions.value.map { SearchSuggest.Named(it.name, it.url) } else emptyList(),
        sources = if (withNames) sources() else emptyList(),
        limit = limit,
    )

    /** "Did you mean" from what this device already knows (searches, watched titles, playlists, channels). */
    fun didYouMean(query: String): String? = SearchSuggest.didYouMean(
        query,
        SearchHistoryStore.entries.value.map { it.query } +
            HistoryStore.history.value.take(300).map { it.title } +
            MyPlaylistStore.playlists.value.flatMap { p -> listOf(p.title) + p.items.map { it.title } } +
            SubscriptionStore.subscriptions.value.map { it.name },
    )?.takeIf { !it.equals(query.trim(), ignoreCase = true) }

    /** Speech to text, offline when the phone can (nothing recorded by BipPlay itself). */
    fun voiceIntent(prompt: String = "Say what to search"): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)

    /** Is there a speech recogniser to send [voiceIntent] to? (The 🎤 button is hidden otherwise.) */
    fun voiceAvailable(context: Context): Boolean = runCatching {
        voiceIntent().resolveActivity(context.packageManager) != null
    }.getOrDefault(false)

    fun voiceResult(data: Intent?): String? =
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

/** [text] with the typed part ([match]) in bold, in the accent colour. */
@Composable
fun highlighted(text: String, match: IntRange?): AnnotatedString {
    val accent = MaterialTheme.colorScheme.primary
    return buildAnnotatedString {
        if (match == null || match.first < 0 || match.last >= text.length) { append(text); return@buildAnnotatedString }
        append(text.substring(0, match.first))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = accent)) { append(text.substring(match.first, match.last + 1)) }
        append(text.substring(match.last + 1))
    }
}
