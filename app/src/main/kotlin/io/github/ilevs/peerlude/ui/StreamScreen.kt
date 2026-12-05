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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.AutoSource
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.StreamState
import io.github.ilevs.peerlude.search.ARCHIVE
import io.github.ilevs.peerlude.search.SearchResult

private const val BYTES_PER_MB = 1_048_576f
private const val MS_PER_SECOND = 1_000f

/** The opened album: its cover and name, where it plays from, and its tracks; a tap on one plays it. */
@Composable
fun StreamScreen(
    controller: StreamController,
    catalog: CatalogController,
    onBack: () -> Unit,
    onArtist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val catalogState by catalog.state.collectAsState()
    val album = catalogState.album(state.albumId)
    // No side padding on the list: the playing track's band runs the full width, as in the reference ilia sent.
    Column(modifier = modifier.fillMaxSize().padding(vertical = 16.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
                    Text(
                        text = it.artist,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        modifier = Modifier.clickable { onArtist(it.artist) },
                    )
                }
            }
            album?.let { LikeButton(it, catalogState.liked.any { liked -> liked.id == it.id }, catalog::toggleLike) }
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
    val playingId = playingMediaId(controller.player)
    val ids = remember(state) { controller.queueItems().map { it.mediaId } }
    val sides = Modifier.padding(horizontal = 16.dp)
    val playing = { file: AudioFile? ->
        file != null && playingId != null && ids.getOrNull(state.files.indexOf(file)) == playingId
    }
    val focus = { file: AudioFile? ->
        if (file != null && file == state.files.firstOrNull()) Modifier.focusRequester(firstTrack) else Modifier
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.albumId?.let { album -> item { SourcePicker(catalog, album, state.torrentName, sides) } }
        // The release's name is on the source button above: ilia saw it twice, 2026-11-29.
        item { StatusText(state, sides, showName = false) }
        itemsIndexed(tracks, key = { i, _ -> "track/$i" }) { i, track ->
            val file = state.files.firstOrNull { it.track == track }
            TrackRow(
                number = i + 1,
                title = file?.title ?: track,
                playing = playing(file),
                onClick = file?.let { { controller.play(it) } },
                modifier = focus(file),
                searching = state.isLoading,
            )
        }
        itemsIndexed(extra, key = { _, file -> "file/${file.index}" }) { i, file ->
            TrackRow(
                number = tracks.size + i + 1,
                title = file.title,
                playing = playing(file),
                onClick = { controller.play(file) },
                modifier = focus(file),
            )
        }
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
                val details = sourceDetails(source, catalogState.folders[source.id], catalogState.starts[source.id])
                val current = source == picked
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = if (source == AutoSource) stringResource(R.string.source_auto) else source.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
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

// The line under a source: a release's tracker, size and seeds; for a Soulseek [folder], who shares it, in what
// format, and how soon they would send it; and how many ms after the tap it [started] sending, once measured.
@Composable
private fun sourceDetails(
    source: SearchResult,
    folder: List<SoulseekFile>?,
    started: Long?,
): String {
    val size = source.sizeBytes / BYTES_PER_MB
    val listed =
        when {
            source == AutoSource -> stringResource(R.string.source_auto_details)
            source.source == ARCHIVE -> stringResource(R.string.archive_details, source.source, size)
            folder == null -> stringResource(R.string.result_details, source.source, size, source.seeds)
            else -> folderDetails(folder)
        }
    return started?.let { stringResource(R.string.source_started, listed, it / MS_PER_SECOND) } ?: listed
}

@Composable
private fun folderDetails(folder: List<SoulseekFile>): String {
    val first = folder[0]
    val wait =
        if (first.freeSlots > 0 && first.queue == 0) {
            stringResource(R.string.soulseek_slot_free)
        } else {
            stringResource(R.string.soulseek_queue, first.queue)
        }
    return stringResource(
        R.string.soulseek_folder_details,
        first.user,
        first.name.substringAfterLast('.').uppercase(),
        folder.sumOf(SoulseekFile::size) / BYTES_PER_MB,
        first.speed / BYTES_PER_MB,
        wait,
    )
}

@Composable
internal fun StatusText(
    state: StreamState,
    modifier: Modifier = Modifier,
    showName: Boolean = true,
) {
    val text =
        when {
            state.isLoading && state.artist != null -> stringResource(R.string.opening, opening(state))
            state.isLoading -> stringResource(R.string.loading_metadata)
            state.isReconnecting -> stringResource(R.string.reconnecting)
            state.error != null -> stringResource(R.string.error, state.error)
            state.torrentName != null && state.files.isEmpty() -> stringResource(R.string.no_audio)
            showName -> state.torrentName.orEmpty()
            else -> ""
        }
    if (text.isNotEmpty()) Text(text = text, style = MaterialTheme.typography.titleMedium, modifier = modifier)
}

// The catalog album being opened, as the user knows it.
private fun opening(state: StreamState) = "${state.artist} — ${state.albumTitle}"
