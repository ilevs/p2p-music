package io.github.ilevs.peerlude.ui

import android.content.ClipboardManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.playback.linkTarget

/**
 * Offers to open a magnet or `slsk://` link the user copied, such as a shared message: messengers and browsers do
 * not open those schemes, so a shared link reaches Peerlude through the clipboard. The clipboard is read when the
 * window gains focus (Android 10+ allows it only then), and only a clip not read before, as Android 12+ toasts
 * each read.
 */
@Composable
internal fun ClipboardLink(
    onLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isFocused = LocalWindowInfo.current.isWindowFocused
    var link by remember { mutableStateOf<String?>(null) }
    var readAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(isFocused) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard?.primaryClipDescription?.takeIf { it.timestamp != readAt && it.hasMimeType("text/*") }
        if (isFocused && clip != null) {
            readAt = clip.timestamp
            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)
            link = text?.let { linkTarget(it.toString()) }
        }
    }
    link?.let { found ->
        FilledTonalButton(
            onClick = {
                link = null
                onLink(found)
            },
            modifier = modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.open_copied_link), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
