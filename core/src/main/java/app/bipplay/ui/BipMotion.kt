package app.bipplay.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import coil3.request.crossfade

/** One quiet entrance, without retaining the outgoing screen or a second player surface. */
@Composable
fun Modifier.bipEntrance(trigger: Any? = Unit, slide: Float = 8f, enabled: Boolean = true): Modifier {
    val motion = enabled && ValueAnimator.areAnimatorsEnabled()
    val phase = remember(trigger, motion) { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(phase) { if (motion) phase.animateTo(1f, tween(240, easing = FastOutSlowInEasing)) }
    return graphicsLayer {
        alpha = .78f + .22f * phase.value
        translationY = slide.dp.toPx() * (1f - phase.value)
    }
}

/** Let the shared Coil loader/cache reveal a picture without reloading or shimmer loops. */
@Composable
fun bipThumbnail(url: String?): ImageRequest {
    val context = LocalContext.current
    val motion = ValueAnimator.areAnimatorsEnabled()
    return remember(context, url, motion) {
        ImageRequest.Builder(context).data(url).crossfade(motion).build()
    }
}
