package app.bipplay.data

/**
 * When BipPlay asks for the parent PIN (owner, 2026-12-03: "make the app smart enough to understand
 * when it is required"). Plain Kotlin, unit-tested; the screens go through [ParentAccess].
 *
 * - LOW (view the family report, block something for kids, add a safe channel for a kid from a
 *   parent's own profile): no question on a parent's phone with a grown-up's profile open.
 * - MEDIUM (a kid's level, daily time or bedtime, approving what a kid asked for, the family page):
 *   once per trusted session (10 minutes, ended by screen off, 5 minutes away, or a kid's profile).
 * - HIGH (kids mode off, a kid's limits removed, delete a profile, change or remove a PIN, invites,
 *   friends and Others sharing, connecting another device, "Ask for the PIN" itself): always.
 * Kid and Guest profiles, shared devices (TVs) and "Always" mode: asked every time something
 * parental is done, no session. On a kid's own phone or a TV: the PIN typed, never a fingerprint (it
 * would be the kid's own). On a parent's phone lent to a kid (owner, 2026-12-04): the parent's
 * fingerprint or face also works ([Method.FINGERPRINT]: strong biometrics only, never the phone's
 * screen lock, which a kid may know).
 */
object ParentPolicy {
    enum class Risk { LOW, MEDIUM, HIGH }
    enum class Mode { SMART, ALWAYS }
    /** BIOMETRIC: fingerprint, face or the phone's screen lock. FINGERPRINT: strong fingerprint/face only. */
    enum class Method { PIN, BIOMETRIC, FINGERPRINT }

    sealed interface Decision {
        /** Go ahead: the PIN this device already holds (the session's, or the parent's phone's) is used. */
        data object Allow : Decision
        /** Ask: [method] first (PIN typing always remains possible). */
        data class Ask(val method: Method) : Decision
    }

    data class Situation(
        /** The family has a parent PIN at all (else nothing to ask, as before). */
        val pinSet: Boolean,
        val profileIsKid: Boolean,
        val profileIsGuest: Boolean,
        /** "This is a parent's phone" (set once, with the PIN). Never on a TV. */
        val parentPhone: Boolean,
        val mode: Mode,
        val sessionActive: Boolean,
        /** The parent's phone holds the PIN (encrypted), so it can be sent without typing. */
        val pinStored: Boolean,
        val biometricWanted: Boolean,
        val biometricAvailable: Boolean,
        /** A strong fingerprint or face is enrolled (not just a screen lock). */
        val strongBiometricAvailable: Boolean = false,
        /** A TV or another device the whole family uses: no trusted session, no parent's phone. */
        val sharedDevice: Boolean = false,
    ) {
        /** A grown-up's own profile on a parent's own phone. */
        val trusted: Boolean get() = parentPhone && !sharedDevice && !profileIsKid && !profileIsGuest
        /** A session only counts on a device that isn't shared. */
        val session: Boolean get() = sessionActive && !sharedDevice
    }

    fun decide(risk: Risk, s: Situation): Decision {
        // A kid's or a guest's profile: always the PIN (also when no PIN is set: the old behaviour).
        if (s.profileIsKid || s.profileIsGuest) return Decision.Ask(lentMethod(s))
        if (!s.pinSet) return Decision.Allow
        val ask = Decision.Ask(method(s))
        if (s.mode == Mode.ALWAYS) return ask
        return when (risk) {
            Risk.LOW -> if ((s.trusted && s.pinStored) || s.session) Decision.Allow else ask
            Risk.MEDIUM -> if (s.session) Decision.Allow else ask
            Risk.HIGH -> ask
        }
    }

    /**
     * A kid's or guest's profile open on a parent's phone that holds the PIN: the parent's own strong
     * fingerprint or face (never the screen lock); anywhere else the PIN.
     */
    fun lentMethod(s: Situation): Method =
        if (s.parentPhone && !s.sharedDevice && s.pinStored && s.biometricWanted && s.strongBiometricAvailable)
            Method.FINGERPRINT else Method.PIN

    /** Fingerprint / face (or the phone's own lock) only for a grown-up on a parent's phone that holds the PIN. */
    fun method(s: Situation): Method =
        if (s.trusted && s.pinStored && s.biometricWanted && s.biometricAvailable) Method.BIOMETRIC else Method.PIN

    /**
     * A profile edit's risk: kids mode off, a limit removed or a PIN changed = HIGH; a kid's level,
     * time, bedtime or channels changed = MEDIUM; the rest (name, colour, picture) = LOW.
     */
    fun profileChange(before: FamilyProfile, after: FamilyProfile, newPin: Boolean): Risk {
        val isNew = before.id.isEmpty()
        if (newPin) return Risk.HIGH
        if (!isNew && before.isKid && !after.isKid) return Risk.HIGH
        if (!isNew && before.isKid) {
            if (before.dailyMinutes > 0 && after.dailyMinutes == 0) return Risk.HIGH
            if (before.bedtimeFrom != null && after.bedtimeFrom == null) return Risk.HIGH
        }
        if (after.isKid && (before.level != after.level || before.dailyMinutes != after.dailyMinutes ||
                before.bedtimeFrom != after.bedtimeFrom || before.bedtimeTo != after.bedtimeTo || before.age != after.age ||
                before.allowedChannels != after.allowedChannels || before.suggestions != after.suggestions ||
                before.blockedPicks != after.blockedPicks || isNew)) return Risk.MEDIUM
        return Risk.LOW
    }
}

/**
 * A trusted session: after a right PIN (or fingerprint) no new question for [LENGTH_MS] on this device,
 * unless the screen goes off, the app stays in the background more than [AWAY_MS], or a kid's
 * (or a guest's) profile opens. The PIN is kept in memory only, for the home server's checks.
 */
class TrustedSession(private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val LENGTH_MS = 10 * 60_000L
        const val AWAY_MS = 5 * 60_000L
    }

    private var startedAt = -1L
    private var backgroundSince = -1L
    var pin: String? = null
        private set

    val active: Boolean
        get() {
            if (startedAt < 0) return false
            if (clock() - startedAt > LENGTH_MS) { end(); return false }
            return true
        }

    fun start(pin: String?) { startedAt = clock(); this.pin = pin; backgroundSince = -1 }
    fun end() { startedAt = -1; pin = null; backgroundSince = -1 }
    fun screenOff() = end()
    fun background() { if (backgroundSince < 0) backgroundSince = clock() }
    fun foreground() {
        if (backgroundSince >= 0 && clock() - backgroundSince > AWAY_MS) end()
        backgroundSince = -1
    }
    fun profileOpened(kidOrGuest: Boolean) { if (kidOrGuest) end() }
}

/**
 * Wrong PINs: 5 tries, then a 1 minute wait, doubling with each further wrong try (at most 1 hour).
 * A right PIN starts again from zero. The home server keeps its own slow-down too.
 */
class PinRateLimit(private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val FREE_TRIES = 5
        const val FIRST_WAIT_MS = 60_000L
        const val MAX_WAIT_MS = 60 * 60_000L
    }

    var failures = 0
        private set
    var lockedUntil = 0L
        private set

    fun restore(failures: Int, lockedUntil: Long) { this.failures = failures.coerceAtLeast(0); this.lockedUntil = lockedUntil }

    /** How long to wait before the next try (0 = try now). */
    fun waitMs(): Long = (lockedUntil - clock()).coerceAtLeast(0)

    fun failed() {
        failures++
        if (failures >= FREE_TRIES) {
            val wait = (FIRST_WAIT_MS shl (failures - FREE_TRIES).coerceAtMost(10)).coerceAtMost(MAX_WAIT_MS)
            lockedUntil = clock() + wait
        }
    }

    fun succeeded() { failures = 0; lockedUntil = 0 }

    /** "Too many tries. Try again in 2 min." */
    fun message(): String? {
        val w = waitMs()
        if (w <= 0) return null
        val min = (w + 59_999) / 60_000
        return if (w < 60_000) "Too many tries. Try again in ${(w + 999) / 1000} s." else "Too many tries. Try again in $min min."
    }
}
