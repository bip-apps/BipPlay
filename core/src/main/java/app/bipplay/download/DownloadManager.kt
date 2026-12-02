package app.bipplay.download

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

enum class DownloadKind { AUDIO, VIDEO }
enum class DownloadState { QUEUED, DOWNLOADING, MERGING, DONE, FAILED }

data class DownloadTask(
    val id: Long,
    val url: String,
    val title: String,
    val kind: DownloadKind,
    val height: Int?,
    val state: DownloadState = DownloadState.QUEUED,
    val progress: Float = 0f,
    val error: String? = null,
    val resultUri: String? = null,
    val mime: String? = null,
    /** A legal source's attribution line (kept with the file, see docs/SOURCES.md). */
    val credit: String? = null,
)

/** Keeps the list of downloads; [DownloadService] does the actual work. */
object DownloadManager {
    private const val KEY = "finished"
    private lateinit var prefs: SharedPreferences
    private lateinit var partialDir: java.io.File

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks

    fun init(context: Context) {
        prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        partialDir = java.io.File(context.filesDir, "partial")
        // Anything that was in progress when the app was killed can be resumed with Retry.
        _tasks.value = load().map {
            if (it.state == DownloadState.DONE || it.state == DownloadState.FAILED) it
            else it.copy(state = DownloadState.FAILED, error = "Interrupted — tap Retry to resume")
        }
    }

    /** Re-queues a failed download; already-downloaded bytes are kept and resumed. */
    fun retry(context: Context, id: Long) {
        update(id) { it.copy(state = DownloadState.QUEUED, error = null) }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun enqueue(context: Context, url: String, title: String, kind: DownloadKind, height: Int?) {
        val task = DownloadTask(System.currentTimeMillis(), url, title, kind, height)
        _tasks.update { listOf(task) + it }
        save()
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun nextQueued(): DownloadTask? = _tasks.value.lastOrNull { it.state == DownloadState.QUEUED }

    fun update(id: Long, change: (DownloadTask) -> DownloadTask) {
        val before = _tasks.value.firstOrNull { it.id == id }
        _tasks.update { list -> list.map { if (it.id == id) change(it) else it } }
        val after = _tasks.value.firstOrNull { it.id == id }
        // Progress ticks aren't persisted; state changes are.
        if (before?.state != after?.state) save()
    }

    fun remove(id: Long) {
        _tasks.update { list -> list.filterNot { it.id == id } }
        save()
        // Drop any half-downloaded files for this task.
        partialDir.listFiles()?.filter { it.name.startsWith("${id}") }?.forEach { it.delete() }
    }

    @Synchronized
    private fun save() {
        val arr = JSONArray()
        _tasks.value.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id).put("url", it.url).put("title", it.title)
                    .put("kind", it.kind.name).put("height", it.height ?: 0)
                    .put("state", it.state.name).put("error", it.error ?: "")
                    .put("uri", it.resultUri ?: "").put("mime", it.mime ?: "").put("credit", it.credit ?: ""),
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private fun load(): List<DownloadTask> = runCatching {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            DownloadTask(
                id = o.getLong("id"),
                url = o.getString("url"),
                title = o.getString("title"),
                kind = DownloadKind.valueOf(o.getString("kind")),
                height = o.optInt("height").takeIf { it > 0 },
                state = runCatching { DownloadState.valueOf(o.optString("state")) }.getOrDefault(DownloadState.DONE),
                progress = 0f,
                error = o.optString("error").ifBlank { null },
                resultUri = o.optString("uri").ifBlank { null },
                mime = o.optString("mime").ifBlank { null },
                credit = o.optString("credit").ifBlank { null },
            )
        }
    }.getOrDefault(emptyList())
}
