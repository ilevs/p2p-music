package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.playback.Karaoke
import io.github.ilevs.peerlude.playback.KaraokeState

private const val PERCENT = 100

/** Under the play modes while karaoke is on: what it does now, and how loud the vocals stay. */
@Composable
internal fun KaraokePanel(
    karaoke: Karaoke,
    modifier: Modifier = Modifier,
) {
    val state by karaoke.state.collectAsState()
    if (state == KaraokeState.Off) return
    var voice by remember { mutableFloatStateOf(karaoke.voice) }
    Column(modifier = modifier) {
        Text(
            text =
                when (val s = state) {
                    is KaraokeState.Downloading -> stringResource(R.string.karaoke_downloading, s.percent)
                    KaraokeState.Preparing -> stringResource(R.string.karaoke_preparing)
                    is KaraokeState.Failed -> stringResource(R.string.karaoke_failed, s.reason)
                    else -> stringResource(R.string.karaoke_on)
                },
            style = MaterialTheme.typography.bodySmall,
        )
        val description = stringResource(R.string.karaoke_voice_level, (voice * PERCENT).toInt())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.karaoke_voice), modifier = Modifier.padding(end = 8.dp))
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
