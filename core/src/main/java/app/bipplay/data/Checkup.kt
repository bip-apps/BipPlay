package app.bipplay.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Check everything" (owner, 2026-12-04: reliable, never stuck): one list in plain words, each line
 * green or with a "Fix it" that opens the right place. Built on [Diagnostics] (the engine tests),
 * plus the home server, updates, the parent PIN and crashes. [summarize] is plain Kotlin (unit-tested).
 */
object Checkup {
    enum class State { OK, WARN, PROBLEM, SKIPPED }

    /** Where "Fix it" goes. */
    enum class Fix { NONE, RETRY, SERVER, ENGINES, FAMILY, UPDATE, CRASH }

    data class Item(val emoji: String, val title: String, val state: State, val detail: String, val fix: Fix = Fix.NONE)

    /** What the server check found: null = no home server set up. */
    data class Server(val ok: Boolean, val detail: String)

    data class Facts(
        val internet: Boolean,
        val server: Server?,
        val diagnostics: List<Diagnostics.Check>,
        /** A newer version waiting on the home server (null = up to date, or can't tell). */
        val updateVersion: String? = null,
        val kidsWithoutParentPin: Boolean = false,
        val crashed: Boolean = false,
    )

    suspend fun run(): List<Item> = withContext(Dispatchers.IO) {
        val internet = runCatching { java.net.InetAddress.getByName("www.youtube.com"); true }.getOrDefault(false)
        val server = if (!Settings.serverConfigured) null else runCatching {
            val h = ServerClient.health()
            Server(h.startsWith("OK"), h)
        }.getOrElse { Server(false, it.message ?: "No answer") }
        val diag = if (internet) Diagnostics.run() else emptyList()
        runCatching { AppUpdate.check(force = true) }
        val kids = Profiles.all.value.any { it.isKid }
        summarize(Facts(
            internet = internet,
            server = server,
            diagnostics = diag,
            updateVersion = AppUpdate.offer.value?.version,
            kidsWithoutParentPin = kids && !Profiles.parentPinSet.value,
            crashed = CrashLog.last() != null,
        ))
    }

    fun summarize(f: Facts): List<Item> {
        val out = mutableListOf<Item>()
        if (!f.internet) {
            out += Item("📶", "Internet", State.PROBLEM,
                "This device isn't online. Check the Wi-Fi or mobile data, then check again.", Fix.RETRY)
        } else out += Item("📶", "Internet", State.OK, "Online")

        out += when {
            f.server == null -> Item("🏠", "Home server", State.SKIPPED,
                "Not set up. BipPlay works without it; it adds family profiles, kids rules and sync.", Fix.SERVER)
            f.server.ok -> Item("🏠", "Home server", State.OK, "Connected")
            else -> Item("🏠", "Home server", State.PROBLEM,
                "It didn't answer. It may be restarting: check again in a minute, or check its address.", Fix.SERVER)
        }

        if (f.internet) {
            val videos = f.diagnostics.filter { it.kind == Diagnostics.Kind.VIDEO && !it.skipped }
            val working = videos.count { it.ok }
            out += when {
                videos.isEmpty() -> Item("▶️", "Playing videos", State.PROBLEM,
                    "Every way of playing videos is turned off.", Fix.ENGINES)
                working == videos.size -> Item("▶️", "Playing videos", State.OK,
                    if (working == 1) "Works" else "Works (all $working ways)")
                working > 0 -> Item("▶️", "Playing videos", State.OK,
                    "Works: $working of ${videos.size} ways answer, BipPlay uses those by itself.")
                else -> Item("▶️", "Playing videos", State.PROBLEM,
                    "No way of playing videos answers right now. YouTube may be busy: check again in a few minutes.",
                    Fix.ENGINES)
            }
            val search = f.diagnostics.filter { it.kind == Diagnostics.Kind.SEARCH }
            if (search.isNotEmpty()) out += if (search.any { it.ok }) Item("🔍", "Search", State.OK, "Works")
                else Item("🔍", "Search", State.PROBLEM, "Search doesn't answer right now. Check again in a few minutes.", Fix.RETRY)
            val feed = f.diagnostics.filter { it.kind == Diagnostics.Kind.FEED }
            if (feed.isNotEmpty()) out += if (feed.all { it.ok }) Item("📺", "New videos from your channels", State.OK, "Works")
                else Item("📺", "New videos from your channels", State.WARN,
                    "Couldn't load right now; your feed may be a little late.", Fix.RETRY)
        }

        if (f.updateVersion != null) out += Item("⬆️", "Updates", State.WARN,
            "BipPlay ${f.updateVersion} is ready to install.", Fix.UPDATE)
        else if (f.server?.ok == true) out += Item("⬆️", "Updates", State.OK, "Up to date")

        if (f.kidsWithoutParentPin) out += Item("🔒", "Parent PIN", State.WARN,
            "There are kid profiles but no parent PIN: kids could change their own rules.", Fix.FAMILY)

        if (f.crashed) out += Item("💥", "Crashes", State.WARN,
            "BipPlay closed unexpectedly once. The report is below; you can share or delete it.", Fix.CRASH)
        return out
    }

    /** One line for the top of the list. */
    fun headline(items: List<Item>): String {
        val problems = items.count { it.state == State.PROBLEM }
        val warnings = items.count { it.state == State.WARN }
        return when {
            problems == 0 && warnings == 0 -> "Everything works ✓"
            problems == 0 -> if (warnings == 1) "Everything works. One thing to look at." else "Everything works. $warnings things to look at."
            problems == 1 -> "One thing needs fixing."
            else -> "$problems things need fixing."
        }
    }
}
