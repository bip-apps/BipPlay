package app.bipplay.ui

import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.bipplay.data.ParentAccess
import app.bipplay.data.ParentPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ParentGate"

/**
 * Shows what [ParentAccess] asks for, once, over everything: on a parent's phone the fingerprint / face
 * (a grown-up's profile: or the phone's own lock; a kid's profile: strong fingerprint / face only), else
 * the PIN pad with one line saying why. The PIN pad on a parent's phone has "Use fingerprint" to try
 * again. Put it once at the top of the phone app and of the TV app.
 */
@Composable
fun ParentGateHost() {
    val request by ParentAccess.request.collectAsState()
    val r = request ?: return
    val biometric = r.method != ParentPolicy.Method.PIN && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    var usePin by remember(r) { mutableStateOf(!biometric) }
    // Bumped by "Use fingerprint" on the PIN pad: shows the prompt again.
    var attempt by remember(r) { mutableIntStateOf(0) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    if (!usePin && biometric) {
        LaunchedEffect(r, attempt) {
            val strongOnly = r.method == ParentPolicy.Method.FINGERPRINT
            runCatching {
                val authenticators = if (strongOnly) android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                    else android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                val builder = android.hardware.biometrics.BiometricPrompt.Builder(context)
                    .setTitle("A parent, please")
                    .setSubtitle(r.reason)
                    .setAllowedAuthenticators(authenticators)
                // Without the screen lock as a choice, Android needs a way out: the PIN pad.
                if (strongOnly) builder.setNegativeButton("Use the PIN", context.mainExecutor) { _, _ -> usePin = true }
                builder.build().authenticate(android.os.CancellationSignal(), context.mainExecutor,
                    object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                            scope.launch {
                                val pin = withContext(Dispatchers.IO) { runCatching { ParentAccess.checkedBiometric(r) }.getOrNull() }
                                if (ParentAccess.request.value !== r) return@launch
                                if (pin != null) ParentAccess.granted(pin) else usePin = true
                            }
                        }
                        // Cancelled, too many tries, no sensor: the PIN pad instead (it always works).
                        override fun onAuthenticationError(code: Int, message: CharSequence) {
                            Log.i(TAG, "fingerprint not used (code $code)")
                            usePin = true
                        }
                    })
            }.onFailure {
                Log.w(TAG, "fingerprint prompt failed", it)
                usePin = true
            }
        }
        return
    }
    key(r) { PinDialog(
        title = if (r.profileOnly && !r.parentOnly) "Profile PIN" else "Parent PIN",
        reason = r.reason,
        onDismiss = { ParentAccess.cancelled() },
        check = { pin -> ParentAccess.check(r, pin) },
        onSuccess = { pin -> if (ParentAccess.request.value === r) ParentAccess.granted(pin) },
        onFingerprint = if (biometric) ({ usePin = false; attempt++ }) else null,
    ) }
}
