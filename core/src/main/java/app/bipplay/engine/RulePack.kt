package app.bipplay.engine

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64

/**
 * Engine rules ("rule packs") for the BipPlay engine: a small, signed JSON file of DATA ONLY that says
 * which InnerTube "ways in" the engine may use (an app identity: client name, version, user agent, a few
 * context fields), which formats it accepts (only plain links: [Accept]), politeness numbers (clamped
 * here to [SafeBounds]) and a kill switch per way. Never code, scripts, URLs to run or patterns to
 * execute: a pack can only choose among things this code already does. See docs/ENGINES.md.
 *
 * Envelope: `{"format":1,"payload":"<base64 of the payload JSON bytes>","signature":"<base64 Ed25519>"}`;
 * the signature covers the payload's exact bytes. Plain Kotlin (+ org.json), unit-tested.
 */

/** Which answers a way in may use. Both are plain HTTPS links; nothing is ever descrambled. */
enum class Accept {
    /** Formats that come with a plain `url` (never `signatureCipher`, never DRM). */
    DIRECT,

    /** The HLS manifest (`hlsManifestUrl`). */
    HLS,
}

/** One way in: the app identity the engine asks as, and what it accepts. */
data class WayIn(
    val id: String,
    val label: String,
    val profile: ClientProfile,
    val accept: Set<Accept>,
    val enabled: Boolean = true,
    /** A public, static InnerTube key when the identity needs one; usually none. */
    val apiKey: String? = null,
)

/** Hard limits compiled into the app: a pack can only make the engine MORE polite, never less. */
object SafeBounds {
    const val MIN_GAP_MS = 250L          // never closer together than the built-in spacing
    const val MAX_GAP_MS = 10_000L
    const val MAX_PARALLEL = 2           // never more than two requests at a time
    const val MAX_WAYS_PER_VIDEO = 3     // ways tried for one video, at most
    const val MAX_TRIP_AFTER = 10
    const val MIN_REST_MINUTES = 1
    const val MAX_REST_MINUTES = 360
    const val MAX_WAYS = 8
    const val MAX_PACK_BYTES = 64 * 1024
    const val MAX_VALIDITY_DAYS = 400L
    /** A pack "issued" further in the future than this (clock skew) is refused. */
    const val CLOCK_SKEW_MS = 24 * 60 * 60 * 1000L
}

/** Politeness from a pack, always within [SafeBounds] (see [clamped]). */
data class PackPoliteness(
    val minGapMs: Long = SafeBounds.MIN_GAP_MS,
    val maxParallel: Int = SafeBounds.MAX_PARALLEL,
    val maxWaysPerVideo: Int = 2,
    val wayTripAfter: Int = 3,
    val wayRestMinutes: Int = 10,
) {
    fun clamped() = PackPoliteness(
        minGapMs = minGapMs.coerceIn(SafeBounds.MIN_GAP_MS, SafeBounds.MAX_GAP_MS),
        maxParallel = maxParallel.coerceIn(1, SafeBounds.MAX_PARALLEL),
        maxWaysPerVideo = maxWaysPerVideo.coerceIn(1, SafeBounds.MAX_WAYS_PER_VIDEO),
        wayTripAfter = wayTripAfter.coerceIn(1, SafeBounds.MAX_TRIP_AFTER),
        wayRestMinutes = wayRestMinutes.coerceIn(SafeBounds.MIN_REST_MINUTES, SafeBounds.MAX_REST_MINUTES),
    )
}

/** A checked pack. [sequence] 0 = the rules built into this app. */
data class RulePack(
    val sequence: Long,
    val issuedMs: Long,
    val expiresMs: Long,
    val ways: List<WayIn>,
    val politeness: PackPoliteness,
) {
    val builtIn: Boolean get() = sequence == 0L
}

/** Why a pack was not used. */
enum class PackProblem {
    TOO_LARGE, MALFORMED, WRONG_FORMAT, BAD_SIGNATURE,
    /** Not newer than the pack already used (no rollback). */
    NOT_NEWER,
    EXPIRED, NOT_YET_VALID,
}

sealed interface PackCheck {
    data class Accepted(val pack: RulePack) : PackCheck
    data class Rejected(val problem: PackProblem, val detail: String) : PackCheck
}

object RulePacks {
    const val FORMAT = 1

    /**
     * The PUBLIC half of the rules signing key (Ed25519, raw, hex). The private half never leaves the
     * owner's signing folder (tools/make_rule_pack.py). The home server checks with the same key.
     */
    const val SIGNER_HEX = "bd968599d3ee615416ea8b8614fe84bdbd7d251a4ae208d3f77ed1cf37fa74f5"

    /** Where the public build looks once a day when no home server answers (a static file). */
    const val GITHUB_URL = "https://raw.githubusercontent.com/bip-apps/BipPlay/rules/pack.json"

    /** The rules built into this app: they always work, with no pack at all. */
    val builtIn = RulePack(
        sequence = 0,
        issuedMs = 0,
        expiresMs = Long.MAX_VALUE,
        ways = listOf(
            WayIn("visionos", "Apple Vision Pro app", BuiltInClients.visionos, setOf(Accept.DIRECT, Accept.HLS)),
            WayIn("android_vr", "Quest app (HLS)", BuiltInClients.androidVr, setOf(Accept.HLS)),
        ),
        politeness = PackPoliteness(),
    )

    private val ID = Regex("^[a-z0-9_]{2,32}$")
    private val CLIENT_NAME = Regex("^[A-Z0-9_]{2,40}$")
    private val VERSION = Regex("^[0-9][0-9.]{0,29}$")
    private val CLIENT_ID = Regex("^[0-9]{1,4}$")
    private val API = Regex("^[A-Za-z0-9_-]{20,60}$")
    private val PRINTABLE = Regex("^[\\x20-\\x7e]{1,300}$")
    private val WAY_FIELDS = setOf("id", "label", "clientName", "clientVersion", "clientId", "userAgent", "apiKey",
        "context", "accept", "enabled")

    /**
     * Checks a downloaded pack: size, format, signature (over the exact payload bytes), sequence (must be
     * above [lastSequence], or equal when [allowSame], e.g. re-reading the stored pack), dates.
     */
    fun check(
        text: String,
        now: Long,
        lastSequence: Long,
        allowSame: Boolean = false,
        signer: ByteArray = Ed25519.hex(SIGNER_HEX),
    ): PackCheck {
        if (text.length > SafeBounds.MAX_PACK_BYTES) return PackCheck.Rejected(PackProblem.TOO_LARGE, "pack too large")
        val payloadBytes: ByteArray
        val payload: JSONObject
        try {
            val env = JSONObject(text)
            if (env.optInt("format", -1) != FORMAT) return PackCheck.Rejected(PackProblem.WRONG_FORMAT, "unknown format")
            payloadBytes = Base64.getDecoder().decode(env.getString("payload"))
            val sig = Base64.getDecoder().decode(env.getString("signature"))
            if (!Ed25519.verify(signer, payloadBytes, sig)) {
                return PackCheck.Rejected(PackProblem.BAD_SIGNATURE, "signature does not match")
            }
            payload = JSONObject(String(payloadBytes, Charsets.UTF_8))
        } catch (e: Exception) {
            return PackCheck.Rejected(PackProblem.MALFORMED, e.message?.take(80) ?: "unreadable")
        }
        // Signed from here on: still checked field by field (data only, within bounds).
        if (payload.optInt("format", -1) != FORMAT) return PackCheck.Rejected(PackProblem.WRONG_FORMAT, "unknown format")
        val pack = try {
            parsePayload(payload)
        } catch (e: Exception) {
            return PackCheck.Rejected(PackProblem.MALFORMED, e.message?.take(80) ?: "bad fields")
        }
        if (pack.sequence < lastSequence || (pack.sequence == lastSequence && !allowSame)) {
            return PackCheck.Rejected(PackProblem.NOT_NEWER, "sequence ${pack.sequence} is not newer than $lastSequence")
        }
        if (pack.expiresMs <= now) return PackCheck.Rejected(PackProblem.EXPIRED, "expired")
        if (pack.issuedMs > now + SafeBounds.CLOCK_SKEW_MS) return PackCheck.Rejected(PackProblem.NOT_YET_VALID, "issued in the future")
        return PackCheck.Accepted(pack)
    }

    private fun parsePayload(p: JSONObject): RulePack {
        val sequence = p.getLong("sequence")
        require(sequence > 0) { "sequence must be positive" }
        val issued = time(p.getString("issued"))
        val expires = time(p.getString("expires"))
        require(expires > issued) { "expires before issued" }
        require(expires - issued <= SafeBounds.MAX_VALIDITY_DAYS * 24 * 3600_000L) { "valid for too long" }
        val pol = p.optJSONObject("politeness") ?: JSONObject()
        val d = PackPoliteness()
        val politeness = PackPoliteness(
            minGapMs = pol.optLong("minGapMs", d.minGapMs),
            maxParallel = pol.optInt("maxParallel", d.maxParallel),
            maxWaysPerVideo = pol.optInt("maxWaysPerVideo", d.maxWaysPerVideo),
            wayTripAfter = pol.optInt("wayTripAfter", d.wayTripAfter),
            wayRestMinutes = pol.optInt("wayRestMinutes", d.wayRestMinutes),
        ).clamped()
        val arr: JSONArray = p.getJSONArray("ways")
        require(arr.length() in 1..SafeBounds.MAX_WAYS) { "1 to ${SafeBounds.MAX_WAYS} ways in" }
        val ways = (0 until arr.length()).map { parseWay(arr.getJSONObject(it)) }
        require(ways.map { it.id }.toSet().size == ways.size) { "way ids must be unique" }
        return RulePack(sequence, issued, expires, ways, politeness)
    }

    private fun parseWay(w: JSONObject): WayIn {
        val unknown = w.keys().asSequence().filter { it !in WAY_FIELDS }.toList()
        require(unknown.isEmpty()) { "unknown way fields $unknown" }
        val id = w.getString("id").also { require(ID.matches(it)) { "bad way id" } }
        fun str(key: String, rx: Regex) = w.getString(key).also { require(rx.matches(it)) { "$id: bad $key" } }
        val label = str("label", PRINTABLE).also { require(it.length <= 60) { "$id: label too long" } }
        val ctx = w.optJSONObject("context") ?: JSONObject()
        val allowed = setOf("deviceMake", "deviceModel", "osName", "osVersion", "androidSdkVersion", "platform")
        require(ctx.keys().asSequence().all { it in allowed }) { "$id: unknown context field" }
        fun ctxStr(key: String): String? = if (!ctx.has(key)) null else ctx.getString(key).also {
            require(PRINTABLE.matches(it) && it.length <= 80) { "$id: bad context.$key" }
        }
        val accept = w.getJSONArray("accept").let { a ->
            (0 until a.length()).map {
                when (a.getString(it)) {
                    "direct" -> Accept.DIRECT
                    "hls" -> Accept.HLS
                    else -> throw IllegalArgumentException("$id: unknown accept value")
                }
            }.toSet()
        }
        require(accept.isNotEmpty()) { "$id: accepts nothing" }
        val sdk = if (ctx.has("androidSdkVersion")) ctx.getInt("androidSdkVersion") else 0
        require(sdk in 0..99) { "$id: bad androidSdkVersion" }
        return WayIn(
            id = id,
            label = label,
            profile = ClientProfile(
                key = id,
                clientName = str("clientName", CLIENT_NAME),
                clientVersion = str("clientVersion", VERSION),
                clientId = str("clientId", CLIENT_ID),
                userAgent = str("userAgent", PRINTABLE),
                deviceMake = ctxStr("deviceMake"),
                deviceModel = ctxStr("deviceModel"),
                osName = ctxStr("osName"),
                osVersion = ctxStr("osVersion"),
                androidSdkVersion = sdk,
                platform = ctxStr("platform") ?: "MOBILE",
            ),
            accept = accept,
            enabled = if (w.has("enabled")) w.getBoolean("enabled") else true,
            apiKey = w.optString("apiKey").ifBlank { null }?.also { require(API.matches(it)) { "$id: bad apiKey" } },
        )
    }

    /** "2026-12-02T15:30:00Z" or "2026-12-02" (midnight UTC). */
    private fun time(text: String): Long =
        if (text.length == 10) LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        else Instant.parse(text).toEpochMilli()
}

/** Plain words for Settings → Video engines ("Engine rules: up to date (from 2 Dec 2026)"). */
object RuleWords {
    private const val DAY = 24 * 60 * 60 * 1000L

    /**
     * @param pack the rules in use; [lastOkAt] the last time a check answered (0 = never);
     * [problem] what was wrong with the last pack refused, if the last check refused one;
     * [source] where updates come from ("your home server", "GitHub"), or null when there is none;
     * [date] formats a time as a date ("2 Dec 2026").
     */
    fun status(pack: RulePack, lastOkAt: Long, problem: PackProblem?, source: String?, now: Long, date: (Long) -> String): String {
        val base = when {
            pack.builtIn && source == null -> "Engine rules: built into this app (no update source)"
            pack.builtIn && lastOkAt == 0L -> "Engine rules: built into this app (not checked yet)"
            pack.builtIn -> "Engine rules: built into this app (no newer rules published)"
            lastOkAt > 0 && now - lastOkAt <= 3 * DAY -> "Engine rules: up to date (from ${date(pack.issuedMs)})"
            lastOkAt > 0 -> "Engine rules: from ${date(pack.issuedMs)} · not checked for ${(now - lastOkAt) / DAY} days"
            else -> "Engine rules: from ${date(pack.issuedMs)}"
        }
        val refused = when (problem) {
            null, PackProblem.NOT_NEWER -> null
            PackProblem.BAD_SIGNATURE -> "ignored an update that wasn't genuine"
            PackProblem.EXPIRED -> "ignored an out-of-date update"
            else -> "ignored an update it couldn't read"
        }
        return if (refused == null) base else "$base · $refused"
    }
}
