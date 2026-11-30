package app.bipplay.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import app.bipplay.data.AStream
import app.bipplay.data.Resolved
import app.bipplay.data.StreamKind

/**
 * Adaptive DASH MPD assembled from range-indexed YouTube representations.
 * No manifest is produced unless compatible audio and video tracks are available.
 * Existing stream selection remains the fallback in YtMediaSourceFactory.
 */
object DashManifestBuilder {
    private enum class Family(val mime: String, val decoder: String) {
        AVC("video/mp4", "video/avc"),
        VP9("video/webm", "video/x-vnd.on2.vp9"),
        AV1("video/mp4", "video/av01")
    }

    private fun family(stream: AStream): Family? = when {
        stream.codec.startsWith("avc", true) -> Family.AVC
        stream.codec.startsWith("vp9", true) || stream.codec.startsWith("vp09", true) -> Family.VP9
        stream.codec.startsWith("av01", true) -> Family.AV1
        else -> null
    }

    private val hardwareCodecs: Set<String> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && hardware(it) }
            .flatMap { it.supportedTypes.asList() }
            .map { it.lowercase() }
            .toSet()
    }

    private fun hardware(info: MediaCodecInfo) =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

    private fun AStream.ranged() =
        initRange != null && indexRange != null && url.startsWith("https://") &&
            mimeType.isNotEmpty() && initRange.first <= initRange.last &&
            indexRange.first <= indexRange.last

    fun build(resolved: Resolved, maxHeight: Int): String? {
        if (resolved.durationSec <= 0) return null
        val videos = resolved.streams.filter {
            it.kind == StreamKind.VIDEO && it.height > 0 && it.ranged() && family(it) != null
        }
        val originalAudio = resolved.streams.filter {
            it.kind == StreamKind.AUDIO && it.ranged()
        }.let { all -> all.filter { it.isOriginalAudio }.ifEmpty { all } }
        if (videos.isEmpty() || originalAudio.isEmpty()) return null
        val groups = videos.groupBy { family(it) }
        val usable = groups.keys.filterNotNull().filter {
            it == Family.AVC || it.decoder in hardwareCodecs
        }
        if (usable.isEmpty()) return null
        // Prefer a compatible hardware codec; choose alternate for 1440p/4k if AVC cannot satisfy cap.
        val avcMax = groups[Family.AVC].orEmpty().maxOfOrNull { it.height } ?: 0
        val selected = if (maxHeight > avcMax) {
            usable.filter { it != Family.AVC }.maxByOrNull { groups[it].orEmpty().maxOfOrNull { v -> v.height } ?: 0 }
                ?: usable.firstOrNull { it == Family.AVC } ?: usable.first()
        } else usable.firstOrNull { it == Family.AVC } ?: usable.first()
        val videoSet = groups[selected].orEmpty().distinctBy { it.height to it.fps }
        if (videoSet.isEmpty()) return null
        // Keep a single audio codec per adaptation set, otherwise the player may fail switching.
        val audioSet = originalAudio.filter { it.mimeType == "audio/mp4" }
            .ifEmpty { originalAudio.filter { it.mimeType == "audio/webm" } }
            .groupBy { it.codec.substringBefore('.') }
            .values.firstOrNull().orEmpty().distinctBy { it.bitrate }
        if (audioSet.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.append("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011" """)
        sb.append("""type="static" minBufferTime="PT1.5S" mediaPresentationDuration="PT${resolved.durationSec}S"><Period>""")
        sb.append("""<AdaptationSet id="0" contentType="video" mimeType="${selected.mime}" subsegmentAlignment="true">""")
        videoSet.forEachIndexed { i, stream ->
            // NewPipe's itag bitrate may be kbps. Treat sub-10000 values as kbps.
            val bitsPerSecond = if (stream.bitrate in 1..9999) stream.bitrate * 1000 else stream.bitrate
            sb.append("""<Representation id="v$i" codecs="${xml(stream.codec)}" bandwidth="${bitsPerSecond.coerceAtLeast(1)}" """)
            sb.append("""width="${if (stream.width > 0) stream.width else stream.height * 16 / 9}" height="${stream.height}" """)
            if (stream.fps > 0) sb.append("""frameRate="${stream.fps}" """)
            sb.append(">")
            representation(sb, stream)
            sb.append("</Representation>")
        }
        sb.append("</AdaptationSet>")
        sb.append("""<AdaptationSet id="1" contentType="audio" mimeType="${audioSet.first().mimeType}" subsegmentAlignment="true">""")
        audioSet.forEachIndexed { i, stream ->
            val bitsPerSecond = if (stream.bitrate in 1..9999) stream.bitrate * 1000 else stream.bitrate
            sb.append("""<Representation id="a$i" codecs="${xml(stream.codec)}" bandwidth="${bitsPerSecond.coerceAtLeast(1)}" """)
            sb.append(">")
            representation(sb, stream)
            sb.append("</Representation>")
        }
        sb.append("</AdaptationSet></Period></MPD>")
        (videoSet + audioSet).forEach { it.registerHints() }
        return sb.toString()
    }

    private fun representation(sb: StringBuilder, s: AStream) {
        val init = s.initRange!!
        val index = s.indexRange!!
        sb.append("<BaseURL>").append(xml(s.url)).append("</BaseURL>")
        sb.append("""<SegmentBase indexRange="${index.first}-${index.last}">""")
        sb.append("""<Initialization range="${init.first}-${init.last}"/></SegmentBase>""")
    }

    private fun xml(value: String) = value.replace("&", "&amp;")
        .replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}
