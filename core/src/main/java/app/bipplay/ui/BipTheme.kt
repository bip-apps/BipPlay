package app.bipplay.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The Bip look (owner, 2026-12-04: "more beautiful, the same on phone and TV"): one palette, one type
 * scale, one set of rounded shapes, for BipPlay on the phone and on the TV.
 *
 * - Night navy background, Bip cyan for what you can press, soft violet for names and sources,
 *   warm orange for "look at this" (never green: green means OK).
 * - The TV differs only where distance needs it: secondary text and outlines a little brighter,
 *   so they read from the sofa.
 */
object BipColors {
    val Cyan = Color(0xFF4EE9FA)
    val OnCyan = Color(0xFF04222A)
    val Violet = Color(0xFFB9A0FF)
    val Warm = Color(0xFFFFB86B)
    val Night = Color(0xFF0A1022)
    val Text = Color(0xFFF0F3FA)
    val Error = Color(0xFFFF8A80)
    val Success = Color(0xFF7DD3A8) // only for a confirmed positive result
    val RemoteFocus = Color(0xFFFFD54F) // focus, not service health

    fun scheme(tv: Boolean): ColorScheme = darkColorScheme(
        primary = Cyan,
        onPrimary = OnCyan, // dark text on the bright cyan (white was hard to read)
        primaryContainer = Color(0xFF0E4A57),
        onPrimaryContainer = Color(0xFFBDF6FD),
        secondary = Violet,
        onSecondary = Color(0xFF1E1240),
        secondaryContainer = Color(0xFF2A5F6B), // selected chips / tabs without their own colours
        onSecondaryContainer = Color(0xFFE6FBFE),
        tertiary = Warm,
        onTertiary = Color(0xFF2E1600),
        tertiaryContainer = Color(0xFF4A3214),
        onTertiaryContainer = Color(0xFFFFE7CC),
        background = Night,
        onBackground = Text,
        surface = Night,
        onSurface = Text,
        surfaceTint = Cyan,
        onSurfaceVariant = if (tv) Color(0xFFCBD5EA) else Color(0xFFB4BED6),
        surfaceVariant = Color(0xFF243055),
        surfaceContainerLowest = Color(0xFF070C18),
        surfaceContainerLow = Color(0xFF111A32),
        surfaceContainer = Color(0xFF182242),
        surfaceContainerHigh = Color(0xFF1F2B50),
        surfaceContainerHighest = Color(0xFF2A375F), // OFF switch track
        outline = if (tv) Color(0xFF9BAAC5) else Color(0xFF7D89A8), // OFF switch thumb, borders
        outlineVariant = if (tv) Color(0xFF52618A) else Color(0xFF34406A),
        inverseSurface = Color(0xFFE8ECF6),
        inverseOnSurface = Night,
        inversePrimary = Color(0xFF00535E),
        error = Error,
        onError = Color(0xFF3A0A0A),
        errorContainer = Color(0xFF69302E),
        onErrorContainer = Color(0xFFFFEDEA),
    )

    /** Headlines bold and friendly, titles a little heavier than Material's, body text unchanged. */
    val typography: Typography = Typography().let { t ->
        t.copy(
            displaySmall = t.displaySmall.copy(fontWeight = FontWeight.Bold),
            headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Bold),
            headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold),
            headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
            titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
            titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            bodySmall = t.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            labelMedium = t.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
        )
    }

    /** Sofa-readable scale. No smaller labels than on the phone. */
    val tvTypography = typography.let { t ->
        t.copy(
            titleLarge = t.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp),
            titleMedium = t.titleMedium.copy(fontSize = 19.sp, lineHeight = 25.sp),
            titleSmall = t.titleSmall.copy(fontSize = 18.sp, lineHeight = 23.sp),
            bodyLarge = t.bodyLarge.copy(fontSize = 18.sp, lineHeight = 25.sp),
            bodyMedium = t.bodyMedium.copy(fontSize = 16.sp, lineHeight = 22.sp),
            bodySmall = t.bodySmall.copy(fontSize = 15.sp, lineHeight = 20.sp),
            labelLarge = t.labelLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
            labelMedium = t.labelMedium.copy(fontSize = 14.sp, lineHeight = 19.sp),
            labelSmall = t.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
        )
    }

    /** Shared Bip card geometry: 8/13/21, with a larger dialog radius. */
    val shapes = Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(13.dp),
        medium = RoundedCornerShape(13.dp),
        large = RoundedCornerShape(21.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )
}

/** BipPlay's theme, phone ([tv] = false) or TV. */
@Composable
fun BipTheme(tv: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BipColors.scheme(tv),
        typography = if (tv) BipColors.tvTypography else BipColors.typography,
        shapes = BipColors.shapes,
        content = content,
    )
}
