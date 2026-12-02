package app.bipplay.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import app.bipplay.engine.ViewerDiscretionRequired

/**
 * Grown-ups: "YouTube marks this video for viewer discretion. Play it?" [Play] [Cancel]. Only after Play
 * does the BipPlay engine send YouTube's confirmation, for this video only. Phone and TV.
 */
@Composable
fun ViewerDiscretionDialog(onPlay: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        text = { Text("YouTube marks this video for viewer discretion. Play it?") },
        confirmButton = { TextButton(onClick = onPlay) { Text("Play") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** The video id when this failure means "ask the viewer first" (see [ViewerDiscretionRequired]). */
fun Throwable.viewerDiscretionVideo(): String? {
    var t: Throwable? = this
    while (t != null) {
        if (t is ViewerDiscretionRequired) return t.videoId
        t = t.cause
    }
    return null
}
