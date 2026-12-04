package app.bipplay.data

import android.content.Context

/**
 * Continue watching (owner, 2026-12-03): where a video starts again, the "Continue from 12:34" line,
 * and which videos belong on the "Continue watching" shelf. Plain Kotlin, unit-tested.
 */
object ResumeRules {
    /** Not worth resuming before this. */
    const val MIN_MS = 10_000L
    /** Nearly finished: start over instead. */
    const val END_MARGIN_MS = 15_000L

    /** Where to resume, or 0 (just started, nearly finished, or unknown). */
    fun position(positionMs: Long, durationMs: Long): Long =
        if (positionMs > MIN_MS && (durationMs <= 0 || positionMs < durationMs - END_MARGIN_MS)) positionMs else 0L

    /** "12:34" or "1:02:03". */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** The shelf: started, not finished, newest first. */
    fun shelf(history: List<HistoryEntry>, limit: Int = 12): List<HistoryEntry> =
        history.filter { position(it.positionMs, it.durationMs) > 0 }.sortedByDescending { it.watchedAt }.take(limit)
}

/**
 * After a crash BipPlay opens where you were, except when it crashed twice within a minute: then it
 * starts fresh (the Feed, nothing restored), so a page that crashes can't trap you in a loop.
 */
object CrashGuard {
    const val WINDOW_MS = 60_000L
    private const val PREFS = "crash_guard"

    /** True when the last two crashes ([times], newest last) came within [WINDOW_MS] and recently. */
    fun startFresh(times: List<Long>, now: Long): Boolean {
        if (times.size < 2) return false
        val last = times[times.size - 1]
        val before = times[times.size - 2]
        return last - before in 0..WINDOW_MS && now - last in 0..(5 * WINDOW_MS)
    }

    /** Keeps the last few crash times (newest last). */
    fun add(times: List<Long>, now: Long): List<Long> = (times + now).takeLast(3)

    // ---------------------------------------------------------------- on the device

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun times(context: Context): List<Long> =
        prefs(context).getString("times", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    /** Called from the crash handler: written at once (the process is about to end). */
    fun recordCrash(context: Context, now: Long = System.currentTimeMillis()) {
        prefs(context).edit().putString("times", add(times(context), now).joinToString(",")).commit()
    }

    /** Decided once per start: restore where you were? */
    @Volatile var freshStart: Boolean = false
        private set

    fun decide(context: Context, now: Long = System.currentTimeMillis()) {
        freshStart = startFresh(times(context), now)
        if (freshStart) prefs(context).edit().remove("times").apply()
    }
}

/**
 * Where you were (owner, 2026-12-03): the open tab and how far each tab's list was scrolled, kept on
 * this device so a restart (or a crash) opens there again. Nothing personal: tab names and numbers.
 */
object NavMemory {
    private const val PREFS = "nav_memory"
    private lateinit var appContext: Context
    private val tabs = setOf("feed", "search", "subs", "library")

    fun init(context: Context) {
        appContext = context.applicationContext
        CrashGuard.decide(appContext)
        // A loop of crashes: forget where we were, start on the Feed.
        if (CrashGuard.freshStart) prefs().edit().clear().apply()
    }

    private fun prefs() = appContext.getSharedPreferences(Profiles.scoped(PREFS), Context.MODE_PRIVATE)
    private val ready get() = ::appContext.isInitialized && !Profiles.isGuest

    /** The tab to open at start ("feed" when unknown). */
    var tab: String
        get() = if (ready) prefs().getString("tab", "feed")?.takeIf { it in tabs } ?: "feed" else "feed"
        set(v) { if (ready && v in tabs) prefs().edit().putString("tab", v).apply() }

    fun scroll(key: String): Pair<Int, Int> =
        if (ready) prefs().getInt("$key.i", 0) to prefs().getInt("$key.o", 0) else 0 to 0

    fun saveScroll(key: String, index: Int, offset: Int) {
        if (ready) prefs().edit().putInt("$key.i", index).putInt("$key.o", offset).apply()
    }
}
