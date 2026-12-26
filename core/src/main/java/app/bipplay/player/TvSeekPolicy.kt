package app.bipplay.player

/** A tap is precise. Holding a D-pad accelerates without actually seeking until OK. */
object TvSeekPolicy {
    fun target(startMs: Long, durationMs: Long, direction: Int, repeatCount: Int): Long {
        if (durationMs <= 0L || direction !in listOf(-1, 1)) return startMs
        val step = when {
            repeatCount >= 15 -> (durationMs / 20).coerceIn(60_000L, 300_000L)
            repeatCount >= 7 -> (durationMs / 40).coerceIn(30_000L, 90_000L)
            repeatCount >= 2 -> 15_000L
            else -> 5_000L
        }
        val start = startMs.coerceIn(0, durationMs)
        return if (direction > 0) start + minOf(step, durationMs - start)
        else start - minOf(step, start)
    }
}
