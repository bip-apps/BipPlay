package app.bipplay.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * "Take it with you": while the phone charges on Wi-Fi, it copies some of the videos the home
 * server downloaded overnight (instant play) onto the phone. They then play with no connection
 * at all (car, plane). Copies live in the app's own folder (removed with the app), within the
 * size limit chosen in Settings. Finished videos and videos the server no longer keeps go first.
 */
object OfflineCopies {
    data class Copy(
        val id: String, val url: String, val title: String, val uploader: String, val uploaderUrl: String?,
        val thumbnail: String?, val durationSec: Long, val files: List<JSONObject>, val bytes: Long, val savedAt: Long,
    )

    data class Status(val count: Int, val bytes: Long, val running: Boolean, val message: String?)

    private lateinit var dir: File
    private val lock = Any()
    @Volatile private var copies: Map<String, Copy> = emptyMap()

    /** Set by the phone app: TVs don't keep copies. */
    @Volatile var supported = false

    private val _status = MutableStateFlow(Status(0, 0, false, null))
    val status: StateFlow<Status> = _status

    fun init(context: Context) {
        dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "offline").apply { mkdirs() }
        load()
    }

    private val indexFile get() = File(dir, "index.json")

    private fun load() = synchronized(lock) {
        copies = runCatching {
            val arr = JSONArray(indexFile.readText())
            (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
                val files = o.getJSONArray("files").let { f -> (0 until f.length()).map { f.getJSONObject(it) } }
                val c = Copy(o.getString("id"), o.getString("url"), o.optString("title"), o.optString("uploader"),
                    o.optString("uploaderUrl").ifBlank { null }, o.optString("thumbnail").ifBlank { null },
                    o.optLong("durationSec"), files, o.optLong("bytes"), o.optLong("savedAt"))
                c.takeIf { files.all { f -> File(File(dir, c.id), f.getString("name")).isFile } }
            }.associateBy { it.id }
        }.getOrDefault(emptyMap())
        publish(false, _status.value.message)
    }

    private fun save() = synchronized(lock) {
        val arr = JSONArray()
        copies.values.forEach { c ->
            arr.put(JSONObject().put("id", c.id).put("url", c.url).put("title", c.title).put("uploader", c.uploader)
                .put("uploaderUrl", c.uploaderUrl ?: "").put("thumbnail", c.thumbnail ?: "")
                .put("durationSec", c.durationSec).put("files", JSONArray(c.files)).put("bytes", c.bytes)
                .put("savedAt", c.savedAt))
        }
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(indexFile)
    }

    private fun publish(running: Boolean, message: String?) {
        val all = copies.values
        _status.value = Status(all.size, all.sumOf { it.bytes }, running, message)
    }

    fun isOnPhone(url: String): Boolean = HomeCache.videoId(url)?.let { it in copies } == true

    /** A playable result from the copy on this phone, or null. */
    fun resolved(url: String): Resolved? {
        val id = HomeCache.videoId(url) ?: return null
        val c = copies[id] ?: return null
        val folder = File(dir, id)
        val streams = c.files.mapNotNull { f ->
            val file = File(folder, f.getString("name"))
            if (!file.isFile) return null // incomplete: use the network instead
            AStream(
                url = file.toURI().toString(),
                kind = when (f.optString("kind")) { "audio" -> StreamKind.AUDIO; "video" -> StreamKind.VIDEO; else -> StreamKind.MUXED },
                height = f.optInt("height"), fps = f.optInt("fps"), codec = f.optString("codec"),
                container = f.optString("container"), bitrate = f.optInt("bitrate"), contentLength = file.length(),
                engine = Engine.SERVER,
            )
        }
        return Resolved(
            url = url, title = c.title, uploader = c.uploader, uploaderUrl = c.uploaderUrl, uploaderAvatar = null,
            uploaderSubscribers = -1, thumbnail = c.thumbnail, durationSec = c.durationSec, views = -1, likes = -1,
            uploadDate = null, description = "Saved on this phone (Take it with you).", isLive = false,
            hlsUrl = null, dashUrl = null, streams = streams, related = emptyList(), engine = Engine.SERVER,
        )
    }

    private fun remove(id: String) = synchronized(lock) {
        File(dir, id).deleteRecursively()
        copies = copies - id
    }

    /**
     * Brings the phone's copies in line with the home cache (blocking; run on a background thread,
     * only on Wi-Fi). Returns a short summary.
     */
    fun sync(): String {
        if (!supported || !Settings.serverConfigured || !Settings.takeItWithYou) return "Off"
        publish(true, "Checking the home server…")
        try {
            val status = ServerClient.prefetchStatus()
            val videos = status.optJSONArray("videos") ?: JSONArray()
            val wanted = (0 until videos.length()).map { videos.getJSONObject(it) }
            val wantedIds = wanted.map { it.optString("id") }.toSet()
            val finished = HistoryStore.history.value
                .filter { it.durationMs > 0 && it.positionMs >= it.durationMs * 0.9 }
                .mapNotNull { HomeCache.videoId(it.url) }.toSet()
            // 1. Finished, or no longer kept at home: remove.
            copies.keys.filter { it in finished || it !in wantedIds }.forEach(::remove)
            save()
            // 2. Copy new ones, most recent first, within the size limit.
            val budget = Settings.takeItWithYouGb * 1024L * 1024 * 1024
            var added = 0
            for (v in wanted) {
                val id = v.optString("id")
                if (id in copies || id in finished) continue
                val size = v.optLong("bytes")
                if (copies.values.sumOf { it.bytes } + size > budget) break
                publish(true, "Copying “${v.optString("title").take(40)}”…")
                if (copyOne(v)) added++
            }
            val msg = if (added > 0) "Copied $added new video${if (added == 1) "" else "s"}" else "Up to date"
            publish(false, msg)
            return msg
        } catch (e: Exception) {
            publish(false, "Couldn't copy: ${e.message}")
            return "Failed: ${e.message}"
        }
    }

    private fun copyOne(v: JSONObject): Boolean {
        val id = v.optString("id")
        val url = v.optString("url").ifBlank { "https://www.youtube.com/watch?v=$id" }
        val r = ServerClient.extract(url)
        // Only home copies (links to the server); never download from YouTube here.
        if (r.streams.isEmpty() || !r.streams.all { ServerClient.isServerUrl(it.url) }) return false
        val tmp = File(dir, ".tmp-$id").apply { deleteRecursively(); mkdirs() }
        val files = JSONArray()
        var bytes = 0L
        try {
            for (s in r.streams) {
                val name = when (s.kind) { StreamKind.AUDIO -> "audio.m4a"; StreamKind.VIDEO -> "video.mp4"; else -> "muxed.mp4" }
                val out = File(tmp, name)
                Http.openStream(s.url, 0, -1).use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    resp.body.byteStream().use { input -> out.outputStream().use { input.copyTo(it, 256 * 1024) } }
                }
                if (s.contentLength > 0 && out.length() != s.contentLength) throw IOException("incomplete file")
                bytes += out.length()
                files.put(JSONObject().put("name", name).put("kind", s.kind.name.lowercase()).put("height", s.height)
                    .put("fps", s.fps).put("codec", s.codec).put("container", s.container).put("bitrate", s.bitrate))
            }
            val dest = File(dir, id)
            dest.deleteRecursively()
            if (!tmp.renameTo(dest)) throw IOException("could not save")
            synchronized(lock) {
                copies = copies + (id to Copy(id, url, r.title, r.uploader, r.uploaderUrl, r.thumbnail, r.durationSec,
                    (0 until files.length()).map { files.getJSONObject(it) }, bytes, System.currentTimeMillis()))
            }
            save()
            return true
        } catch (e: Exception) {
            tmp.deleteRecursively()
            throw e
        }
    }

    /** Deletes every copy on this phone. */
    fun clear() {
        synchronized(lock) {
            copies.keys.toList().forEach(::remove)
            save()
        }
        publish(false, "Removed from this phone")
    }
}
