package app.bipplay.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Talks to the BipPlay home server (yt-dlp backup engine + sync). Blocking calls: use off the main thread. */
object ServerClient {
    private val client = Http.client.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .dns(HomeNetworkDns)
        .build()

    /**
     * With a home-network address set (TVs without Tailscale), the server's own name resolves to
     * that address first; TLS still verifies the certificate for the name, so nothing is relaxed.
     * Everything else resolves normally.
     */
    private object HomeNetworkDns : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            val lan = Settings.serverLanAddress
            val serverHost = runCatching { Settings.serverUrl.toHttpUrl().host }.getOrNull()
            val system = runCatching { okhttp3.Dns.SYSTEM.lookup(hostname) }
            // Only while the server answers on that address (at home): away, the address may be
            // someone else's network, and trying it first would slow every new connection.
            if (lan.isNotEmpty() && hostname.equals(serverHost, ignoreCase = true) && isPrivateIpv4(lan) &&
                HomeLink.reachable(lan)
            ) {
                return listOf(java.net.InetAddress.getByName(lan)) + system.getOrDefault(emptyList())
            }
            return system.getOrThrow()
        }

        /** Only literal private LAN addresses (10/8, 172.16/12, 192.168/16) are accepted. */
        fun isPrivateIpv4(ip: String): Boolean {
            val p = ip.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4 || p.any { it !in 0..255 }) return false
            return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
        }
    }

    /** [askParent]: a kid's video the home server held back; a parent can allow it ("Ask a parent"). */
    class ServerException(message: String, val askParent: Boolean = false, val proxyUnavailable: Boolean = false) : IOException(message)

    /** Media files on the home server (instant play): fetched with this client, so a TV on the
     *  home Wi-Fi reaches them through the LAN address like every other server call. */
    internal val mediaClient get() = client

    fun isServerUrl(url: String): Boolean {
        if (!Settings.serverConfigured) return false
        val host = runCatching { Settings.serverUrl.toHttpUrl().host }.getOrNull() ?: return false
        return runCatching { url.toHttpUrl().host.equals(host, ignoreCase = true) }.getOrDefault(false)
    }

    private fun request(path: String, profileId: String = Profiles.currentId): Request.Builder {
        if (!Settings.serverConfigured) throw ServerException("Home server is not set up")
        val base = Settings.serverUrl.toHttpUrl()
        if (!base.isHttps) throw ServerException("Home server must use https://")
        return Request.Builder()
            .url(base.newBuilder().encodedPath(path).build())
            .header("Authorization", "Bearer ${Settings.serverToken}")
            // Whose data / rules (family profiles). A guest only uses the server to play and
            // search (never sync, feed or events), under the household's default profile.
            .header("X-BipPlay-Profile", if (profileId == FamilyProfile.GUEST_ID) "home" else profileId)
    }

    @Volatile private var lastOkAt = 0L
    @Volatile private var lastFailAt = 0L

    /** false once a call couldn't reach the home server, until one gets through again. */
    val reachable: Boolean get() = lastFailAt <= lastOkAt

    /** true while the home server can't be reached (for the quiet "away" line). */
    val away = kotlinx.coroutines.flow.MutableStateFlow(false)
    private fun saw(ok: Boolean) {
        if (ok) lastOkAt = System.currentTimeMillis() else lastFailAt = System.currentTimeMillis()
        away.value = !reachable
    }

    private fun execute(builder: Request.Builder, quick: Boolean = false): JSONObject {
        val call = try {
            client.newCall(builder.build()).apply { if (quick) timeout().timeout(6, TimeUnit.SECONDS) }.execute()
        } catch (e: IOException) {
            saw(ok = false)
            throw e
        }
        call.use { resp ->
            val body = resp.body.string()
            // A proxy answering for a stopped server (no JSON detail) means the server is away.
            val proxyOnly = resp.code in 502..504 && runCatching { JSONObject(body).has("detail") }.getOrDefault(false).not()
            saw(ok = !(proxyOnly || (quick && resp.code in 502..504)))
            if (!resp.isSuccessful) {
                val detail = runCatching { JSONObject(body).optString("detail") }.getOrNull()
                throw ServerException(
                    when (resp.code) {
                        401 -> "Server rejected the token"
                        429 -> "Server is rate limiting, try again in a minute"
                        403 -> detail?.takeIf { it.isNotBlank() } ?: "Not allowed"
                        else -> "Server error ${resp.code}${detail?.let { ": $it" } ?: ""}"
                    },
                    askParent = resp.code == 403 && resp.header("X-BipPlay-Kids") == "ask",
                    proxyUnavailable = proxyOnly || (quick && resp.code in 502..504),
                )
            }
            return JSONObject(body)
        }
    }

    /** Returns a human-readable status, e.g. "OK — yt-dlp 2026.10.26". */
    fun health(deep: Boolean = false): String {
        val json = execute(request(if (deep) "/health/deep" else "/health"))
        return if (json.optBoolean("ok")) "OK — yt-dlp ${json.optString("engineVersion")}"
        else "Problem: ${json.optString("error")}"
    }

    fun extract(url: String): Resolved {
        val builder = request("/extract")
        // maxHeight: the home copy (instant play) is only used if this device would play that quality.
        val withQuery = builder.build().url.newBuilder().addQueryParameter("url", url)
            .addQueryParameter("maxHeight", mediaCap().toString()).build()
        val json = execute(builder.url(withQuery))
        return json.toResolved(url)
    }

    /** "Our videos" (the family's own videos, through this server only): GET /ours or /ours/v/{id}. */
    fun ours(path: String): JSONObject {
        require(path == "/ours" || path.startsWith("/ours/v/")) { "not an Our videos path" }
        return execute(request(path))
    }

    /** The home server's https://host[:port] (the origin of its own pages and links), or null. */
    fun origin(): String? {
        if (!Settings.serverConfigured) return null
        val u = runCatching { Settings.serverUrl.toHttpUrl() }.getOrNull()?.takeIf { it.isHttps } ?: return null
        return "https://${u.host}" + (if (u.port != 443) ":${u.port}" else "")
    }

    /** Current YouTube app versions from yt-dlp, for the BipPlay engine. */
    fun clients(): JSONObject = execute(request("/clients"))

    /** The engine rules pack the home server keeps (it checked the signature; the app checks again). null = none. */
    fun rulePack(): String? = execute(request("/rules")).optJSONObject("pack")?.toString()

    fun search(query: String, order: String = "relevance"): List<ResultItem> {
        val builder = request("/search")
        val url = builder.build().url.newBuilder().addQueryParameter("q", query).addQueryParameter("order", order)
            // Kids: also the held-back videos (shown with "Ask a parent").
            .apply { if (Profiles.isKid) addQueryParameter("held", "1") }.build()
        val arr = execute(builder.url(url)).optJSONArray("results") ?: JSONArray()
        return (0 until arr.length()).map { ResultItem.Video(arr.getJSONObject(it).toVideo()) }
    }

    fun suggestions(query: String): List<String> {
        // The server suggests from the profile's own searches; a Guest has none (never Home's).
        if (Profiles.isGuest) return emptyList()
        val builder = request("/suggestions")
        val url = builder.build().url.newBuilder().addQueryParameter("q", query).build()
        val arr = execute(builder.url(url)).optJSONArray("suggestions") ?: JSONArray()
        return (0 until arr.length()).map { arr.getString(it) }
    }

    fun popularInterests(): List<VideoItem> {
        val arr = execute(request("/popular-interests")).optJSONArray("results") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it).toVideo() }
    }

    fun related(url: String, title: String, uploader: String): List<VideoItem> {
        val builder = request("/related")
        val target = builder.build().url.newBuilder().addQueryParameter("url", url)
            .addQueryParameter("title", title.take(200)).addQueryParameter("uploader", uploader.take(150)).build()
        val arr = execute(builder.url(target)).optJSONArray("results") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it).toVideo() }
    }

    fun searchHistory(): List<String> {
        if (Profiles.isGuest) return emptyList()
        val arr = execute(request("/search-history")).optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("query") }
    }

    /** Search history is per profile; a Guest's searches are never kept (it would land in Home's). */
    fun recordSearch(query: String) {
        if (Profiles.isGuest) return
        val body = JSONObject().put("query", query).toString().toRequestBody("application/json".toMediaType())
        execute(request("/search-history").post(body))
    }

    fun clearSearchHistory() { if (!Profiles.isGuest) execute(request("/search-history").delete()) }

    /** Channel or playlist videos: (title, uploader, subscribers, videos). */
    fun listing(listUrl: String): Listing {
        val builder = request("/list")
        val url = builder.build().url.newBuilder().addQueryParameter("url", listUrl).build()
        val json = execute(builder.url(url))
        val arr = json.optJSONArray("entries") ?: JSONArray()
        return Listing(
            title = json.optString("title"),
            uploader = json.optString("uploader"),
            url = json.optString("url").ifBlank { listUrl },
            subscribers = json.optLong("subscribers", -1),
            thumbnail = json.str("thumbnail"),
            videos = (0 until arr.length()).map { arr.getJSONObject(it).toVideo() },
        )
    }

    data class Listing(
        val title: String,
        val uploader: String,
        val url: String,
        val subscribers: Long,
        val thumbnail: String?,
        val videos: List<VideoItem>,
    )

    private fun JSONObject.toVideo(): VideoItem {
        // One date format everywhere: epoch ms + "3 days ago" (never a raw "20261117").
        val uploaded = parseUploadDate(optLong("uploadedEpochMs", 0).takeIf { it > 0 }, str("uploadedText"))
        return VideoItem(
        url = getString("url"),
        title = optString("title"),
        uploader = optString("uploader"),
        uploaderUrl = str("uploaderUrl"),
        thumbnail = str("thumbnail"),
        durationSec = optLong("durationSec"),
        views = optLong("views", -1),
        uploadedText = relativeAge(uploaded),
        uploadedEpochMs = uploaded,
        held = optBoolean("held"),
    )
    }

    /** Uploads the "For you" interest profile; the server rebuilds the feed from it. */
    fun saveProfile(profile: JSONObject) {
        val body = profile.toString().toRequestBody("application/json".toMediaType())
        execute(request("/profile").post(body))
    }

    /** An interest the server noticed you watch but never picked. */
    data class SuggestedInterest(val label: String, val query: String, val examples: List<String>)

    /** The feed prepared by the server: generatedAt (ms, 0 = none yet) + recommended videos. */
    data class PreparedFeed(
        val generatedAt: Long,
        val building: Boolean,
        val items: List<Pair<VideoItem, String>>,
        val suggestions: List<SuggestedInterest> = emptyList(),
        /** url -> mood id ("chill", "learn", ...) */
        val moods: Map<String, String> = emptyMap(),
        val shelves: List<MoodShelf> = emptyList(),
    )

    /** A mood shelf of the prepared feed: "😌 Chill" with the videos' urls, in feed order. */
    data class MoodShelf(val id: String, val title: String, val urls: List<String>)

    /** Shown / opened recommendations and watch time, for the ranking model and Kids limits. */
    fun events(batch: JSONArray, profileId: String = Profiles.currentId) {
        val body = JSONObject().put("events", batch).toString().toRequestBody("application/json".toMediaType())
        execute(request("/events", profileId).post(body))
    }

    // ------------------------------------------------------------------ family report

    fun familyReport(days: Int, parentPin: String?): JSONObject {
        val builder = request("/report")
        val url = builder.build().url.newBuilder().addQueryParameter("days", days.toString()).build()
        parentPin?.takeIf { it.isNotEmpty() }?.let { builder.header("X-BipPlay-Parent-Pin", it) }
        return execute(builder.url(url))
    }

    /** A parent's "Not OK for kids": this video, or its whole channel ([scope] "video" or "channel"). */
    fun kidsBlock(video: JSONObject, scope: String, parentPin: String?) {
        val body = JSONObject().put("url", video.optString("url")).put("title", video.optString("title"))
            .put("uploader", video.optString("uploader")).put("uploaderUrl", video.optString("uploaderUrl"))
            .put("scope", scope).toString().toRequestBody("application/json".toMediaType())
        val b = request("/kids/block").post(body)
        parentPin?.takeIf { it.isNotEmpty() }?.let { b.header("X-BipPlay-Parent-Pin", it) }
        execute(b)
    }

    /** What parents blocked for kids: (key, scope, title or channel). */
    fun kidsBlocked(parentPin: String?): List<Triple<String, String, String>> {
        val b = request("/kids/blocked")
        parentPin?.takeIf { it.isNotEmpty() }?.let { b.header("X-BipPlay-Parent-Pin", it) }
        val arr = execute(b).optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Triple(it.optString("key"), it.optString("scope"),
                if (it.optString("scope") == "channel") it.optString("uploader").ifBlank { it.optString("key") } else it.optString("title"))
        }
    }

    /** "Ask a parent": a kid's request to watch a held-back video, and the answer. */
    data class KidAsk(
        val id: Int, val name: String, val url: String, val title: String, val uploader: String,
        val thumbnail: String?, val status: String, val at: Long,
    )

    private fun JSONObject.toAsk() = KidAsk(
        id = optInt("id"), name = optString("name"), url = optString("url"), title = optString("title"),
        uploader = optString("uploader"), thumbnail = str("thumbnail"), status = optString("status"), at = optLong("at"),
    )

    /** A kid asks to watch [url] (the server knows the details when it just held it back). */
    fun kidsAsk(url: String, title: String? = null, uploader: String? = null, uploaderUrl: String? = null,
                thumbnail: String? = null): KidAsk {
        val body = JSONObject().put("url", url).put("title", title.orEmpty()).put("uploader", uploader.orEmpty())
            .put("uploaderUrl", uploaderUrl.orEmpty()).put("thumbnail", thumbnail.orEmpty())
            .toString().toRequestBody("application/json".toMediaType())
        return execute(request("/kids/ask").post(body)).getJSONObject("ask").toAsk()
    }

    /** The home server's verdict on a kid's results from the legal sources (or one item before it plays). */
    data class SourceVerdicts(val refused: Boolean, val decisions: Map<String, Pair<String, String?>>)

    /**
     * POST /kids/check-items: the server stays the authority for a kid while it can be reached.
     * Each item: what the kids rules need (title, channel, source, trust, the source's own flags).
     * Throws when the server can't be reached (the phone's own score is used then).
     */
    fun kidsCheckItems(query: String?, purpose: String, items: List<app.bipplay.sources.SourceItem>): SourceVerdicts {
        val arr = JSONArray()
        items.take(80).forEach { s ->
            arr.put(JSONObject().put("url", s.url).put("title", s.title).put("uploader", s.author)
                .put("uploaderUrl", s.authorUrl ?: "").put("description", s.description.take(1000))
                .put("tags", JSONArray(s.tags.take(30))).put("source", s.source.name).put("trust", s.kids.trust)
                .put("adult", s.kids.adult).put("madeForKids", s.kids.madeForKids).put("kidsPool", s.kids.kidsPool)
                .put("minLevel", s.kids.minLevel ?: JSONObject.NULL).put("isLive", s.isLive))
        }
        val body = JSONObject().put("q", query ?: "").put("purpose", purpose).put("items", arr)
        val o = execute(request("/kids/check-items").post(jsonBody(body)))
        val out = o.optJSONArray("items") ?: JSONArray()
        val decisions = (0 until out.length()).map { out.getJSONObject(it) }
            .associate { it.optString("url") to (it.optString("decision") to it.optString("note").ifBlank { null }) }
        return SourceVerdicts(o.optBoolean("refused"), decisions)
    }

    /** A kid: their requests and the answers. A parent: requests waiting for an answer. */
    fun kidsAsks(): List<KidAsk> {
        val arr = execute(request("/kids/asks")).optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it).toAsk() }
    }

    /** A parent's answer: [decision] "video" (allow it), "channel" (add the channel) or "no". */
    fun kidsAnswer(id: Int, decision: String, parentPin: String?) {
        val body = JSONObject().put("decision", decision).toString().toRequestBody("application/json".toMediaType())
        val b = request("/kids/asks/$id").post(body)
        parentPin?.takeIf { it.isNotEmpty() }?.let { b.header("X-BipPlay-Parent-Pin", it) }
        execute(b)
    }

    /**
     * A family invite link (7 days, one phone) for an existing profile ([profileId]) or a new one
     * ([newProfile], created with it). The new phone connects to this server's address.
     */
    /** The public "for friends" download page (apps with no link to this home), or null. */
    fun friendsPage(): String? = execute(request("/share")).optString("friends").takeIf { it.startsWith("https://") }

    /** True when an invite can also invite to the family photos (the home server is linked to BipPic's page). */
    fun circleInvites(): Boolean = execute(request("/share")).optBoolean("circle")

    /**
     * A new invite. [appLink]: `bipplay://invite?…` (shown as a QR code; null from an older server);
     * [pageUrl]: the family page link (null when the server has no family page); [shareUrl]: what to send.
     */
    data class Invite(val shareUrl: String, val appLink: String?, val pageUrl: String?,
                      /** A photos-and-videos invite: [qrLink] is the photo app's page, the one QR code for both. */
                      val circle: Boolean = false, val qrLink: String? = null) {
        /** The invite code, for typing it in "Join a circle" (from the app link). */
        val code: String? get() = appLink?.let { FamilyInvite.parse(it)?.code }
    }

    /** [photos]: "Also invite to photos" (one QR code for BipPic and BipPlay, see [circleInvites]). */
    fun createInvite(profileId: String?, newProfile: FamilyProfile?, parentPin: String?, photos: Boolean = false): Invite {
        val o = newProfile?.toJson()?.apply { remove("id"); remove("hasPin"); remove("stars") } ?: JSONObject().put("profile", profileId)
        o.put("server", Settings.serverUrl.trimEnd('/'))
        if (photos) o.put("photos", true)
        val b = request("/invites").post(o.toString().toRequestBody("application/json".toMediaType()))
        parentPin?.takeIf { it.isNotEmpty() }?.let { b.header("X-BipPlay-Parent-Pin", it) }
        val json = execute(b)
        // The server adds &fp= when it knows its certificate; else this phone's pin for it (same server).
        val host = runCatching { Settings.serverUrl.toHttpUrl().host }.getOrNull()
        val app = json.optString("app_link").takeIf { it.startsWith("bipplay://invite") }
            ?.let { FamilyInvite.withPin(it, host?.let(Settings::pinFor)) }
        val page = json.optString("page_url").takeIf { it.startsWith("https://") }
        val circle = json.optBoolean("circle")
        val qr = json.optString("qr_link").takeIf { circle && it.startsWith("https://") }
        return Invite(page ?: app ?: json.getString("url"), app, page, circle && qr != null, qr)
    }

    // ------------------------------------------------------------------ circles (public app only)

    private fun Request.Builder.pin(parentPin: String?) = apply {
        parentPin?.takeIf { it.isNotEmpty() }?.let { header("X-BipPlay-Parent-Pin", it) }
    }

    private fun jsonBody(o: JSONObject) = o.toString().toRequestBody("application/json".toMediaType())

    /** The circles and whether this profile can use each now (else why); null when the server has none. */
    fun circles(): List<Circles.Info>? {
        val b = request("/circles")
        val url = b.build().url.newBuilder().addQueryParameter("server", Settings.serverUrl.trimEnd('/')).build()
        val json = try { execute(b.url(url)) } catch (e: ServerException) {
            if (e.message?.startsWith("Server error 404") == true) return null else throw e
        }
        val arr = json.optJSONArray("circles") ?: return null
        return (0 until arr.length()).map { i ->
            val c = arr.getJSONObject(i)
            val name = c.optString("name")
            val access = json.optJSONObject(name)
            val choices = c.optJSONArray("expiry_choices")
            Circles.Info(name, c.optString("label"), c.optString("summary"),
                available = access?.optBoolean("available", true) ?: true,
                reason = access?.str("reason"), note = access?.str("note"),
                expiryChoices = (0 until (choices?.length() ?: 0)).map { choices!!.getInt(it) })
        }
    }

    fun friends(): Pair<List<Circles.Friend>, List<Circles.FriendInvite>> {
        val json = execute(request("/circles/friends"))
        val f = json.optJSONArray("friends") ?: JSONArray()
        val inv = json.optJSONArray("invites") ?: JSONArray()
        return (0 until f.length()).map { f.getJSONObject(it).let { o ->
            Circles.Friend(o.getString("id"), o.optString("name"), o.optString("by"), o.optInt("devices")) } } to
            (0 until inv.length()).map { inv.getJSONObject(it).let { o ->
                Circles.FriendInvite(o.getString("id"), o.optString("name"), o.optLong("expiresAt")) } }
    }

    /** A friend invite (7 days, one phone): the app link to show as a QR code, and the code to type. */
    fun inviteFriend(name: String, parentPin: String?): Pair<String, String> {
        val json = execute(request("/circles/friends/invites").pin(parentPin)
            .post(jsonBody(JSONObject().put("name", name.take(40)).put("server", Settings.serverUrl.trimEnd('/')))))
        val host = runCatching { Settings.serverUrl.toHttpUrl().host }.getOrNull()
        return FamilyInvite.withPin(json.getString("app_link"), host?.let(Settings::pinFor)) to json.getString("code")
    }

    fun removeFriend(id: String, parentPin: String?) {
        execute(request("/circles/friends/${java.net.URLEncoder.encode(id, "UTF-8")}").pin(parentPin).delete())
    }

    /** Is this playlist shared with friends: null = no; else "all" (null list) or the chosen friends' ids. */
    data class FriendsShare(val id: Long, val everyone: Boolean, val to: List<String>, val offline: Boolean, val likes: Boolean)

    fun friendsShare(key: String): FriendsShare? {
        val b = request("/circles/friends/shares")
        val json = execute(b.url(b.build().url.newBuilder().addQueryParameter("key", key).build()))
        if (!json.optBoolean("shared")) return null
        val to = json.optJSONArray("to")
        val policy = json.optJSONObject("policy") ?: JSONObject()
        return FriendsShare(json.getLong("id"), to == null, (0 until (to?.length() ?: 0)).map { to!!.getString(it) },
            policy.optBoolean("offline"), policy.optBoolean("likes", true))
    }

    /** Marks a playlist "Shared with friends" (all, or [to]), or updates it (same [key]). */
    fun shareWithFriends(key: String, title: String, videos: List<VideoItem>, to: List<String>?, offline: Boolean,
                         likes: Boolean, parentPin: String?) {
        val o = JSONObject().put("key", key).put("title", title.take(100)).put("items", Circles.itemsJson(videos))
            .put("to", to?.let { JSONArray(it) } ?: "all").put("offline", offline).put("likes", likes)
        execute(request("/circles/friends/shares").pin(parentPin).put(jsonBody(o)))
    }

    fun stopFriendsShare(id: Long) { execute(request("/circles/friends/shares/$id").delete()) }

    /** An outside link to one playlist (Others): [days] 1, 7 or 30; [viewLimit] optional. */
    fun makeLink(title: String, videos: List<VideoItem>, days: Int, viewLimit: Int?, parentPin: String?): Circles.Link {
        val o = JSONObject().put("title", title.take(100)).put("items", Circles.itemsJson(videos)).put("expiry_days", days)
            .put("server", Settings.serverUrl.trimEnd('/'))
        viewLimit?.let { o.put("view_limit", it) }
        val json = execute(request("/circles/links").pin(parentPin).post(jsonBody(o)))
        return Circles.Link(json.getLong("id"), json.getString("link"), json.getLong("expires_at"), json.optInt("count"))
    }

    /** "Shared outside the family": the family's playlists shared with friends, and its links. */
    fun outsideShares(): List<Circles.Outside> {
        val json = execute(request("/circles/shares"))
        fun names(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
        val friends = json.optJSONArray("friends") ?: JSONArray()
        val links = json.optJSONArray("links") ?: JSONArray()
        return (0 until friends.length()).map { i ->
            val o = friends.getJSONObject(i)
            Circles.Outside("friends", o.getLong("id"), o.optString("title"), o.optString("by"), o.optInt("count"),
                o.optString("state"), true, o.optInt("views"), null, null, null, names(o.optJSONArray("seen")),
                o.optInt("likes"), o.optBoolean("everyone"), names(o.optJSONArray("to")), o.str("key"))
        } + (0 until links.length()).map { i ->
            val o = links.getJSONObject(i)
            Circles.Outside("link", o.getLong("id"), o.optString("title"), o.optString("by"), o.optInt("count"),
                o.optString("state"), o.optBoolean("live"), o.optInt("views"),
                o.optInt("view_limit").takeIf { it > 0 }, o.optLong("last_opened_at").takeIf { it > 0 },
                o.optLong("expires_at"))
        }
    }

    fun stopLink(id: Long) { execute(request("/circles/links/$id").delete()) }

    /** Stops every link and every playlist shared with friends. */
    fun stopAllOutside() { execute(request("/circles/stop-all").post(ByteArray(0).toRequestBody(null))) }

    fun kidsUnblock(key: String, parentPin: String?) {
        val builder = request("/kids/blocked")
        val url = builder.build().url.newBuilder().addQueryParameter("key", key).build()
        parentPin?.takeIf { it.isNotEmpty() }?.let { builder.header("X-BipPlay-Parent-Pin", it) }
        execute(builder.url(url).delete())
    }

    // ------------------------------------------------------------------ QR pairing

    /** One-time code (10 min) another device trades for the token; shown as a QR code. */
    data class PairCode(val code: String, val homeAddress: String?)

    fun pairCode(parentPin: String?): PairCode {
        val b = request("/pair/code").post(ByteArray(0).toRequestBody(null))
        parentPin?.takeIf { p -> p.isNotEmpty() }?.let { b.header("X-BipPlay-Parent-Pin", it) }
        val json = execute(b)
        return PairCode(json.getString("code"), json.optString("lan").takeIf { Pairing.isPrivateIpv4(it) })
    }

    // ------------------------------------------------------------------ instant play (home copies)

    fun prefetchStatus(): JSONObject = execute(request("/prefetch"))

    /** Fill the home cache now instead of waiting for the night. */
    fun prefetchRun(parentPin: String? = null): Boolean {
        val b = request("/prefetch/run").post(ByteArray(0).toRequestBody(null))
        parentPin?.takeIf { p -> p.isNotEmpty() }?.let { b.header("X-BipPlay-Parent-Pin", it) }
        return execute(b).optBoolean("started")
    }

    // ------------------------------------------------------------------ engine health autopilot

    /** Engine outcomes of this device (see [EngineReports]). */
    fun engineReport(events: JSONArray, device: String) {
        val body = JSONObject().put("device", device).put("events", events).toString()
            .toRequestBody("application/json".toMediaType())
        execute(request("/engine-report").post(body))
    }

    /** A crash report (what [CrashLog] saved), for whoever looks after the home server. */
    fun crashReport(text: String, device: String) {
        val app = if (RecEvents.device.contains("tv", ignoreCase = true)) "BipPlay TV" else "BipPlay"
        val body = JSONObject().put("device", device).put("app", app).put("text", text.take(32_000)).toString()
            .toRequestBody("application/json".toMediaType())
        execute(request("/crash-report").post(body))
    }

    /** Household engine health: per engine score / status, and the order to try them in. */
    fun engineHealth(): JSONObject = execute(request("/engine-health"))

    // ------------------------------------------------------------------ phone <-> TV remote

    private fun RemotePlayback.toJson() = JSONObject().put("url", url).put("title", title).put("uploader", uploader)
        .put("thumbnail", thumbnail ?: "").put("positionMs", positionMs).put("durationMs", durationMs).put("playing", playing)
        .put("queue", JSONArray(queue.map { (t, by) -> JSONObject().put("title", t).put("by", by ?: JSONObject.NULL) }))

    /** TV: registers itself and waits (up to ~25 s) for commands from a phone. */
    fun remotePoll(device: String, name: String, kind: String, state: RemotePlayback?, ip: String? = null,
                   supportsUpdate: Boolean = false): List<JSONObject> {
        val json = JSONObject().put("device", device).put("name", name).put("kind", kind)
            .put("state", state?.toJson() ?: JSONObject.NULL).put("ip", ip ?: JSONObject.NULL)
            .put("supportsUpdate", supportsUpdate)
        val arr = execute(request("/remote/poll").post(json.toString().toRequestBody("application/json".toMediaType())))
            .optJSONArray("commands") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun JSONObject.toPlayback(): RemotePlayback {
        val q = optJSONArray("queue") ?: JSONArray()
        return RemotePlayback(getString("url"), optString("title"), optString("uploader"),
            optString("thumbnail").takeIf { t -> t.isNotBlank() && t != "null" },
            optLong("positionMs"), optLong("durationMs"), optBoolean("playing"),
            (0 until q.length()).map { q.getJSONObject(it) }.map {
                it.optString("title") to it.optString("by").takeIf { b -> b.isNotBlank() && b != "null" }
            })
    }

    /** The devices online now ([kind]: "tv", "phone" or "all"), and TVs the server can open. */
    fun remoteDevices(kind: String = "tv"): List<RemoteDevice> {
        val builder = request("/remote/devices")
        val url = builder.build().url.newBuilder().addQueryParameter("kind", kind).build()
        val arr = execute(builder.url(url)).optJSONArray("devices") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { d ->
            RemoteDevice(d.getString("id"), d.optString("name", "TV"), d.optString("profile"),
                d.optJSONObject("nowPlaying")?.toPlayback(), d.optString("kind", "tv"),
                d.optBoolean("online", true), d.optBoolean("canWake"), d.optBoolean("supportsUpdate", false))
        }
    }

    /** Sends one command (404: the device went offline). True: the server is opening the TV app. */
    fun remoteCommand(command: JSONObject): Boolean =
        execute(request("/remote/command").post(command.toString().toRequestBody("application/json".toMediaType())))
            .optBoolean("waking")

    /** "Continue here?": this profile's last video on another device. */
    fun remoteLast(device: String): RemoteLast? {
        val builder = request("/remote/last")
        val url = builder.build().url.newBuilder().addQueryParameter("device", device).build()
        val last = execute(builder.url(url)).optJSONObject("last") ?: return null
        return RemoteLast(last.toPlayback(), last.optString("deviceName"), last.optString("kind", "tv"))
    }

    // ------------------------------------------------------------------ family profiles

    /**
     * The quality asked of the home server for its home copies: the device's limit, but at most
     * 720p away from home or when the link to home was too slow (lighter copy, starts at once).
     */
    fun mediaCap(): Int {
        val cap = Settings.maxHeight.takeIf { it > 0 } ?: Int.MAX_VALUE
        val away = Resolver.slowHome || HomeLink.atHome == false
        return if (away) minOf(cap, 720) else cap
    }

    /** The household's profiles and whether a parent PIN is set. */
    fun profiles(): Pair<List<FamilyProfile>, Boolean> {
        val json = execute(request("/profiles"))
        // The server's home Wi-Fi address: used while at home (faster than through Tailscale).
        json.optString("lan").takeIf { it.isNotBlank() && it != "null" && HomeNetworkDns.isPrivateIpv4(it) }?.let { lan ->
            if (lan != Settings.serverLanAddress) {
                Settings.serverLanAddress = lan
                HomeLink.reset()
            }
        }
        // The home's time zone: kids rules checked on this device follow home time.
        json.optString("timeZone").takeIf { it.isNotBlank() && it != "null" }?.let { Settings.homeTimeZone = it }
        OfflineProfileAccess.noteEpoch(json.optString("pinEpoch").takeIf { it.matches(Regex("[0-9a-f]{64}")) })
        val arr = json.optJSONArray("profiles") ?: JSONArray()
        return (0 until arr.length()).map { FamilyProfile.fromJson(arr.getJSONObject(it)) } to
            json.optBoolean("parentPinSet")
    }

    /** The newest app the home server holds for [which] ("phone"/"tv"), or null. */
    fun appUpdate(which: String): AppUpdate.Offer? {
        val builder = request("/app/update")
        val url = builder.build().url.newBuilder().addQueryParameter("which", which).build()
        val json = execute(builder.url(url))
        if (!json.optBoolean("available")) return null
        return AppUpdate.Offer(
            version = json.optString("version"), build = json.optLong("build"), size = json.optLong("size"),
            sha256 = json.optString("sha256").takeIf { it.length == 64 },
        )
    }

    /** Streams the update to [dest]; [onProgress] gets the bytes received so far. */
    fun downloadUpdate(which: String, dest: java.io.File, maxBytes: Long = Long.MAX_VALUE, onProgress: (Long) -> Unit) {
        val builder = request("/app/update/download")
        val url = builder.build().url.newBuilder().addQueryParameter("which", which).build()
        client.newBuilder().readTimeout(2, TimeUnit.MINUTES).build()
            .newCall(builder.url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                resp.body.byteStream().use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n.toLong() > maxBytes - total) throw IOException("Update exceeds expected size")
                            out.write(buf, 0, n)
                            total += n
                            onProgress(total)
                        }
                    }
                }
            }
    }

    /** [kind]: "blocked_search" (a refused search) or "ask" (Ask a parent). */
    data class KidAlert(val id: Int, val at: Long, val name: String, val text: String, val kind: String = "blocked_search",
                        val held: Int = 0, val channels: List<String> = emptyList())

    /** New kid alerts (refused searches) after [since], and the id to ask from next time. */
    fun kidAlerts(since: Int): Pair<List<KidAlert>, Int> {
        val builder = request("/kid-alerts")
        val url = builder.build().url.newBuilder().addQueryParameter("since", since.toString()).build()
        val o = execute(builder.url(url))
        val arr = o.optJSONArray("alerts") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            KidAlert(it.optInt("id"), it.optLong("at"), it.optString("name", "A kid"), it.optString("text"),
                it.optString("kind", "blocked_search"), it.optInt("held"),
                it.optJSONArray("channels")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty())
        } to o.optInt("last", since)
    }

    data class KidWeek(val name: String, val avatar: String?, val minutes: Int, val stars: Int, val topChannel: String?,
                       val themes: List<String> = emptyList(), val searches: Int = 0, val refused: Int = 0, val doubtful: Int = 0,
                       /** Searches with results near the line (shown with a note, held, hidden for a weak reason). */
                       val nearLine: Int = 0)

    /** Each kid's week (minutes, stars, top channel): the parents' Sunday notification. */
    fun weeklySummary(days: Int = 7): List<KidWeek> {
        val builder = request("/report/summary")
        val url = builder.build().url.newBuilder().addQueryParameter("days", days.toString()).build()
        val arr = execute(builder.url(url)).optJSONArray("kids") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { k ->
            KidWeek(
                name = k.optString("name"), avatar = k.optString("avatar").takeIf { it.isNotBlank() && it != "null" },
                minutes = k.optInt("minutes"), stars = k.optInt("stars"),
                topChannel = k.optString("topChannel").takeIf { it.isNotBlank() && it != "null" },
                themes = k.optJSONArray("themes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
                searches = k.optInt("searches"), refused = k.optInt("refused"), doubtful = k.optInt("doubtful"),
                nearLine = k.optInt("nearLine"),
            )
        }
    }

    /** Creates or updates a profile (needs the parent PIN once one is set). [pin]: new PIN to set. */
    fun saveFamilyProfile(profile: FamilyProfile, parentPin: String?, newPin: String? = null): FamilyProfile {
        val json = profile.toJson().apply { remove("hasPin") }
        if (newPin != null) json.put("pin", newPin)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val builder = request("/profiles").post(body)
        parentPin?.takeIf { p -> p.isNotEmpty() }?.let { builder.header("X-BipPlay-Parent-Pin", it) }
        val saved = FamilyProfile.fromJson(execute(builder))
        // A newly set PIN on this device can also open it offline. Verify against the current epoch.
        if (!newPin.isNullOrBlank()) runCatching { OfflineProfileAccess.verify(saved.id, newPin) }
        return saved
    }

    fun deleteFamilyProfile(id: String, parentPin: String?) {
        val builder = request("/profiles/$id").delete()
        parentPin?.takeIf { p -> p.isNotEmpty() }?.let { builder.header("X-BipPlay-Parent-Pin", it) }
        execute(builder)
    }

    /** True if [pin] opens profile [id] (its own PIN, or a parent PIN). */
    fun unlockProfile(id: String, pin: String): Boolean {
        val body = JSONObject().put("pin", pin).toString().toRequestBody("application/json".toMediaType())
        return execute(request("/profiles/$id/unlock").post(body)).optBoolean("ok")
    }

    data class PinUnlock(val ok: Boolean, val authority: String?, val epoch: String?)

    /** Opt-in response from new servers; older servers still work online. */
    fun profileUnlock(id: String, pin: String): PinUnlock {
        val body = JSONObject().put("pin", pin).toString().toRequestBody("application/json".toMediaType())
        val builder = request("/profiles/$id/unlock")
        val url = builder.build().url.newBuilder().addQueryParameter("offline", "true").build()
        val result = execute(builder.url(url).post(body), quick = true)
        return PinUnlock(result.optBoolean("ok"),
            result.optString("authority").takeIf { it in setOf("own", "parent") },
            result.optString("pinEpoch").takeIf { it.matches(Regex("[0-9a-f]{64}")) })
    }

    /** For kid profiles: allowed now? minutes left; reason when not allowed. */
    data class KidStatus(val allowed: Boolean, val reason: String?, val minutesLeft: Double?, val minutesUsed: Double? = null)

    fun kidStatus(): KidStatus {
        val j = execute(request("/kid-status"))
        return KidStatus(j.optBoolean("allowed", true), j.optString("reason").takeIf { it.isNotBlank() && it != "null" },
            if (j.isNull("minutesLeft")) null else j.optDouble("minutesLeft"),
            if (j.has("minutesUsed") && !j.isNull("minutesUsed")) j.optDouble("minutesUsed") else null)
    }

    fun feed(refresh: Boolean): PreparedFeed {
        val builder = request("/feed")
        val url = builder.build().url.newBuilder().addQueryParameter("refresh", refresh.toString()).build()
        val json = execute(builder.url(url))
        val arr = json.optJSONArray("items") ?: JSONArray()
        return PreparedFeed(
            generatedAt = json.optLong("generatedAt"),
            building = json.optBoolean("building"),
            items = (0 until arr.length()).map { arr.getJSONObject(it) }
                .map { it.toVideo() to it.optString("reason", "Suggested for you") },
            moods = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.has("mood") }.associate { it.getString("url") to it.getString("mood") },
            shelves = json.optJSONArray("shelves")?.let { s ->
                (0 until s.length()).map { s.getJSONObject(it) }.map { o ->
                    val u = o.optJSONArray("urls") ?: JSONArray()
                    MoodShelf(o.optString("id"), o.optString("title"), (0 until u.length()).map { u.getString(it) })
                }
            } ?: emptyList(),
            suggestions = json.optJSONArray("suggestions")?.let { s ->
                (0 until s.length()).map { s.getJSONObject(it) }.map { o ->
                    val ex = o.optJSONArray("examples") ?: JSONArray()
                    SuggestedInterest(
                        o.optString("label"), o.optString("query"),
                        (0 until ex.length()).map { ex.getString(it) },
                    )
                }.filter { it.label.isNotBlank() && it.query.isNotBlank() }
            } ?: emptyList(),
        )
    }

    /** "Continue" row: unfinished episodes to resume, next episodes of finished series. */
    fun continueWatching(): List<Pair<VideoItem, String>> {
        val arr = execute(request("/continue")).optJSONArray("results") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            val reason = it.optString("reason")
            val label = if (it.optString("episodeMatch") == "strong") reason
                else if (reason.startsWith("Next episode")) "Possible next episode · check source"
                else reason
            it.toVideo() to label
        }
    }

    data class EpisodeDecision(val series: Boolean, val confirmed: VideoItem?, val suggestion: VideoItem?)

    /** Only a server-confirmed channel/episode match can autoplay. Older servers may offer unverified matches. */
    fun episodeDecision(title: String, uploader: String, uploaderUrl: String? = null): EpisodeDecision {
        val builder = request("/next-episode")
        val url = builder.build().url.newBuilder().addQueryParameter("title", title.take(300))
            .addQueryParameter("uploader", uploader.take(150))
            .addQueryParameter("uploaderUrl", uploaderUrl.orEmpty().take(500)).build()
        val result = execute(builder.url(url))
        val candidate = result.optJSONObject("result")?.toVideo()
        val confirmed = result.optBoolean("series", false)
        return EpisodeDecision(confirmed || candidate != null, candidate.takeIf { confirmed },
            result.optJSONObject("suggestion")?.toVideo() ?: candidate.takeUnless { confirmed })
    }

    fun nextEpisode(title: String, uploader: String): VideoItem? = episodeDecision(title, uploader).confirmed

    fun sync(state: JSONObject): JSONObject {
        val body = state.toString().toRequestBody("application/json".toMediaType())
        return execute(request("/sync").post(body))
    }

    private fun JSONObject.str(name: String): String? =
        if (isNull(name)) null else optString(name).ifBlank { null }

    private fun JSONObject.toResolved(requestedUrl: String): Resolved {
        val streams = mutableListOf<AStream>()
        val arr = optJSONArray("streams") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val headers = mutableMapOf<String, String>()
            s.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.getString(k) } }
            // Home copies come as paths on this server (signed links): make them absolute.
            val raw = s.getString("url")
            val streamUrl = if (raw.startsWith("/")) Settings.serverUrl.toHttpUrl().resolve(raw)?.toString() ?: raw else raw
            streams += AStream(
                url = streamUrl,
                kind = when (s.optString("kind")) {
                    "audio" -> StreamKind.AUDIO
                    "video" -> StreamKind.VIDEO
                    else -> StreamKind.MUXED
                },
                height = s.optInt("height"),
                fps = s.optInt("fps"),
                codec = s.optString("codec"),
                container = s.optString("container"),
                bitrate = s.optInt("bitrate"),
                contentLength = s.optLong("contentLength", -1).takeIf { it > 0 } ?: -1,
                headers = headers,
                isOriginalAudio = s.optBoolean("isOriginalAudio", true),
                engine = Engine.SERVER,
            )
        }
        // If no track is flagged as original, treat them all as candidates.
        val anyOriginal = streams.any { it.kind == StreamKind.AUDIO && it.isOriginalAudio }
        val finalStreams = if (anyOriginal) streams else streams.map { it.copy(isOriginalAudio = true) }

        return Resolved(
            url = requestedUrl,
            title = optString("title"),
            uploader = optString("uploader"),
            uploaderUrl = str("uploaderUrl"),
            uploaderAvatar = null,
            uploaderSubscribers = optLong("subscribers", -1),
            thumbnail = str("thumbnail"),
            durationSec = optLong("durationSec"),
            views = optLong("views", -1),
            likes = optLong("likes", -1),
            uploadDate = str("uploadDate"),
            description = optString("description"),
            isLive = optBoolean("isLive"),
            hlsUrl = str("hlsUrl"),
            dashUrl = null,
            streams = finalStreams,
            related = emptyList(),
            engine = Engine.SERVER,
            ageLimit = optInt("ageLimit"),
        )
    }
}
