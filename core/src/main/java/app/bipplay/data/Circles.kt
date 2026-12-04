package app.bipplay.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Circles: who can see what you share (owner, 2026-12-01). Family / Friends / Others, with rules the
 * home server applies (server/bipplay_server/circles.py). For the PUBLIC app only: this switch is off in
 * the family's own build (every circles screen and button is hidden, so the family app is unchanged) and
 * the public export turns it on (tools/export_public.py), like the server's CIRCLES_DEFAULT.
 */
object Circles {
    const val ENABLED = true

    /** One circle as the server describes it, and whether this profile can use it now (else why). */
    data class Info(val name: String, val label: String, val summary: String, val available: Boolean,
                    val reason: String?, val note: String?, val expiryChoices: List<Int>)

    data class Friend(val id: String, val name: String, val by: String, val devices: Int)
    data class FriendInvite(val id: String, val name: String, val expiresAt: Long)

    /** A playlist shared with friends ([to] null = all friends) or a link, for "Shared outside the family". */
    data class Outside(
        val kind: String, val id: Long, val title: String, val by: String, val count: Int, val state: String,
        val live: Boolean, val views: Int, val viewLimit: Int?, val lastOpenedAt: Long?, val expiresAt: Long?,
        val seen: List<String> = emptyList(), val likes: Int = 0, val everyone: Boolean = true,
        val to: List<String> = emptyList(), val key: String? = null,
    )

    data class Link(val id: Long, val link: String, val expiresAt: Long, val count: Int)

    /** A playlist's videos as sent to the server: only the public video page, its title and its duration. */
    fun itemsJson(videos: List<VideoItem>): JSONArray = JSONArray().apply {
        // The family's own videos ("Our videos") never leave the family (the server refuses them too).
        videos.filterNot { it.source == "OURS" || app.bipplay.sources.OurVideosParser.PATH in it.url }.forEach { put(JSONObject().put("url", it.url).put("title", it.title.take(100)).put("durationSec", it.durationSec)) }
    }
}

/** The plain words of circles (pure, unit-tested). What a circle allows is decided by the server. */
object CircleWords {
    val fallbackSummary = mapOf(
        "family" to "Everyone in your family: profiles, history on every device, send to the TV, kids' rules. As today.",
        "friends" to "Friends you invited see the playlists you share with them, and only your first name.",
        "others" to "A link to one playlist: titles and links to the videos, nothing about your family. It expires.",
    )
    const val ASK_A_PARENT = "Ask a parent: kids can't share outside the family."

    fun days(d: Int): String = if (d == 1) "1 day" else "$d days"

    /** "just now", "5 min ago", "3 hours ago", "yesterday", "4 days ago". Times in seconds. */
    fun ago(at: Long, now: Long): String {
        val s = (now - at).coerceAtLeast(0)
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86400 -> (s / 3600).let { if (it == 1L) "1 hour ago" else "$it hours ago" }
            s < 2 * 86400 -> "yesterday"
            else -> "${s / 86400} days ago"
        }
    }

    /** "Not opened yet" · "Opened once, 2 hours ago" · "Opened 3 times, last yesterday". */
    fun opened(views: Int, lastAt: Long?, now: Long): String = when {
        views <= 0 || lastAt == null -> "Not opened yet"
        views == 1 -> "Opened once, ${ago(lastAt, now)}"
        else -> "Opened $views times, last ${ago(lastAt, now)}"
    }

    /** "Ends in 6 days" · "Ends tomorrow" · "Ends in 3 hours" · "Ends in a few minutes". */
    fun ends(expiresAt: Long, now: Long): String {
        val s = expiresAt - now
        return when {
            s <= 0 -> "Ending now"
            s < 3600 -> "Ends in a few minutes"
            s < 86400 -> (s / 3600).let { if (it == 1L) "Ends in 1 hour" else "Ends in $it hours" }
            s < 2 * 86400 -> "Ends tomorrow"
            else -> "Ends in ${s / 86400} days"
        }
    }

    /** One line for a link in "Shared outside the family". */
    fun status(state: String, views: Int, viewLimit: Int?, lastAt: Long?, expiresAt: Long, now: Long): String = when (state) {
        "active" -> opened(views, lastAt, now) + " · " + ends(expiresAt, now) +
            (viewLimit?.let { " · ${(it - views).coerceAtLeast(0)} of $it views left" } ?: "")
        "last_view" -> opened(views, lastAt, now) + " · last view, ends soon"
        "expired" -> "Expired · " + opened(views, lastAt, now)
        "used_up" -> "All views used · " + opened(views, lastAt, now)
        "stopped" -> "Stopped · " + opened(views, lastAt, now)
        else -> state
    }

    /** Who a Friends share is for: "All friends", "Al", "Al and Bea", "Al, Bea and 2 more". */
    fun audience(everyone: Boolean, names: List<String>): String = if (everyone) "All friends" else names(names, "No one")

    /** "Not seen yet" · "Seen by Al" · "Seen by Al and Bea" · "Seen by Al, Bea and 2 more". */
    fun seenBy(names: List<String>): String = if (names.isEmpty()) "Not seen yet" else "Seen by " + names(names, "")

    private fun names(n: List<String>, none: String): String = when (n.size) {
        0 -> none
        1 -> n[0]
        2 -> "${n[0]} and ${n[1]}"
        3 -> "${n[0]}, ${n[1]} and ${n[2]}"
        else -> "${n[0]}, ${n[1]} and ${n.size - 2} more"
    }

    /** One line for a playlist shared with friends. */
    fun friendsStatus(everyone: Boolean, to: List<String>, seen: List<String>, likes: Int): String =
        listOfNotNull(audience(everyone, to), seenBy(seen), likes.takeIf { it > 0 }?.let { if (it == 1) "1 like" else "$it likes" })
            .joinToString(" · ")

    /** "12 videos" / "1 video". */
    fun videos(n: Int): String = if (n == 1) "1 video" else "$n videos"

    /** Profile names that are not a person's name: never a reason to warn. */
    private val notANameWords = setOf("home", "guest", "family", "kids", "kid", "me", "parents", "parent", "tv", "my", "mine")

    /**
     * The first family member's name found in a share [title] (a whole word, any case, accents as typed), or null.
     * Only a gentle warning ("Friends will see this title"): sharing is never blocked for it.
     */
    fun nameInTitle(title: String, names: Collection<String>): String? {
        val words = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val text = " " + words.joinToString(" ") + " "
        return names.asSequence()
            .map { it.trim() }
            .flatMap { n -> sequenceOf(n, n.substringBefore(' ')) }   // "Sam Lee" -> "Sam Lee", "Sam"
            .distinct()
            .firstOrNull { n ->
                val w = n.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
                w.isNotEmpty() && w.joinToString("").length >= 2 && !(w.size == 1 && w[0] in notANameWords) &&
                    text.contains(" " + w.joinToString(" ") + " ")
            }
    }

    fun nameWarning(name: String) = "The title has a name in it ($name). Friends will see this title, and so will " +
        "anyone with a link."

    /** The playlist's id for the server: one Friends share per playlist ("liked", or a playlist's link). */
    fun shareKey(playlistUrl: String?): String = playlistUrl?.takeIf { it.isNotBlank() }?.take(300) ?: "liked"
}

/**
 * This phone as a FRIEND of other families (public app): the circles it joined with a friend invite. Each
 * has the server's address and this phone's own friend key (never a family token; kept encrypted with the
 * Android Keystore). A friend sees only the playlists shared with them and plays the videos with BipPlay's
 * own engines. Nothing from this phone is sent: no history, no likes, no profile.
 */
object FriendCircles {
    private const val KEY = "friend_circles"
    private lateinit var appContext: Context

    data class Circle(val server: String, val key: String, val from: String, val name: String, val fingerprint: String?) {
        val host: String get() = runCatching { server.toHttpUrl().host }.getOrDefault(server)
        fun toJson(): JSONObject = JSONObject().put("s", server).put("k", key).put("f", from).put("n", name).put("fp", fingerprint ?: "")
    }

    data class Playlist(val circle: Circle, val id: Long, val title: String, val from: String, val count: Int,
                        val likes: Boolean, val liked: Boolean, val offline: Boolean)

    private val _circles = MutableStateFlow<List<Circle>>(emptyList())
    val circles: StateFlow<List<Circle>> = _circles

    /** "You're in: Alex's friends" once a join worked (shown once by the app). */
    val joined = MutableStateFlow<Circle?>(null)

    fun init(context: Context) {
        appContext = context.applicationContext
        if (!Circles.ENABLED) return
        _circles.value = SecureStore.get(appContext, KEY)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { i ->
                    arr.getJSONObject(i).let {
                        Circle(it.getString("s"), it.getString("k"), it.optString("f"), it.optString("n"),
                            CertPin.normalize(it.optString("fp")))
                    }
                }
            }.getOrNull()
        } ?: emptyList()
    }

    private fun save(list: List<Circle>) {
        _circles.value = list
        SecureStore.put(appContext, KEY, JSONArray().apply { list.forEach { put(it.toJson()) } }.toString())
    }

    private fun clientFor(server: String, fingerprint: String?) = CertPin.secure(Http.client.newBuilder()) { host ->
        if (fingerprint != null && host.equals(runCatching { server.toHttpUrl().host }.getOrNull(), ignoreCase = true)) fingerprint
        else Settings.pinFor(host)
    }.connectTimeout(8, TimeUnit.SECONDS).build()

    private fun call(c: Circle, path: String, build: (Request.Builder) -> Request.Builder = { it }): JSONObject {
        val req = build(Request.Builder().url(c.server.toHttpUrl().newBuilder().encodedPath(path).build())
            .header("Authorization", "Bearer ${c.key}")).build()
        clientFor(c.server, c.fingerprint).newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (resp.code == 401) throw IOException("${c.from}'s circle removed you, or this invite ended.")
            if (!resp.isSuccessful) throw IOException(runCatching { JSONObject(text).optString("detail") }.getOrNull()
                ?.ifBlank { null } ?: "Server error ${resp.code}")
            return JSONObject(text)
        }
    }

    /** Joins a friend invite (blocking): this phone gets its own friend key. Throws IOException with why. */
    fun join(invite: FamilyInvite.Pending, device: String): Circle {
        if (!Circles.ENABLED) throw IOException("This invite is for the BipPlay app from GitHub.")
        val body = JSONObject().put("code", invite.code).put("device", device.take(60)).toString()
            .toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url(invite.server.toHttpUrl().newBuilder().encodedPath("/circles/friends/join").build())
            .post(body).build()
        val json = clientFor(invite.server, invite.fingerprint).newCall(req).execute().use { resp ->
            val text = resp.body.string()
            when {
                resp.isSuccessful -> JSONObject(text)
                resp.code == 404 -> throw IOException("This server doesn't share with friends.")
                else -> throw IOException(runCatching { JSONObject(text).optString("detail") }.getOrNull()
                    ?.ifBlank { null } ?: "Server error ${resp.code}")
            }
        }
        val key = json.optString("friend_key")
        if (!key.startsWith("friend-")) throw IOException("The server sent no friend key")
        val circle = Circle(invite.server, key, json.optString("from").ifBlank { invite.friendOf ?: "A friend" },
            json.optString("name"), invite.fingerprint)
        save(_circles.value.filter { it.server != circle.server } + circle)
        joined.value = circle
        return circle
    }

    /** Leaves a circle on this phone (its key stops working on that server too, when reachable). */
    fun leave(c: Circle) {
        runCatching { call(c, "/friend/me") { it.delete() } }
        save(_circles.value.filter { it != c })
    }

    /** Every playlist shared with this phone, from every circle it joined (blocking). Errors per circle are skipped. */
    fun playlists(): Pair<List<Playlist>, List<String>> {
        val problems = mutableListOf<String>()
        val out = _circles.value.flatMap { c ->
            runCatching {
                val arr = call(c, "/friend/playlists").optJSONArray("playlists") ?: JSONArray()
                (0 until arr.length()).map { i -> arr.getJSONObject(i).toPlaylist(c) }
            }.onFailure { problems += it.message ?: "Can't reach ${c.host}" }.getOrDefault(emptyList())
        }
        return out to problems
    }

    private fun JSONObject.toPlaylist(c: Circle) = Playlist(c, optLong("id"), optString("title"), optString("from"),
        optInt("count"), optBoolean("likes"), optBoolean("liked"), optBoolean("offline"))

    /** One playlist's videos (blocking): titles, public video pages, durations. */
    fun videos(p: Playlist): List<VideoItem> {
        val arr = call(p.circle, "/friend/playlists/${p.id}").optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            VideoItem(o.getString("url"), o.optString("title"), p.from, null, null, o.optLong("durationSec"), -1, null, null)
        }
    }

    fun like(p: Playlist, liked: Boolean): Boolean =
        call(p.circle, "/friend/playlists/${p.id}/like") {
            it.post(JSONObject().put("liked", liked).toString().toRequestBody("application/json".toMediaType()))
        }.optBoolean("liked")
}
