package app.bipplay.download

import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.bipplay.App
import app.bipplay.core.R
import app.bipplay.data.Http
import app.bipplay.data.AStream
import app.bipplay.data.Engine
import app.bipplay.data.Purpose
import app.bipplay.data.Resolved
import app.bipplay.data.Resolver
import app.bipplay.player.StreamPicker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/** Foreground service that downloads queued items one after another. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification("Preparing download…", null),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (worker?.isActive != true) {
            worker = scope.launch { processQueue() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun processQueue() {
        while (true) {
            val task = DownloadManager.nextQueued() ?: break
            try {
                run(task)
            } catch (e: Exception) {
                Log.e(TAG, "Download failed", e)
                DownloadManager.update(task.id) {
                    it.copy(state = DownloadState.FAILED, error = e.message ?: e.javaClass.simpleName)
                }
            }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Tries up to three engines: if one engine's links fail to download, the next one takes over. */
    private suspend fun run(task: DownloadTask) {
        DownloadManager.update(task.id) { it.copy(state = DownloadState.DOWNLOADING) }
        val exclude = mutableSetOf<Engine>()
        repeat(3) { attempt ->
            // Keeping a video: the router asks the home server first while it's reachable and healthy.
            val r = Resolver.resolve(task.url, force = attempt > 0, exclude = exclude, purpose = Purpose.DOWNLOAD)
            try {
                if (r.origin != null) sourceDownload(task, r) else runWith(task, r)
                return
            } catch (e: IOException) {
                if (attempt == 2 || r.origin != null && attempt == 1) throw e
                if (r.origin != null) return@repeat // a legal source: try its file once more (no engines involved)
                Log.w(TAG, "Download via ${r.engine.label} failed, trying another engine", e)
                Resolver.reportPlaybackFailure(r.engine, e.message)
                exclude += r.engine
            }
        }
    }

    private suspend fun runWith(task: DownloadTask, r: Resolved) {
        val safeName = task.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
        val work = File(filesDir, "partial").apply { mkdirs() }

        val (outFile, displayName, mime) = when (task.kind) {
            DownloadKind.AUDIO -> {
                val audio = StreamPicker.bestAudio(r) ?: throw IOException("No audio stream")
                val raw = File(work, "${task.id}_audio")
                fetch(audio, raw, task) { p -> p }
                if (audio.isM4a) {
                    DownloadManager.update(task.id) { it.copy(state = DownloadState.MERGING) }
                    val out = File(work, "${task.id}.m4a")
                    // Re-pack YouTube's fragmented MP4 into a regular .m4a every player understands.
                    if (runCatching { mux(listOf(raw), out) }.isSuccess) {
                        raw.delete()
                        Triple(out, "$safeName.m4a", "audio/mp4")
                    } else {
                        Triple(raw, "$safeName.m4a", "audio/mp4")
                    }
                } else {
                    Triple(raw, "$safeName.webm", "audio/webm")
                }
            }
            DownloadKind.VIDEO -> {
                val video = (task.height?.let { StreamPicker.mp4VideoOption(r, it) }
                    ?: StreamPicker.mp4VideoOptions(r).firstOrNull())
                    ?: throw IOException("No MP4 video stream available for this video")
                val audio = StreamPicker.bestAudio(r, requireM4a = true)
                    ?: throw IOException("No M4A audio stream available")
                val vFile = File(work, "${task.id}_video")
                val aFile = File(work, "${task.id}_audio")
                // Video is usually ~90% of the bytes; weight progress accordingly.
                fetch(video, vFile, task) { p -> p * 0.9f }
                fetch(audio, aFile, task) { p -> 0.9f + p * 0.1f }
                DownloadManager.update(task.id) { it.copy(state = DownloadState.MERGING) }
                notify(task.title, "Merging audio and video…", null)
                val out = File(work, "${task.id}.mp4")
                mux(listOf(vFile, aFile), out)
                vFile.delete()
                aFile.delete()
                Triple(out, "$safeName (${video.height}p).mp4", "video/mp4")
            }
        }

        val uri = saveToDownloads(outFile, displayName, mime)
        outFile.delete()
        work.listFiles()?.filter { it.name.startsWith("${task.id}_") }?.forEach { it.delete() }
        DownloadManager.update(task.id) {
            it.copy(state = DownloadState.DONE, progress = 1f, resultUri = uri.toString(), mime = mime)
        }
        notifyDone(task, displayName)
    }

    /**
     * A legal source's own file (NASA, Blender, Internet Archive, Commons, PeerTube, podcasts), kept
     * as published, only when the source allows it, with its credits and licence in a small text
     * file next to it (docs/SOURCES.md).
     */
    private suspend fun sourceDownload(task: DownloadTask, r: Resolved) {
        val origin = r.origin ?: return
        if (!origin.downloadAllowed) throw IOException("This source doesn't allow downloads of this item")
        val stream = when (task.kind) {
            DownloadKind.AUDIO -> r.streams.filter { it.kind == app.bipplay.data.StreamKind.AUDIO }.maxByOrNull { it.bitrate }
                ?: throw IOException("No audio file for this item")
            DownloadKind.VIDEO -> task.height?.let { h -> r.streams.firstOrNull { it.kind != app.bipplay.data.StreamKind.AUDIO && it.height == h } }
                ?: StreamPicker.bestMuxed(r, task.height ?: 1080)
                ?: r.streams.firstOrNull()
                ?: throw IOException("No file for this item")
        }
        val safeName = task.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
        val work = File(filesDir, "partial").apply { mkdirs() }
        val raw = File(work, "${task.id}_source")
        fetch(stream, raw, task) { it }
        val ext = stream.container.ifBlank { "bin" }
        val mime = stream.mimeType.ifBlank { if (stream.kind == app.bipplay.data.StreamKind.AUDIO) "audio/mpeg" else "video/mp4" }
        val name = "$safeName.$ext"
        val uri = saveToDownloads(raw, name, mime)
        raw.delete()
        // Stored with its licence and attribution (as the licence asks).
        val credits = File(work, "${task.id}_credits.txt")
        credits.writeText(listOfNotNull(
            r.title, "", origin.attribution, "Licence: ${origin.licence.name}", origin.licence.url?.let { "Licence text: $it" },
            "Source: ${origin.source.label}", "Page: ${origin.pageUrl}", origin.note, "",
            "Saved with BipPlay on ${java.time.LocalDate.now()}.",
        ).joinToString("\n"))
        runCatching { saveToDownloads(credits, "$safeName - credits.txt", "text/plain") }
        credits.delete()
        work.listFiles()?.filter { it.name.startsWith("${task.id}_") }?.forEach { it.delete() }
        DownloadManager.update(task.id) {
            it.copy(state = DownloadState.DONE, progress = 1f, resultUri = uri.toString(), mime = mime, credit = origin.attribution)
        }
        notifyDone(task, name)
    }

    /**
     * Downloads one stream in chunks (YouTube throttles single huge requests).
     * Resumes from whatever is already in [file]; each chunk is retried with back-off.
     */
    private suspend fun fetch(
        stream: AStream,
        file: File,
        task: DownloadTask,
        mapProgress: (Float) -> Float,
    ) {
        val url = stream.url
        stream.registerHints()
        val total = stream.contentLength.takeIf { it > 0 } ?: Http.knownLength(url)
        // Remember which stream a partial file belongs to; a different stream can't be resumed.
        val identity = listOf("itag", "clen").joinToString("|") { p ->
            Regex("[?&]$p=([^&]+)").find(url)?.groupValues?.get(1) ?: "?"
        }
        val idFile = File(file.path + ".id")
        if (file.exists() && (!idFile.exists() || idFile.readText() != identity)) file.delete()
        idFile.writeText(identity)
        var position = if (file.exists()) file.length() else 0L
        if (total in 1..position) return // already complete
        var requestNumber = 0
        var lastNotify = 0L

        FileOutputStream(file, /* append = */ true).buffered().use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                if (total > 0 && position >= total) break
                val length = if (total > 0) minOf(CHUNK, total - position) else CHUNK

                var bytes: ByteArray? = null
                var attempt = 0
                while (bytes == null) {
                    try {
                        Http.openStream(url, position, length, requestNumber++).use { resp ->
                            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                            bytes = resp.body.bytes()
                        }
                    } catch (e: IOException) {
                        if (++attempt >= 6) throw e
                        notify(task.title, "Network problem, retrying…", null)
                        delay(2_000L * attempt)
                    }
                }
                val chunk = bytes!!
                out.write(chunk)
                out.flush()
                position += chunk.size

                if (total > 0) {
                    val p = mapProgress(position.toFloat() / total)
                    DownloadManager.update(task.id) { it.copy(progress = p) }
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 750) {
                        lastNotify = now
                        notify(task.title, "Downloading…", (p * 100).toInt())
                    }
                }
                if (chunk.isEmpty() || (total <= 0 && chunk.size < length)) break
            }
        }
    }

    /** Merges (or re-packs) MP4 tracks into one regular MP4 file, interleaved by timestamp. */
    private fun mux(inputs: List<File>, out: File) {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val extractors = mutableListOf<MediaExtractor>()
        try {
            val tracks = inputs.map { file ->
                val ex = MediaExtractor().also { extractors += it }
                ex.setDataSource(file.path)
                val index = (0 until ex.trackCount).first {
                    val m = ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) ?: ""
                    m.startsWith("video/") || m.startsWith("audio/")
                }
                ex.selectTrack(index)
                ex to muxer.addTrack(ex.getTrackFormat(index))
            }
            muxer.start()

            val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            val finished = BooleanArray(tracks.size)
            while (!finished.all { it }) {
                // Always write the track that is furthest behind in time.
                val i = tracks.indices.filter { !finished[it] }
                    .minBy { tracks[it].first.sampleTime }
                val (ex, muxTrack) = tracks[i]
                val size = ex.readSampleData(buffer, 0)
                if (size < 0) {
                    finished[i] = true
                    continue
                }
                bufferInfo.offset = 0
                bufferInfo.size = size
                bufferInfo.presentationTimeUs = ex.sampleTime
                bufferInfo.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(muxTrack, buffer, bufferInfo)
                ex.advance()
            }
            muxer.stop()
        } finally {
            extractors.forEach { it.release() }
            runCatching { muxer.release() }
        }
    }

    private fun saveToDownloads(file: File, name: String, mime: String): Uri {
        if (android.os.Build.VERSION.SDK_INT < 29) return saveToDownloadsLegacy(file, name, mime)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/BipPlay")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create file in Downloads")
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: throw IOException("Could not write file in Downloads")
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    /** Android 9: write Download/BipPlay directly (needs storage permission) and index it. */
    @Suppress("DEPRECATION")
    private fun saveToDownloadsLegacy(file: File, name: String, mime: String): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "BipPlay")
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Allow storage access to save downloads")
        var target = File(dir, name)
        var n = 1
        while (target.exists()) target = File(dir, name.substringBeforeLast('.') + " ($n)." + name.substringAfterLast('.', "mp4")).also { n++ }
        try {
            file.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        } catch (e: SecurityException) {
            throw IOException("Allow storage access to save downloads")
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DATA, target.absolutePath)
            put(MediaStore.MediaColumns.DISPLAY_NAME, target.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
        }
        return contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: throw IOException("Could not register the file in Downloads")
    }

    private fun notification(text: String, progress: Int?, title: String = "BipPlay") =
        NotificationCompat.Builder(this, App.DOWNLOAD_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (progress != null) setProgress(100, progress, false)
                else setProgress(0, 0, true)
            }
            .build()

    private fun notify(title: String, text: String, progress: Int?) {
        runCatching {
            NotificationManagerCompat.from(this)
                .notify(NOTIFICATION_ID, notification(text, progress, title))
        }
    }

    private fun notifyDone(task: DownloadTask, name: String) {
        runCatching {
            val n = NotificationCompat.Builder(this, App.DOWNLOAD_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Download finished")
                .setContentText(name)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(this).notify(task.id.toInt(), n)
        }
    }

    companion object {
        private const val TAG = "DownloadService"
        private const val NOTIFICATION_ID = 42
        private const val CHUNK = 2L * 1024 * 1024
    }
}
