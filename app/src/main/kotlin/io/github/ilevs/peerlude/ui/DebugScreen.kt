package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.VibeStats
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.StreamState
import io.github.ilevs.peerlude.search.SearchController
import io.github.ilevs.peerlude.search.SearchResult

private const val MS_PER_SECOND = 1_000f
private const val BYTES_PER_MB = 1_048_576f
private const val MESSAGE_LINES = 3

/**
 * Opens a given magnet, or a release the trackers or Soulseek found as is, then its tracks; shows what the torrent
 * in the player does: peers, trackers, DHT, timings, and what the user did with the [vibe]'s tracks.
 */
@Composable
fun DebugScreen(
    controller: StreamController,
    search: SearchController,
    vibe: VibeStats,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val found by search.state.collectAsState()
    var magnet by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    // One list, so the results scroll under the controls: on a small screen an error left them no room (API 27).
    LazyColumn(modifier = modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FieldRow(
                value = magnet,
                onValue = { magnet = it },
                label = R.string.magnet_label,
                action = R.string.open,
                enabled = !state.isLoading,
                onClick = {
                    controller.open(magnet.trim())
                    onOpen()
                },
            )
        }
        item {
            StatusText(state)
        }
        item {
            Text(text = statsText(state), style = MaterialTheme.typography.bodySmall)
        }
        item {
            Text(text = vibeText(vibe), style = MaterialTheme.typography.bodySmall)
        }
        item {
            FieldRow(
                value = query,
                onValue = { query = it },
                label = R.string.releases,
                action = R.string.search,
                enabled = !found.isLoading,
                onClick = { search.search(query.trim()) },
            )
        }
        item {
            if (found.isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        item {
            found.message?.let { Text(text = it, color = MaterialTheme.colorScheme.error, maxLines = MESSAGE_LINES) }
        }
        releaseItems(found.results) { result ->
            controller.openAlbum(null) { search.open(result) }
            onOpen()
        }
    }
}

@Composable
private fun vibeText(vibe: VibeStats) =
    with(vibe) {
        stringResource(R.string.vibe_stats, heard, earlySkips, laterSkips, dislikes, newArtists, earlySkipPercent)
    }

/** A text field labelled [label] and the button [action] beside it, enabled once the field has text. */
@Composable
private fun FieldRow(
    value: String,
    onValue: (String) -> Unit,
    @StringRes label: Int,
    @StringRes action: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = onValue,
            label = { Text(stringResource(label)) },
            singleLine = true,
            modifier =
                Modifier.weight(1f).remoteKeys(
                    LocalFocusManager.current,
                    LocalSoftwareKeyboardController.current,
                    LocalInputModeManager.current,
                ),
        )
        Button(
            onClick = onClick,
            enabled = value.isNotBlank() && enabled,
            modifier = Modifier.padding(start = 8.dp),
        ) { Text(stringResource(action)) }
    }
}

@Composable
private fun statsText(state: StreamState): String {
    val notMeasured = stringResource(R.string.not_measured)
    val startup = state.startupMs?.let { stringResource(R.string.seconds, it / MS_PER_SECOND) } ?: notMeasured
    val seek = state.seekMs?.let { stringResource(R.string.seconds, it / MS_PER_SECOND) } ?: notMeasured
    val speed = stringResource(R.string.speed, state.downloadRate / BYTES_PER_MB)
    return stringResource(
        R.string.stats,
        startup,
        seek,
        state.peers,
        speed,
        state.trackersUp,
        state.trackers,
        state.dhtNodes,
    )
}

/** The trackers' and Soulseek's raw [results]; a tap opens one as is. */
internal fun LazyListScope.releaseItems(
    results: List<SearchResult>,
    onOpen: (SearchResult) -> Unit,
) {
    items(results, key = { "${it.source}/${it.id}" }) { result ->
        TwoLineRow(
            title = result.title,
            details =
                stringResource(R.string.result_details, result.category, result.sizeBytes / BYTES_PER_MB, result.seeds),
            onClick = { onOpen(result) },
        )
        HorizontalDivider()
    }
}
