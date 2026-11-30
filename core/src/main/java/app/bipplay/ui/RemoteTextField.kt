package app.bipplay.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** True on Android TV / Google TV (remote control, no touch screen). */
fun isTelevision(context: Context): Boolean =
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType ==
        Configuration.UI_MODE_TYPE_TELEVISION

/**
 * A text box that works with a TV remote. On a phone it is a plain [OutlinedTextField].
 *
 * On a TV, landing on a plain text field opens the on-screen keyboard at once, and the keyboard
 * then holds the arrows: hard to get past the box to what is below it. Here the remote first
 * lands on the box itself (white outline, "Press OK to type"); arrows go past it as on any button.
 * OK opens the keyboard. The keyboard's Done, Back, or Up/Down after it is closed, end typing
 * and give the arrows back.
 *
 * (TV search has its own on-screen keyboard in the TV app and doesn't use this.)
 */
@Composable
fun RemoteTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val context = LocalContext.current
    val tv = remember { isTelevision(context) }
    if (!tv) {
        OutlinedTextField(
            value = value, onValueChange = onValueChange, modifier = modifier, label = label,
            placeholder = placeholder, supportingText = supportingText, singleLine = singleLine,
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            visualTransformation = visualTransformation,
        )
        return
    }

    var editing by remember { mutableStateOf(false) }
    var boxFocused by remember { mutableStateOf(false) }
    val boxFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    fun stopEditing() {
        if (!editing) return
        editing = false
        keyboard?.hide()
        runCatching { boxFocus.requestFocus() }
    }

    LaunchedEffect(editing) {
        if (editing) {
            runCatching { fieldFocus.requestFocus() }
            keyboard?.show()
        }
    }

    // Every keyboard action button also ends typing, after doing what the screen asked for.
    val actions = KeyboardActions(
        onDone = { keyboardActions.onDone?.invoke(this); stopEditing() },
        onGo = { keyboardActions.onGo?.invoke(this); stopEditing() },
        onNext = { keyboardActions.onNext?.invoke(this); stopEditing() },
        onPrevious = { keyboardActions.onPrevious?.invoke(this); stopEditing() },
        onSearch = { keyboardActions.onSearch?.invoke(this); stopEditing() },
        onSend = { keyboardActions.onSend?.invoke(this); stopEditing() },
    )
    // Make sure the TV keyboard shows an action button (Done) to close it.
    val options = if (keyboardOptions.imeAction == ImeAction.Default)
        keyboardOptions.copy(imeAction = ImeAction.Done) else keyboardOptions

    val hint: (@Composable () -> Unit)? =
        if (boxFocused && !editing) ({ Text("Press OK to type") }) else supportingText

    Box(
        modifier
            .focusRequester(boxFocus)
            .onFocusChanged { boxFocused = it.isFocused }
            .border(3.dp, if (boxFocused) Color.White else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable { editing = true }
            .padding(4.dp),
    ) {
        OutlinedTextField(
            value = value, onValueChange = onValueChange, label = label, placeholder = placeholder,
            supportingText = hint, singleLine = singleLine, keyboardOptions = options,
            keyboardActions = actions, visualTransformation = visualTransformation,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(fieldFocus)
                // Only reachable after OK: the remote never lands here by accident.
                .focusProperties { canFocus = editing }
                // Keys only get here once the keyboard is closed (while open, it takes them).
                .onPreviewKeyEvent { e ->
                    if (!editing) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.Back -> {
                            if (e.type == KeyEventType.KeyUp) stopEditing()
                            true
                        }
                        Key.DirectionDown, Key.DirectionUp -> {
                            if (e.type == KeyEventType.KeyDown) {
                                stopEditing()
                                focusManager.moveFocus(
                                    if (e.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
                            }
                            true
                        }
                        Key.DirectionCenter -> {
                            if (e.type == KeyEventType.KeyUp) keyboard?.show()
                            true
                        }
                        else -> false
                    }
                },
        )
    }
}
