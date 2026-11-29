package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.SoulseekSource
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.StreamState

private const val BYTES_PER_MB = 1_048_576f

/** The opened album: its cover and name, where it plays from, and its tracks; a tap on one plays it. */
@Composable
fun StreamScreen(
    controller: StreamController,
    catalog: CatalogController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val catalogState by catalog.state.collectAsState()
    val album = catalogState.album(state.albumId)
    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            state.coverUrl?.let { Cover(it, Modifier.size(56.dp)) }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = album?.title ?: state.torrentName.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                album?.let {
                    Text(text = it.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
        }
        TrackList(controller, catalog, state, Modifier.weight(1f).padding(top = 8.dp))
    }
}

@Composable
private fun TrackList(
    controller: StreamController,
    catalog: CatalogController,
    state: StreamState,
    modifier: Modifier = Modifier,
) {
    // A remote lands on the album's first track when it opens, not on the tabs. Touch focuses nothing, so phones
    // see no change: the request fails there and is ignored.
    val firstTrack = remember { FocusRequester() }
    val firstIndex = state.files.firstOrNull()?.index
    LaunchedEffect(firstIndex) {
        if (firstIndex == null) return@LaunchedEffect
        withFrameNanos {} // the list lays its rows out in the next frame
        runCatching { firstTrack.requestFocus() }
    }
    val catalogState by catalog.state.collectAsState()
    // The catalog's tracks show at once, before a release is found; a release none of whose files matched them
    // lists its own files, as before catalogs had track lists.
    val tracks =
        catalogState.tracks[state.albumId]
            .orEmpty()
            .takeIf { state.files.isEmpty() || state.files.any { it.track != null } }
            .orEmpty()
    val extra = state.files.filter { it.track == null }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.albumId?.let { album -> item { SourcePicker(catalog, album, state.torrentName) } }
        // The release's name is on the source button above: ilia saw it twice, 2026-11-29.
        item { StatusText(state, showName = false) }
        val focus = { file: AudioFile? ->
            if (file != null && file == state.files.firstOrNull()) Modifier.focusRequester(firstTrack) else Modifier
        }
        itemsIndexed(tracks, key = { i, _ -> "track/$i" }) { i, track ->
            val file = state.files.firstOrNull { it.track == track }
            TrackRow(i + 1, track, file, state.isLoading, controller::play, focus(file))
        }
        itemsIndexed(extra, key = { _, file -> "file/${file.index}" }) { i, file ->
            TrackRow(tracks.size + i + 1, file.title, file, state.isLoading, controller::play, focus(file))
        }
    }
}

/** Track [number] of the album: its [file] plays on a tap; without one a spinner while the release is [searching],
 * then greyed out. */
@Composable
private fun TrackRow(
    number: Int,
    title: String,
    file: AudioFile?,
    searching: Boolean,
    onPlay: (AudioFile) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The number tells a screen reader, and the install check, which track of the album this is.
    val description =
        when {
            file != null -> stringResource(R.string.track, number, file.title)
            searching -> stringResource(R.string.track_searching, number, title)
            else -> stringResource(R.string.track_missing, number, title)
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { contentDescription = description }
                .then(if (file != null) Modifier.clickable { onPlay(file) } else Modifier)
                .padding(vertical = 12.dp),
    ) {
        Text(
            text = file?.title ?: title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (file == null && !searching) MaterialTheme.colorScheme.outline else Color.Unspecified,
            modifier = Modifier.weight(1f),
        )
        if (file == null && searching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
    }
}

/** Where the catalog album [albumId] plays from, and the other releases and Soulseek to switch to. */
@Composable
private fun SourcePicker(
    catalog: CatalogController,
    albumId: String,
    release: String?,
    modifier: Modifier = Modifier,
) {
    val catalogState by catalog.state.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val picked = catalogState.picked?.takeIf { catalogState.sourcesOf == albumId }
    Box(modifier = modifier) {
        OutlinedButton(
            onClick = {
                expanded = true
                catalog.findSources(albumId)
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            val name = picked?.title ?: release ?: stringResource(R.string.not_measured)
            Text(
                text = stringResource(R.string.source, name),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (catalogState.sourcesOf != albumId) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sources_searching)) },
                    onClick = {},
                    enabled = false,
                )
            }
            val sources = if (catalogState.sourcesOf == albumId) catalogState.sources else emptyList()
            sources.forEach { source ->
                val size = source.sizeBytes / BYTES_PER_MB
                val details =
                    if (source == SoulseekSource) {
                        stringResource(R.string.soulseek_details)
                    } else {
                        stringResource(R.string.result_details, source.source, size, source.seeds)
                    }
                val current = source == picked
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(text = source.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = if (current) stringResource(R.string.source_current, details) else details,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        catalog.playFrom(albumId, source)
                    },
                    // The source playing now: picking it again would only reopen it.
                    enabled = !current,
                )
            }
        }
    }
}

@Composable
internal fun StatusText(
    state: StreamState,
    showName: Boolean = true,
) {
    val text =
        when {
            state.isLoading && state.opening != null -> stringResource(R.string.opening, state.opening)
            state.isLoading -> stringResource(R.string.loading_metadata)
            state.isReconnecting -> stringResource(R.string.reconnecting)
            state.error != null -> stringResource(R.string.error, state.error)
            state.torrentName != null && state.files.isEmpty() -> stringResource(R.string.no_audio)
            showName -> state.torrentName.orEmpty()
            else -> ""
        }
    if (text.isNotEmpty()) Text(text = text, style = MaterialTheme.typography.titleMedium)
}
