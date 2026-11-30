package app.bipplay.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.positionChange
import android.content.Context
import android.media.AudioManager
import kotlin.math.abs
import kotlin.math.hypot
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.session.MediaController
import app.bipplay.player.PlayerConnection
import kotlinx.coroutines.delay

/**
 * Immersive playback. A full-screen tap target prevents touches from reaching the
 * native PlayerView while the control lock is active.
 *
 * This is a touch-control lock, not Android's device security lock: system-level
 * navigation and emergency access remain available.
 */
@Composable
fun ImmersivePlayer(
    controller: MediaController?,
    content: @Composable () -> Unit,
    onExit: () -> Unit,
    onMinimize: () -> Unit,
) {
    val locked = UiFlags.touchLocked
    var controlsVisible by remember { mutableStateOf(true) }
    var revealSerial by remember { mutableIntStateOf(0) }
    var unlockVisible by remember { mutableStateOf(false) }
    val progress = rememberPlaybackProgress(controller, fastPolling = controlsVisible)
    var seekDirection by remember { mutableIntStateOf(0) }
    var seekCounter by remember { mutableIntStateOf(0) }
    var lastGesture by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val sound = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val maxVolume = remember(sound) { sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volumeFraction by remember(sound) {
        mutableFloatStateOf(sound.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume)
    }
    var brightnessFraction by remember(activity) {
        mutableFloatStateOf(activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f)
    }
    var gestureHud by remember { mutableStateOf("") }
    var gestureCounter by remember { mutableIntStateOf(0) }
    fun showHud(text: String) {
        gestureHud = text
        gestureCounter++
    }

    DisposableEffect(activity) {
        val originalBrightness = activity?.window?.attributes?.screenBrightness
        onDispose {
            if (activity != null && originalBrightness != null) {
                val params = activity.window.attributes
                params.screenBrightness = originalBrightness
                activity.window.attributes = params
            }
        }
    }
    LaunchedEffect(gestureCounter) {
        if (gestureCounter > 0) {
            delay(1_050)
            gestureHud = ""
        }
    }
    // Auto-hide after 4 seconds (not while dragging the seek bar); double tap seeks 10 s.
    LaunchedEffect(controlsVisible, locked, revealSerial, progress.seeking) {
        if (controlsVisible && !locked && !progress.seeking) {
            delay(4_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(seekCounter) {
        if (seekCounter > 0) {
            delay(650)
            lastGesture = false
        }
    }
    LaunchedEffect(unlockVisible, locked) {
        if (locked && unlockVisible) {
            delay(6_000)
            unlockVisible = false
        }
    }

    BackHandler {
        if (locked) unlockVisible = true else onExit()
    }

    // Clear lock on navigation, so it cannot trap the user on another video.
    DisposableEffect(Unit) {
        onDispose { UiFlags.touchLocked = false }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        content()
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(locked, controller) {
                    detectTapGestures(
                        onTap = {
                            if (locked) {
                                unlockVisible = !unlockVisible
                            } else {
                                // A tap only shows/hides the player controls; the browser
                                // tabs never appear over a fullscreen video.
                                controlsVisible = !controlsVisible
                                revealSerial++
                                android.util.Log.d("BipPlayUX", "fullscreen_tap controls=" + controlsVisible)
                            }
                        },
                        onDoubleTap = { offset ->
                            if (locked) {
                                unlockVisible = true
                            } else {
                                val backwards = offset.x < size.width / 2f
                                val delta = if (backwards) -10_000L else 10_000L
                                val current = controller?.currentPosition ?: 0L
                                val length = controller?.duration ?: C.TIME_UNSET
                                val target = (current + delta).coerceAtLeast(0L)
                                controller?.seekTo(
                                    if (length > 0 && length != C.TIME_UNSET) target.coerceAtMost(length) else target
                                )
                                seekDirection = if (backwards) -1 else 1
                                seekCounter++
                                lastGesture = true
                                controlsVisible = false
                            }
                        },
                    )
                }
                .pointerInput(locked, activity, sound, maxVolume) {
                    if (locked) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var totalX = 0f
                        var totalY = 0f
                        var mode = 0 // 0 undecided, 1 brightness, 2 volume, 3 pinch
                        var priorPinchDistance = 0f
                        var baseBrightness = brightnessFraction
                        var baseVolume = volumeFraction
                        do {
                            val event = awaitPointerEvent()
                            val active = event.changes.filter { it.pressed }
                            if (active.size >= 2) {
                                mode = 3
                                val first = active[0].position
                                val second = active[1].position
                                val distance = hypot(first.x - second.x, first.y - second.y)
                                if (priorPinchDistance > 0f) {
                                    val scale = distance / priorPinchDistance
                                    if (scale > 1.055f && !UiFlags.videoFill) {
                                        UiFlags.videoFill = true
                                        showHud("Fill screen")
                                    } else if (scale < 0.945f && UiFlags.videoFill) {
                                        UiFlags.videoFill = false
                                        showHud("Original ratio")
                                    }
                                }
                                priorPinchDistance = distance
                                active.forEach { it.consume() }
                            } else if (active.size == 1 && mode != 3) {
                                val change = active[0]
                                val delta = change.positionChange()
                                totalX += delta.x
                                totalY += delta.y
                                if (mode == 0 &&
                                    (abs(totalX) > viewConfiguration.touchSlop ||
                                        abs(totalY) > viewConfiguration.touchSlop)) {
                                    mode = if (abs(totalY) >= abs(totalX)) 1 else 2
                                    baseBrightness = brightnessFraction
                                    baseVolume = volumeFraction
                                }
                                if (mode == 1) {
                                    val value = (baseBrightness - totalY / size.height.toFloat()).coerceIn(0.02f, 1f)
                                    brightnessFraction = value
                                    activity?.let {
                                        val params = it.window.attributes
                                        params.screenBrightness = value
                                        it.window.attributes = params
                                    }
                                    showHud("Brightness " + (value * 100).toInt() + "%")
                                    change.consume()
                                } else if (mode == 2) {
                                    val value = (baseVolume + totalX / size.width.toFloat()).coerceIn(0f, 1f)
                                    volumeFraction = value
                                    sound.setStreamVolume(
                                        AudioManager.STREAM_MUSIC,
                                        (value * maxVolume).toInt().coerceIn(0, maxVolume),
                                        0,
                                    )
                                    showHud("Volume " + (value * 100).toInt() + "%")
                                    change.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
        )

        if (gestureHud.isNotEmpty() && !locked) {
            Surface(
                modifier = Modifier.align(Alignment.Center),
                color = Color(0xDA142348),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            ) {
                Text(gestureHud, color = Color.White, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
            }
        }

        if (!locked && controlsVisible) {
            Box(
                Modifier.align(Alignment.TopCenter)
                    .width(98.dp).height(42.dp)
                    .background(Color(0xA0121C3A),
                        androidx.compose.foundation.shape.RoundedCornerShape(
                            bottomStart = 16.dp, bottomEnd = 16.dp))
                    .pointerInput(onMinimize) {
                        var downward = 0f
                        detectVerticalDragGestures(
                            onDragStart = { downward = 0f },
                            onVerticalDrag = { change, dy ->
                                downward += dy
                                change.consume()
                            },
                            onDragEnd = { if (downward > 60.dp.toPx()) onMinimize() },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.ExpandMore, contentDescription = "Swipe down to minimize video", tint = Color.White)
            }
        }

        if (lastGesture && !locked) {
            Box(
                Modifier.align(if (seekDirection < 0) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 46.dp)
                    .background(Color(0xCC101C3B), androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                Text(
                    if (seekDirection < 0) "−10 s" else "+10 s",
                    color = Color.White,
                    fontSize = 22.sp,
                )
            }
        }
        if (locked) {
            AnimatedVisibility(
                visible = true,
                modifier = Modifier.align(if (unlockVisible) Alignment.Center else Alignment.TopEnd),
            ) {
                IconButton(
                    onClick = {
                        UiFlags.touchLocked = false
                        unlockVisible = false
                        controlsVisible = true
                    },
                    modifier = Modifier.background(
                        Color(0xCC101C3B),
                        androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    ),
                ) {
                    Icon(Icons.Default.LockOpen, contentDescription = "Unlock video controls", tint = Color.White)
                }
            }
        } else {
            AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                Row(
                    Modifier.background(Color(0x88000000)).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SpeedButton(onInteract = { revealSerial++ })
                    IconButton(onClick = {
                        UiFlags.videoFill = !UiFlags.videoFill
                        showHud(if (UiFlags.videoFill) "Fill screen" else "Original ratio")
                        revealSerial++
                    }) {
                        Icon(Icons.Default.ZoomOutMap, contentDescription = "Toggle fit or fill video", tint = Color.White)
                    }
                    IconButton(onClick = { UiFlags.queueVisible = true }) {
                        Icon(Icons.Default.PlaylistPlay, contentDescription = "Open playback queue", tint = Color.White)
                    }
                    IconButton(onClick = onMinimize) {
                        Icon(Icons.Default.ExpandMore, contentDescription = "Minimize video and browse", tint = Color.White)
                    }
                    IconButton(onClick = {
                        UiFlags.touchLocked = true
                        controlsVisible = false
                        unlockVisible = false
                    }) {
                        Icon(Icons.Default.Lock, contentDescription = "Lock video controls", tint = Color.White)
                    }
                    IconButton(onClick = onExit) {
                        Icon(Icons.Default.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
                    }
                }
            }
            AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.align(Alignment.Center),
            ) {
                TransportButtons(controller, progress, onInteract = { revealSerial++ })
            }
            AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                SeekBar(
                    controller, progress,
                    onInteract = { revealSerial++ },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
}
