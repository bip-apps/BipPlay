package app.bipplay.data

import androidx.core.text.HtmlCompat
import app.bipplay.data.YouTube.best
import app.bipplay.data.YouTube.toVideo
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException

/** Engine 1: NewPipeExtractor (maintained by the NewPipe team). */
object NewPipeEngine {
    /** Resolves a video with NewPipeExtractor. Blocking. */
    fun resolve(url: String): Resolved {
        val info = withRetry { StreamInfo.getInfo(ServiceList.YouTube, url) }
        return info.toResolved(url)
    }

    private fun <T> withRetry(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        Thread.sleep(1500)
        block()
    }

    private fun StreamInfo.toResolved(requestedUrl: String): Resolved {
        val streams = buildList {
            audioStreams.forEach { s ->
                add(
                    AStream(
                        url = s.content,
                        kind = StreamKind.AUDIO,
                        codec = s.codec ?: "",
                        container = s.format?.suffix ?: "",
                        bitrate = maxOf(s.averageBitrate, s.bitrate),
                        contentLength = s.itagItem?.contentLength ?: -1,
                        isOriginalAudio = s.audioTrackType == null || s.audioTrackType == AudioTrackType.ORIGINAL,
                        engine = Engine.NEWPIPE,
                        newPipe = s,
                        initRange = if (s.initStart >= 0 && s.initEnd > s.initStart) s.initStart.toLong()..s.initEnd.toLong() else null,
                        indexRange = if (s.indexStart >= 0 && s.indexEnd > s.indexStart) s.indexStart.toLong()..s.indexEnd.toLong() else null,
                        mimeType = s.format?.mimeType ?: "",
                    ),
                )
            }
            videoOnlyStreams.forEach { s ->
                add(
                    AStream(
                        url = s.content,
                        kind = StreamKind.VIDEO,
                        height = s.height,
                        fps = s.fps,
                        codec = s.codec ?: "",
                        container = s.format?.suffix ?: "",
                        bitrate = s.bitrate,
                        contentLength = s.itagItem?.contentLength ?: -1,
                        engine = Engine.NEWPIPE,
                        newPipe = s,
                        initRange = if (s.initStart >= 0 && s.initEnd > s.initStart) s.initStart.toLong()..s.initEnd.toLong() else null,
                        indexRange = if (s.indexStart >= 0 && s.indexEnd > s.indexStart) s.indexStart.toLong()..s.indexEnd.toLong() else null,
                        mimeType = s.format?.mimeType ?: "",
                        width = s.width,
                    ),
                )
            }
            videoStreams.forEach { s ->
                add(
                    AStream(
                        url = s.content,
                        kind = StreamKind.MUXED,
                        height = s.height,
                        fps = s.fps,
                        codec = s.codec ?: "",
                        container = s.format?.suffix ?: "",
                        engine = Engine.NEWPIPE,
                        newPipe = s,
                    ),
                )
            }
        }.filter { it.url.isNotEmpty() }

        val live = streamType == StreamType.LIVE_STREAM || streamType == StreamType.AUDIO_LIVE_STREAM
        return Resolved(
            url = requestedUrl,
            title = name,
            uploader = uploaderName ?: "",
            uploaderUrl = uploaderUrl,
            uploaderAvatar = uploaderAvatars.best(),
            uploaderSubscribers = uploaderSubscriberCount,
            thumbnail = thumbnails.best(),
            durationSec = duration,
            views = viewCount,
            likes = likeCount,
            uploadDate = textualUploadDate,
            description = description?.toPlainText() ?: "",
            isLive = live,
            hlsUrl = hlsUrl?.ifEmpty { null },
            dashUrl = dashMpdUrl?.ifEmpty { null },
            streams = if (live) emptyList() else streams,
            related = relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideo() },
            engine = Engine.NEWPIPE,
            ageLimit = ageLimit,
        )
    }

    private fun Description.toPlainText(): String = when (type) {
        Description.Type.HTML ->
            HtmlCompat.fromHtml(content, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
        else -> content
    }
}
