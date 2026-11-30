package app.bipplay.data

import java.time.LocalDate
import java.time.ZoneOffset

/** "today", "yesterday", "3 days ago", "2 weeks ago", "5 months ago", "2 years ago"; null if unknown. */
fun relativeAge(epochMs: Long?, nowMs: Long = System.currentTimeMillis()): String? {
    if (epochMs == null || epochMs <= 0) return null
    val days = ((nowMs - epochMs) / 86_400_000L).coerceAtLeast(0)
    return when {
        days == 0L -> "today"
        days == 1L -> "yesterday"
        days < 7 -> "$days days ago"
        days < 30 -> plural(days / 7, "week")
        days < 365 -> plural(days / 30, "month")
        else -> plural(days / 365, "year")
    }
}

private fun plural(n: Long, unit: String) = if (n == 1L) "1 $unit ago" else "$n ${unit}s ago"

/**
 * Upload dates from the home server come as epoch ms and/or "2026-11-17" / "20261117".
 * Returns the epoch ms, or null if neither is usable.
 */
fun parseUploadDate(epochMs: Long?, text: String?): Long? {
    epochMs?.takeIf { it > 0 }?.let { return it }
    val t = text?.trim().orEmpty()
    val iso = when {
        Regex("""\d{4}-\d{2}-\d{2}""").matches(t) -> t
        Regex("""\d{8}""").matches(t) -> "${t.substring(0, 4)}-${t.substring(4, 6)}-${t.substring(6)}"
        else -> return null
    }
    return runCatching { LocalDate.parse(iso).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
}
