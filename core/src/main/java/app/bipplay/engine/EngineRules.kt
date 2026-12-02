package app.bipplay.engine

import android.content.Context
import android.util.Log
import app.bipplay.data.Defaults
import app.bipplay.data.EngineStats
import app.bipplay.data.Http
import app.bipplay.data.ServerClient
import app.bipplay.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The engine rules in use on this device (Android glue around [RulePacks]).
 *
 * - Built-in rules always work; a signed pack replaces them only after every check passed (signature,
 *   newer sequence, dates), and the last good one is kept. An expired pack falls back to built in.
 * - Checked at most once a day, in the background: from the family's home server when one is set up
 *   (it checked the pack too; this device checks again), else, in the public build only and if allowed
 *   in Settings, from a static file on GitHub ([RulePacks.GITHUB_URL]). The family build never asks
 *   GitHub ([Defaults.RULES_FROM_GITHUB]).
 */
object EngineRules {
    private const val TAG = "EngineRules"
    private const val PREFS = "engine_rules"
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checking = AtomicBoolean(false)

    @Volatile private var pack: RulePack = RulePacks.builtIn
    @Volatile private var problem: PackProblem? = null

    private val prefs get() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(context: Context) {
        appContext = context.applicationContext
        val stored = prefs.getString("pack", null)
        val floor = prefs.getLong("sequence", 0)
        problem = prefs.getString("problem", null)?.let { p -> PackProblem.entries.firstOrNull { it.name == p } }
        if (stored != null) {
            // Checked again on every start (never trust storage blindly); same sequence allowed.
            when (val c = RulePacks.check(stored, System.currentTimeMillis(), floor, allowSame = true)) {
                is PackCheck.Accepted -> pack = c.pack
                is PackCheck.Rejected -> Log.i(TAG, "Stored engine rules not used: ${c.detail}")
            }
        }
        apply(pack)
    }

    /** The rules in use now (built in once a pack has expired). */
    fun current(now: Long = System.currentTimeMillis()): RulePack =
        pack.takeIf { it.expiresMs > now } ?: RulePacks.builtIn

    /** May this build ask GitHub? Public build: yes, unless turned off in Settings. Family build: never. */
    val githubAllowed: Boolean get() = Defaults.RULES_FROM_GITHUB && Settings.engineRulesOnline

    private fun source(): String? = when {
        Settings.serverConfigured -> "your home server"
        githubAllowed -> "GitHub"
        else -> null
    }

    /** Settings → Video engines, in plain words. */
    fun status(now: Long = System.currentTimeMillis()): String {
        if (!::appContext.isInitialized) return "Engine rules: built into this app"
        val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
        return RuleWords.status(current(now), prefs.getLong("ok_at", 0), problem, source(), now) { fmt.format(Date(it)) }
    }

    /** Starts a check if a day has passed since the last one. Never blocks. */
    fun refreshInBackground() {
        if (!::appContext.isInitialized || source() == null) return
        if (System.currentTimeMillis() - prefs.getLong("check_at", 0) < DAY_MS) return
        if (!checking.compareAndSet(false, true)) return
        scope.launch {
            try {
                refreshNow()
            } finally {
                checking.set(false)
            }
        }
    }

    private fun refreshNow() {
        val now = System.currentTimeMillis()
        prefs.edit().putLong("check_at", now).apply() // at most once a day, whatever the outcome
        // With a home server: only the home server (never GitHub, even when it can't be reached).
        val fetchers = buildList<() -> String?> {
            if (Settings.serverConfigured) add(::fromServer)
            else if (githubAllowed) add(::fromGitHub)
        }
        for (fetch in fetchers) {
            val text = try {
                fetch()
            } catch (e: Exception) {
                Log.i(TAG, "Engine rules check failed: ${e.message}")
                continue
            }
            prefs.edit().putLong("ok_at", now).apply()
            if (text == null) return setProblem(null) // nothing published yet: built in or current stays
            when (val c = RulePacks.check(text, now, maxOf(pack.sequence, prefs.getLong("sequence", 0)))) {
                is PackCheck.Accepted -> {
                    pack = c.pack
                    prefs.edit().putString("pack", text).putLong("sequence", c.pack.sequence).apply()
                    setProblem(null)
                    apply(c.pack)
                    Log.i(TAG, "Engine rules updated (sequence ${c.pack.sequence})")
                }
                is PackCheck.Rejected -> {
                    setProblem(c.problem.takeIf { it != PackProblem.NOT_NEWER })
                    if (c.problem != PackProblem.NOT_NEWER) Log.w(TAG, "Engine rules refused: ${c.detail}")
                }
            }
            return
        }
    }

    private fun setProblem(p: PackProblem?) {
        problem = p
        prefs.edit().putString("problem", p?.name).apply()
    }

    private fun apply(p: RulePack) {
        BipPlayEngine.applyRules(p)
        EngineStats.waysFor(p)
    }

    /** The home server's copy (it verified it; checked again here). null = it has none. */
    private fun fromServer(): String? = ServerClient.rulePack()

    /** The public file on GitHub (like any download: GitHub sees this device's IP address). null = none. */
    private fun fromGitHub(): String? {
        val req = Request.Builder().url(RulePacks.GITHUB_URL).header("User-Agent", "BipPlay").build()
        Http.client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body.source()
            if (body.request(SafeBounds.MAX_PACK_BYTES + 1L)) throw IOException("pack too large")
            return body.readUtf8()
        }
    }
}
