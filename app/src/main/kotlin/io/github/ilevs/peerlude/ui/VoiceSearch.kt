package io.github.ilevs.peerlude.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.ilevs.peerlude.R
import java.util.logging.Logger

private val log = Logger.getLogger("peerlude")
private const val NANOS_IN_MS = 1_000_000

/**
 * Starts the system's speech recognizer, which listens in the system language and hands [onHeard] the likeliest
 * text; on a TV it listens through the remote's microphone. Null where no app recognizes speech, as on head units
 * without Google's apps: then there is no button. The recognizer holds the microphone, so the app asks for none.
 */
@Composable
internal fun rememberVoiceSearch(onHeard: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val heard by rememberUpdatedState(onHeard)
    val prompt = stringResource(R.string.voice_prompt)
    var startedAt by remember { mutableLongStateOf(0L) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val text =
                result.data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                    ?.takeIf { result.resultCode == Activity.RESULT_OK && it.isNotBlank() }
            // The CI's voice step reads it; on a phone it is the user's speaking plus the recognizer's time.
            log.info { "voice «$text» heard in ${(System.nanoTime() - startedAt) / NANOS_IN_MS} ms" }
            text?.let(heard)
        }
    val intent =
        remember(prompt) {
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }
    val isAvailable = remember { intent.resolveActivity(context.packageManager) != null }
    return if (isAvailable) {
        {
            startedAt = System.nanoTime()
            // The recognizer may have been removed since the check.
            runCatching { launcher.launch(intent) }.onFailure { log.warning { "voice: $it" } }
        }
    } else {
        null
    }
}
