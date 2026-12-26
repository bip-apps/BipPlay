package app.bipplay.ui

/** Layout is based on usable width, not a device model or a fixed dpi. Pure Kotlin so widths are testable. */
internal object ProfileTileLayout {
    data class Spec(val columns: Int, val width: Float, val gap: Float)

    fun calculate(availableWidth: Float, tv: Boolean, fontScale: Float = 1f): Spec {
        val available = availableWidth.coerceAtLeast(1f)
        val gap = if (tv) 18f else 12f
        val minimum = (if (tv) 166f else 138f) * fontScale.coerceIn(1f, 1.45f)
        val columns = ((available + gap) / (minimum + gap)).toInt().coerceIn(1, if (tv) 5 else 4)
        val width = ((available - gap * (columns - 1)) / columns)
            .coerceAtMost(if (tv) 226f else 212f)
        return Spec(columns, width.coerceAtLeast(1f), gap)
    }
}
