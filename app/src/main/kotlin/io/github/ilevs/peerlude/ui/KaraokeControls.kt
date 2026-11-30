package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.playback.Karaoke
import io.github.ilevs.peerlude.playback.KaraokeState

private const val PERCENT = 100

/** Under the play modes while karaoke is on: how loud the vocals stay, and the download or failure if any. */
@Composable
internal fun KaraokePanel(
    karaoke: Karaoke,
    modifier: Modifier = Modifier,
) {
    val state by karaoke.state.collectAsState()
    if (state == KaraokeState.Off) return
    var voice by remember { mutableFloatStateOf(karaoke.voice) }
    Column(modifier = modifier) {
        // Only what needs a word: the one-time model download and a failure; the mic button says the rest.
        when (val s = state) {
            is KaraokeState.Downloading -> stringResource(R.string.karaoke_downloading, s.percent)
            is KaraokeState.Failed -> stringResource(R.string.karaoke_failed, s.reason)
            else -> null
        }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val description = stringResource(R.string.karaoke_voice_level, (voice * PERCENT).toInt())
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The slider's description names it; the icon is decoration.
            Icon(painterResource(R.drawable.ic_voice), null, modifier = Modifier.padding(end = 8.dp))
            Slider(
                value = voice,
                onValueChange = {
                    voice = it
                    karaoke.voice = it
                },
                modifier = Modifier.semantics { contentDescription = description },
            )
        }
    }
}
