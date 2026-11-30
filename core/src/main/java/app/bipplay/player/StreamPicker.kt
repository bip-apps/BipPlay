package app.bipplay.player

import app.bipplay.data.AStream
import app.bipplay.data.Resolved
import app.bipplay.data.StreamKind

/** Chooses which of YouTube's many streams to play or download. Works for both engines. */
object StreamPicker {

    fun bestAudio(r: Resolved, requireM4a: Boolean = false): AStream? {
        val all = r.streams.filter { it.kind == StreamKind.AUDIO }
        val original = all.filter { it.isOriginalAudio }.ifEmpty { all }
        val m4a = original.filter { it.isM4a }
        val pool = if (requireM4a) m4a else m4a.ifEmpty { original }
        return pool.maxByOrNull { it.bitrate }
    }

    /** Lower = better compatibility / battery. AV1 last: many phones decode it in software. */
    private fun codecRank(s: AStream): Int {
        val codec = s.codec.lowercase()
        return when {
            codec.startsWith("avc") -> 0
            codec.startsWith("vp9") || codec.startsWith("vp09") -> 1
            codec.startsWith("av01") -> 3
            else -> 2
        }
    }

    fun bestVideoOnly(r: Resolved, maxHeight: Int): AStream? {
        val streams = r.streams.filter { it.kind == StreamKind.VIDEO && it.height > 0 }
        if (streams.isEmpty()) return null
        val fitting = streams.filter { it.height <= maxHeight }.ifEmpty { listOf(streams.minBy { it.height }) }
        val top = fitting.maxOf { it.height }
        return fitting.filter { it.height == top }
            .sortedWith(compareBy({ codecRank(it) }, { -it.fps }))
            .first()
    }

    /** Old-style streams with audio+video in one file (usually 360p only). */
    fun bestMuxed(r: Resolved, maxHeight: Int): AStream? {
        val muxed = r.streams.filter { it.kind == StreamKind.MUXED }
        return muxed.filter { it.height in 1..maxHeight }.maxByOrNull { it.height } ?: muxed.firstOrNull()
    }

    /** H.264 video-only streams, which can be merged with AAC audio into a normal .mp4 file. */
    fun mp4VideoOptions(r: Resolved): List<AStream> =
        r.streams
            .filter { it.kind == StreamKind.VIDEO && it.container == "mp4" && it.isAvc && it.height > 0 }
            .groupBy { it.height }
            .map { (_, list) -> list.maxBy { it.fps } }
            .sortedByDescending { it.height }

    fun mp4VideoOption(r: Resolved, height: Int): AStream? = mp4VideoOptions(r).firstOrNull { it.height == height }
}
