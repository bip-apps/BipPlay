package app.bipplay.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * A family invite (`bipplay://invite?c=<code>&s=<server>[&l=<home address>][&fp=<sha256>][&k=kid&n=<name>&a=<age>]`,
 * from the family page, or scanned from the QR code a parent's phone shows (Join a circle); the home
 * server builds the same link, `app_link`). `fp`: the certificate of a "Home Wi-Fi only" server,
 * pinned like in [Pairing].
 * BipPlay works at once without the home server; the invite is kept (encrypted) and tried when
 * the app opens, when the network changes and every ~15 minutes on Wi-Fi, until the phone reaches
 * the home server (home Wi-Fi or Tailscale). Then it gets the token, opens the invited profile
 * and forgets the invite. Invites work once, for 7 days.
 */
object FamilyInvite {
    private const val TAG = "FamilyInvite"
    private const val KEY = "family_invite"
    private lateinit var appContext: Context
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [kidName] / [kidAge]: an invite for a kid (the phone is a kid's phone from the start).
     * [friendOf]: a FRIEND invite (public app, circles: `&k=friend&n=<friend>&f=<who invites>`, or a typed
     * `fr-…` code): the phone gets its own friend key, never the family's token ([FriendCircles.join]).
     */
    data class Pending(val server: String, val code: String, val lan: String?,
                       val kidName: String? = null, val kidAge: Int? = null, val fingerprint: String? = null,
                       val friendOf: String? = null, val friendName: String? = null) {
        val forKid: Boolean get() = kidName != null
        val forFriend: Boolean get() = friendOf != null
        val host: String get() = runCatching { server.toHttpUrl().host }.getOrDefault(server)
        fun toJson(): String = JSONObject().put("s", server).put("c", code).put("l", lan ?: "")
            .put("kn", kidName ?: "").put("ka", kidAge ?: 0).put("fp", fingerprint ?: "").toString()
    }

    /** The kid's profile on this phone until it joins the family (then the real one replaces it). */
    const val WAITING_KID_ID = "invited-kid"

    /** The invite waiting for the home server (null = none). */
    val pending = MutableStateFlow<Pending?>(null)
    /** A scanned / opened / typed invite waiting for the user's OK ("Join the circle at …?"). */
    val offered = MutableStateFlow<Pending?>(null)
    /** "Joined the family as Lina" once it worked (shown once by the app). */
    val joined = MutableStateFlow<FamilyProfile?>(null)
    /** Why the last try didn't work, when it's not just "not at home" (expired, used…). */
    val problem = MutableStateFlow<String?>(null)

    fun init(context: Context) {
        appContext = context.applicationContext
        pending.value = SecureStore.get(appContext, KEY)?.let { raw ->
            runCatching {
                JSONObject(raw).let {
                    Pending(it.getString("s"), it.getString("c"), it.optString("l").ifBlank { null },
                        it.optString("kn").ifBlank { null }, it.optInt("ka").takeIf { a -> a in 3..17 },
                        CertPin.normalize(it.optString("fp")))
                }
            }.getOrNull()
        }
        if (pending.value != null) {
            schedule()
            tryNow()
        }
    }

    /** A friend invite's code (circles, public app): `fr-` and a long random part. */
    fun isFriendCode(code: String): Boolean = code.trim().startsWith("fr-")

    /** An invite code as typed (the `c=` of the link: 16 to 64 letters, digits, - and _). */
    fun looksLikeCode(text: String): Boolean =
        text.trim().let { c -> c.length in 16..64 && c.all { it.isLetterOrDigit() || it == '-' || it == '_' } }

    /**
     * [link] with this phone's pinned certificate for its server added (`&fp=`), when the home server
     * didn't add it itself (no BIPPLAY_TLS_FINGERPRINT) and this phone trusts that server by its pin.
     */
    fun withPin(link: String, pin: String?): String {
        val fp = CertPin.normalize(pin) ?: return link
        if (!link.startsWith("bipplay://invite", ignoreCase = true) || Regex("[?&]fp=").containsMatchIn(link)) return link
        return "$link&fp=$fp"
    }

    /** An opened link, or null if it isn't an invite. */
    fun parse(text: String?): Pending? {
        val raw = text?.trim().orEmpty()
        if (!raw.startsWith("bipplay://invite", ignoreCase = true)) return null
        val params = raw.substringAfter('?', "").split('&').mapNotNull { part ->
            val k = part.substringBefore('=', "")
            if (k.isEmpty()) null else k to java.net.URLDecoder.decode(part.substringAfter('='), "UTF-8")
        }.toMap()
        val server = params["s"]?.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()?.trimEnd('/') ?: return null
        val code = params["c"]?.takeIf(::looksLikeCode) ?: return null
        val kidName = params["n"]?.trim()?.take(40)?.takeIf { params["k"] == "kid" && it.isNotEmpty() }
            ?: if (params["k"] == "kid") "Kid" else null
        // A malformed fingerprint refuses the invite (never used silently without it).
        val fp = params["fp"]?.let { CertPin.normalize(it) ?: return null }
        if (params["k"] == "friend" || isFriendCode(code)) {
            return Pending(server, code, null, fingerprint = fp,
                friendOf = params["f"]?.trim()?.take(40)?.ifEmpty { null } ?: "A friend",
                friendName = params["n"]?.trim()?.take(40)?.ifEmpty { null })
        }
        return Pending(server, code, params["l"]?.takeIf(Pairing::isPrivateIpv4), kidName,
            params["a"]?.toIntOrNull()?.takeIf { it in 3..17 }, fp)
    }

    /**
     * Keeps the invite and tries it now (and later, until it works). A kid's invite makes this a
     * kid's phone at once: a kids profile with the safe channels for the kid's age (BipPlay picks),
     * locked (leaving it needs a parent PIN, checked by the home server), until it joins.
     */
    fun accept(invite: Pending) {
        keep(invite)
        tryNow()
    }

    /**
     * Join a circle (the user said OK): keeps the invite and tries it at once. True = joined (the
     * "Welcome" dialog shows the profile); false = refused ([problem] says why) or the server can't be
     * reached from here yet (kept, tried again by itself, like an opened invite).
     */
    suspend fun join(invite: Pending): Boolean {
        keep(invite)
        return attempt()
    }

    private fun keep(invite: Pending) {
        SecureStore.put(appContext, KEY, invite.toJson())
        pending.value = invite
        problem.value = null
        if (invite.forKid && !Settings.serverConfigured) {
            val kid = FamilyProfile(
                id = WAITING_KID_ID, name = invite.kidName ?: "Kid", kind = "kid",
                age = invite.kidAge ?: 7, color = "#FFB74D",
            )
            Profiles.replaceAll(Profiles.all.value.filter { it.id != WAITING_KID_ID } + kid)
            Profiles.switchTo(kid)
        }
        schedule()
    }

    fun forget() {
        SecureStore.put(appContext, KEY, null)
        pending.value = null
        problem.value = null
        appContext.getSystemService(JobScheduler::class.java)?.cancel(FamilyInviteJob.ID)
    }

    fun tryNow() {
        if (pending.value == null) return
        scope.launch { runCatching { attempt() } }
    }

    /** One try. True when joined (or nothing to do). */
    suspend fun attempt(): Boolean = mutex.withLock {
        val invite = pending.value ?: return@withLock true
        val result = withContext(Dispatchers.IO) { runCatching { redeem(invite) } }
        result.onSuccess { profile ->
            forget()
            Profiles.refresh()
            val target = Profiles.all.value.firstOrNull { it.id == profile?.id } ?: profile
            if (target != null) Profiles.switchTo(target)
            // The waiting kid's profile is replaced by the real one.
            Profiles.replaceAll(Profiles.all.value.filter { it.id != WAITING_KID_ID })
            joined.value = target ?: FamilyProfile.HOME
            SyncManager.schedule(delayMs = 1_000)
            Log.i(TAG, "joined the family server")
            return@withLock true
        }
        val e = result.exceptionOrNull()
        if (e is Refused) {
            forget()
            problem.value = e.message
        }
        Log.i(TAG, "not joined yet: ${e?.message}")
        false
    }

    private class Refused(message: String) : IOException(message)

    /** Trades the code for the token (home address first when given, like pairing). */
    private fun redeem(invite: Pending): FamilyProfile? {
        val base = invite.server.toHttpUrl()
        // The invite's pinned certificate for its server (if any); other hosts keep their stored pins.
        val pinFor = { host: String ->
            if (invite.fingerprint != null && host.equals(base.host, ignoreCase = true)) invite.fingerprint else Settings.pinFor(host)
        }
        val client = CertPin.secure(Http.client.newBuilder(), pinFor)
            .connectTimeout(6, TimeUnit.SECONDS)
            .dns { host ->
                val system = runCatching { okhttp3.Dns.SYSTEM.lookup(host) }
                if (invite.lan != null && host.equals(base.host, ignoreCase = true) && HomeLink.reachable(invite.lan)) {
                    listOf(InetAddress.getByName(invite.lan)) + system.getOrDefault(emptyList())
                } else system.getOrThrow()
            }
            .build()
        val body = JSONObject().put("code", invite.code).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(base.newBuilder().encodedPath("/invites/redeem").build()).post(body).build()
        val json = client.newCall(request).execute().use { resp ->
            val text = resp.body.string()
            when {
                resp.isSuccessful -> JSONObject(text)
                resp.code == 403 -> throw Refused(runCatching { JSONObject(text).optString("detail") }.getOrNull()
                    ?.ifBlank { null } ?: "This invite is used or expired. Ask for a new one.")
                else -> throw IOException("Server error ${resp.code}")
            }
        }
        val token = json.optString("token")
        if (token.length < 24) throw IOException("The server sent no token")
        Settings.serverUrl = invite.server
        Settings.serverToken = token
        if (invite.fingerprint != null || Settings.pinFor(base.host) == null) Settings.setServerPin(base.host, invite.fingerprint)
        (json.optString("lan").takeIf { it.isNotBlank() && it != "null" } ?: invite.lan)?.let { Settings.serverLanAddress = it }
        return json.optJSONObject("profile")?.let { FamilyProfile.fromJson(it) }
    }

    /** Every ~15 minutes on Wi-Fi until joined (scheduled again each time the app starts). */
    private fun schedule() {
        val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(FamilyInviteJob.ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(FamilyInviteJob.ID, ComponentName(appContext, FamilyInviteJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPeriodic(15 * 60 * 1000L)
                .build(),
        )
    }
}

class FamilyInviteJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            runCatching { FamilyInvite.attempt() }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        const val ID = 4211
    }
}
