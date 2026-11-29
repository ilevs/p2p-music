package io.github.ilevs.peerlude.ui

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
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.StreamState
import io.github.ilevs.peerlude.search.SearchController
import io.github.ilevs.peerlude.search.SearchResult

private const val MS_PER_SECOND = 1_000f
private const val BYTES_PER_MB = 1_048_576f
private const val MESSAGE_LINES = 3

/**
 * Opens a given magnet, or a release the trackers or Soulseek found as is, then its tracks; shows what the torrent
 * in the player does: peers, trackers, DHT, timings.
 */
@Composable
fun DebugScreen(
    controller: StreamController,
    search: SearchController,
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = magnet,
                    onValueChange = { magnet = it },
                    label = { Text(stringResource(R.string.magnet_label)) },
                    singleLine = true,
                    modifier =
                        Modifier.weight(1f).remoteKeys(
                            LocalFocusManager.current,
                            LocalSoftwareKeyboardController.current,
                            LocalInputModeManager.current,
                        ),
                )
                Button(
                    onClick = {
                        controller.open(magnet.trim())
                        onOpen()
                    },
                    enabled = magnet.isNotBlank() && !state.isLoading,
                    modifier = Modifier.padding(start = 8.dp),
                ) { Text(stringResource(R.string.open)) }
            }
        }
        item {
            StatusText(state)
        }
        item {
            Text(text = statsText(state), style = MaterialTheme.typography.bodySmall)
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.releases)) },
                    singleLine = true,
                    modifier =
                        Modifier.weight(1f).remoteKeys(
                            LocalFocusManager.current,
                            LocalSoftwareKeyboardController.current,
                            LocalInputModeManager.current,
                        ),
                )
                Button(
                    onClick = { search.search(query.trim()) },
                    enabled = query.isNotBlank() && !found.isLoading,
                    modifier = Modifier.padding(start = 8.dp),
                ) { Text(stringResource(R.string.search)) }
            }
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
