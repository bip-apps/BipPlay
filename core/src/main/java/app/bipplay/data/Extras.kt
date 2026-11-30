package app.bipplay.data

import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import java.security.MessageDigest

data class Segment(val startMs: Long, val endMs: Long, val category: String)

/**
 * SponsorBlock (sponsor.ajay.app): community-submitted sponsor segments.
 * Privacy: only the first 4 characters of the video ID's SHA-256 hash are sent,
 * so the service cannot tell which video you are watching.
 */
object SponsorBlock {
    private val categories = listOf("sponsor", "selfpromo", "interaction", "intro", "outro")

    fun segments(videoUrl: String): List<Segment> {
        val id = videoId(videoUrl) ?: return emptyList()
        val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val cats = JSONArray(categories).toString()
        val url = "https://sponsor.ajay.app/api/skipSegments/${hash.take(4)}?categories=" +
            java.net.URLEncoder.encode(cats, "UTF-8")
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (resp.code == 404 || !resp.isSuccessful) return emptyList()
            val arr = JSONArray(resp.body.string())
            for (i in 0 until arr.length()) {
                val video = arr.getJSONObject(i)
                if (video.optString("videoID") != id) continue
                val segs = video.getJSONArray("segments")
                return (0 until segs.length()).map { j ->
                    val s = segs.getJSONObject(j)
                    val range = s.getJSONArray("segment")
                    Segment(
                        (range.getDouble(0) * 1000).toLong(),
                        (range.getDouble(1) * 1000).toLong(),
                        s.optString("category"),
                    )
                }.filter { it.endMs - it.startMs > 1000 }
            }
        }
        return emptyList()
    }
}

/** Return YouTube Dislike (returnyoutubedislike.com): estimated dislike counts. */
object Dislikes {
    fun count(videoUrl: String): Long? {
        val id = videoId(videoUrl) ?: return null
        val req = Request.Builder().url("https://returnyoutubedislikeapi.com/votes?videoId=$id").build()
        Http.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return JSONObject(resp.body.string()).optLong("dislikes", -1).takeIf { it >= 0 }
        }
    }
}

fun videoId(url: String): String? =
    runCatching { ServiceList.YouTube.streamLHFactory.getId(url) }.getOrNull()
