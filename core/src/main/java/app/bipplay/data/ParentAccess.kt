package app.bipplay.data

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one door for everything parental (see [ParentPolicy]). A screen asks
 * `ParentAccess.ask(risk, "Changing Sam's bedtime needs a parent") { pin -> ... }`; the answer is
 * immediate when the policy allows it, otherwise [ui.ParentGateHost] shows the PIN pad (or the
 * fingerprint on a parent's phone). The PIN handed over is what the home server checks ("" = none).
 */
object ParentAccess {
    private const val PREFS = "parent_access"
    private const val STORED = "parent_pin"
    private lateinit var appContext: Context

    val session = TrustedSession()
    val rateLimit = PinRateLimit()

    class Request(
        val risk: ParentPolicy.Risk,
        /** One plain line: why a parent is needed. */
        val reason: String,
        val method: ParentPolicy.Method,
        /** Whose PIN opens it: "home" (a parent) or the current profile (leaving a kid's lock). */
        val checkProfile: String,
        val onAllowed: (String) -> Unit,
        val onCancel: () -> Unit,
        val profileOnly: Boolean = false,
        val parentOnly: Boolean = false,
    )

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(context: Context) {
        appContext = context.applicationContext
        rateLimit.restore(prefs().getInt("failures", 0), prefs().getLong("locked_until", 0))
        Profiles.whenSwitched { session.profileOpened(Profiles.isKid || Profiles.isGuest) }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(appContext, object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = session.screenOff()
            }, IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        (appContext as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: Activity) { if (started++ == 0) session.foreground() }
            override fun onActivityStopped(a: Activity) { if (--started <= 0) { started = 0; session.background() } }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    private val ready get() = ::appContext.isInitialized

    /** A TV (or anything without a touch screen to hold): a shared device, never a parent's phone. */
    val sharedDevice: Boolean
        get() = ready && appContext.getSystemService(android.app.UiModeManager::class.java)?.currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION

    /** Settings → Parents: "Ask for the PIN: Smart (recommended) / Always". */
    var mode: ParentPolicy.Mode
        get() = if (ready && prefs().getString("mode", "smart") == "always") ParentPolicy.Mode.ALWAYS else ParentPolicy.Mode.SMART
        set(v) { prefs().edit().putString("mode", if (v == ParentPolicy.Mode.ALWAYS) "always" else "smart").apply() }

    /** "This is a parent's phone": true only with the PIN kept (encrypted) on this phone. */
    val parentPhone: Boolean get() = ready && !sharedDevice && storedPin() != null

    var biometricWanted: Boolean
        get() = ready && prefs().getBoolean("biometric", true)
        set(v) { prefs().edit().putBoolean("biometric", v).apply() }

    private fun storedPin(): String? = if (ready) SecureStore.get(appContext, STORED)?.takeIf { it.isNotEmpty() } else null

    /** Turns "This is a parent's phone" on with a PIN the home server just accepted, or off (null). */
    fun setParentPhone(pin: String?) {
        if (!ready || sharedDevice) return
        SecureStore.put(appContext, STORED, pin)
        if (pin != null) session.start(pin)
    }

    /** Fingerprint, face or the phone's own screen lock, as Android reports it (API 30+: strong biometrics or the lock). */
    val biometricAvailable: Boolean
        get() {
            if (!ready || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            val bm = appContext.getSystemService(android.hardware.biometrics.BiometricManager::class.java) ?: return false
            val auth = android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
            return bm.canAuthenticate(auth) == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        }

    /** A strong fingerprint or face is enrolled (the screen lock alone doesn't count): for a kid's profile on a parent's phone. */
    val strongBiometricAvailable: Boolean
        get() {
            if (!ready || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            val bm = appContext.getSystemService(android.hardware.biometrics.BiometricManager::class.java) ?: return false
            return bm.canAuthenticate(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        }

    fun situation(): ParentPolicy.Situation {
        val me = Profiles.current.value
        val stored = storedPin() != null
        return ParentPolicy.Situation(
            pinSet = Profiles.parentPinSet.value,
            profileIsKid = me.isKid, profileIsGuest = me.isGuest,
            parentPhone = parentPhone, mode = mode, sessionActive = session.active,
            pinStored = stored, biometricWanted = biometricWanted, biometricAvailable = stored && biometricAvailable,
            strongBiometricAvailable = stored && (me.isKid || me.isGuest) && strongBiometricAvailable,
            sharedDevice = sharedDevice,
        )
    }

    /**
     * Runs [then] with the PIN to send ("" when no PIN is needed) once the policy is satisfied.
     * [checkProfile]: "home" checks a parent's PIN; a kid's lock screen passes the kid's id.
     */
    fun ask(
        risk: ParentPolicy.Risk,
        reason: String,
        checkProfile: String = "home",
        onCancel: () -> Unit = {},
        then: (String) -> Unit,
    ) {
        val s = situation()
        val d = ParentPolicy.decide(risk, s)
        // What was decided and why (never the PIN): "is the fingerprint used?" answers itself in logcat.
        android.util.Log.i("ParentAccess", "$risk -> $d (parentPhone=${s.parentPhone} stored=${s.pinStored} " +
            "bio=${s.biometricWanted}/${s.biometricAvailable}/${s.strongBiometricAvailable} session=${s.session} " +
            "kid=${s.profileIsKid} mode=${s.mode})")
        when (d) {
            ParentPolicy.Decision.Allow -> then((if (s.session) session.pin else null) ?: storedPin().takeIf { s.trusted } ?: "")
            is ParentPolicy.Decision.Ask -> _request.value = Request(risk, reason, d.method, checkProfile, then, onCancel)
        }
    }

    /** Opening an explicitly protected profile must ask, even before the server refreshes cached rules. */
    fun askProfile(id: String, reason: String, parentOnly: Boolean = false, then: () -> Unit) {
        val situation = situation()
        val method = if (situation.profileIsKid || situation.profileIsGuest) ParentPolicy.lentMethod(situation)
            else ParentPolicy.method(situation)
        _request.value = Request(ParentPolicy.Risk.HIGH, reason, method,
            if (parentOnly) "home" else id, { then() }, {}, profileOnly = true, parentOnly = parentOnly)
    }

    internal fun check(request: Request, pin: String): Boolean =
        if (request.profileOnly) OfflineProfileAccess.verify(request.checkProfile, pin, request.parentOnly)
        else ServerClient.unlockProfile(request.checkProfile, pin)

    /** A profile biometric releases the stored parent PIN only after the same online/offline checks. */
    internal fun checkedBiometric(request: Request): String? {
        val pin = storedPin() ?: return null
        return pin.takeIf { !request.profileOnly || check(request, pin) }
    }

    /** From the gate: a PIN the home server accepted (or the fingerprint, which releases the stored one). */
    internal fun granted(pin: String) {
        val r = _request.value ?: return
        _request.value = null
        rateLimit.succeeded(); saveLimit()
        // No session on a kid's or guest's profile: the next parental thing asks again.
        if (!r.profileOnly && !Profiles.isKid && !Profiles.isGuest && !sharedDevice) session.start(pin)
        r.onAllowed(pin)
    }

    internal fun grantedByBiometric() { storedPin()?.let(::granted) }

    internal fun cancelled() {
        val r = _request.value ?: return
        _request.value = null
        r.onCancel()
    }

    internal fun wrongPin() { rateLimit.failed(); saveLimit() }

    /**
     * After a PIN was changed or removed (call off the main thread): keep this phone's PIN only if the home
     * server still takes it as a parent PIN; else forget it (and the session). Unreachable: kept.
     * [noParentPinLeft]: the last parent PIN was removed (the server then takes any PIN): forget at once.
     */
    fun recheckStored(noParentPinLeft: Boolean = false) {
        val pin = storedPin() ?: return
        if (noParentPinLeft) { forget(); return }
        val ok = runCatching { ServerClient.unlockProfile("home", pin) }.getOrNull() ?: return
        if (!ok) forget()
    }

    /** The home server refused a PIN this device kept (it was changed elsewhere): ask again next time. */
    fun forget() {
        session.end()
        if (ready) SecureStore.put(appContext, STORED, null)
    }

    private fun saveLimit() {
        if (ready) prefs().edit().putInt("failures", rateLimit.failures).putLong("locked_until", rateLimit.lockedUntil).apply()
    }
}
