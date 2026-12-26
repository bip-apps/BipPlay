package app.bipplay.data

import android.content.Context
import java.io.IOException

/** Offline unlock is only for opening a profile, not authorizing settings, PIN resets or family changes. */
object OfflineProfileAccess {
    private lateinit var context: Context
    private const val PREFS = "offline_profile_auth"
    class Unavailable(message: String) : IOException(message)

    fun init(app: Context) { context = app.applicationContext }
    private val ready get() = ::context.isInitialized
    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun household(): String? =
        if (Settings.serverConfigured) OfflinePinProof.digest(Settings.serverUrl + "\u0000" + Settings.serverToken) else null
    private fun scope(household: String, id: String) = OfflinePinProof.digest("$household:$id")

    /** Revisions are not credentials. A new revision makes previous offline proofs unusable. */
    fun noteEpoch(epoch: String?) {
        val household = household() ?: return
        if (ready) prefs().edit().putString("epoch-$household", epoch.orEmpty()).commit()
    }

    private fun enroll(homeKey: String, id: String, pin: String, epoch: String) {
        if (!ready || homeKey != household()) return
        val scope = scope(homeKey, id)
        // A failed local enrollment must not make a valid online login fail.
        runCatching {
            SecureStore.putDurable(context, "profile-pin-$scope", OfflinePinProof.create(pin, scope, epoch, System.currentTimeMillis()))
        }
    }

    private fun unreachable(t: Throwable): Boolean {
        // Never use a cached PIN to override a certificate error, refused token, rate limit or wrong PIN.
        if (t is ServerClient.ServerException) return t.proxyUnavailable
        return OfflinePinProof.transportUnavailable(t)
    }

    /** Called on IO; online is authoritative. Only known connection failures can use the local proof. */
    fun verify(id: String, pin: String, parentOnly: Boolean = false): Boolean {
        val home = household() ?: throw Unavailable("No home server configured. Choose your local profile.")
        val target = if (parentOnly) "home" else id
        val reply = try { ServerClient.profileUnlock(target, pin) }
        catch (t: IOException) {
            if (!unreachable(t)) throw t
            return local(home, target, pin)
        }
        if (home != household()) throw Unavailable("Home server changed. Please try again.")
        noteEpoch(reply.epoch)
        if (!reply.ok) return false
        // Older servers return only ok. They can still unlock online but cannot enroll offline.
        val revision = reply.epoch
        val validAuthority = reply.authority == "parent" || (reply.authority == "own" && !parentOnly)
        if (revision != null && validAuthority) {
            enroll(home, target, pin, revision)
            if (reply.authority == "parent") enroll(home, "home", pin, revision)
        }
        // In a family with an established parent PIN, a child PIN is not a parent authorization.
        return !parentOnly || reply.authority == "parent" || reply.epoch == null ||
            (!Profiles.parentPinSet.value && reply.authority == null)
    }

    private fun local(home: String, target: String, pin: String): Boolean {
        if (!ready || home != household()) throw Unavailable("Home server unavailable. Connect once to enable offline PIN access.")
        val epoch = prefs().getString("epoch-$home", null).orEmpty()
        val verdicts = listOf(target, "home").distinct().map { id ->
            val scope = scope(home, id)
            OfflinePinProof.verify(SecureStore.get(context, "profile-pin-$scope"), pin, scope, epoch)
        }
        if (OfflinePinProof.Verdict.MATCH in verdicts) return true
        if (OfflinePinProof.Verdict.WRONG in verdicts) return false
        throw Unavailable("Home server unavailable. This device has no valid saved PIN for this profile. Connect once to enable offline access.")
    }
}
