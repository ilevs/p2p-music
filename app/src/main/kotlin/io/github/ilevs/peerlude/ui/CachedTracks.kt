package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.library.CachedTrack
import io.github.ilevs.peerlude.library.cachedTracks
import io.github.ilevs.peerlude.library.matches
import io.github.ilevs.peerlude.library.playCached
import io.github.ilevs.peerlude.playback.StreamController

/** The tracks whole on the device, filtered as the user types; a tap plays one from the disk, offline too. */
@Composable
internal fun CachedTracks(
    stream: StreamController,
    settings: SettingsStore,
    query: String,
    modifier: Modifier = Modifier,
) {
    // Read again each time the section opens: the cache limit or «Очистить» may have deleted tracks since.
    val cached by produceState<List<CachedTrack>?>(null) { value = settings.cachedTracks(stream.engine) }
    val tracks = cached.orEmpty().filter { it.matches(query) }
    val playingId = playingMediaId(stream.player)
    LazyColumn(modifier = modifier) {
        items(tracks, key = { it.file.ref.toUri() }) { track ->
            TwoLineRow(
                title = track.title,
                details =
                    listOfNotNull(
                        track.album?.artist,
                        track.album?.title ?: track.file.torrent,
                    ).joinToString(" · "),
                onClick = { stream.playCached(track) },
                coverUrl = track.album?.coverUrl.orEmpty(),
                playing = track.file.ref.toUri() == playingId,
            )
            HorizontalDivider()
        }
        if (cached?.isEmpty() == true) {
            item { Text(stringResource(R.string.cached_empty), modifier = Modifier.padding(vertical = 16.dp)) }
        }
    }
}
