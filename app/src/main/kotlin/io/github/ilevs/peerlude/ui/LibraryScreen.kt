package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.playback.StreamController

/** What the library shows: albums, their artists, or the tracks on the device. */
private enum class Shelf(
    @StringRes val label: Int,
) {
    Albums(R.string.albums),
    Artists(R.string.artists),
    Cached(R.string.cached_tracks),
}

/**
 * "Мои альбомы", the liked albums, and under them the other albums opened before; or the artists of both, where a
 * tap shows only that artist's albums; or the tracks on the device.
 */
@Composable
fun LibraryScreen(
    catalog: CatalogController,
    stream: StreamController,
    settings: SettingsStore,
    onAlbum: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    var shelf by rememberSaveable { mutableStateOf(Shelf.Albums) }
    var artist by rememberSaveable { mutableStateOf<String?>(null) }
    val liked = state.liked.map { it.id }.toSet()
    val ofArtist = { albums: List<Album> -> albums.filter { artist == null || it.artist == artist } }
    val likedAlbums = ofArtist(state.liked)
    val history = ofArtist(state.library.filterNot { it.id in liked })
    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Shelf.entries.forEach {
                FilterChip(
                    selected = shelf == it,
                    onClick = {
                        shelf = it
                        if (it != Shelf.Albums) artist = null
                    },
                    label = { Text(stringResource(it.label)) },
                )
            }
            // The artist picked from the artists: a tap shows all albums again.
            artist?.let {
                InputChip(
                    selected = true,
                    onClick = { artist = null },
                    label = { Text(it) },
                    trailingIcon = { Icon(Icons.Filled.Clear, stringResource(R.string.clear)) },
                )
            }
        }
        if (shelf == Shelf.Cached) {
            CachedTracks(stream, settings)
        } else {
            LazyColumn {
                if (shelf == Shelf.Artists) {
                    artistItems(state.liked + state.library) {
                        artist = it
                        shelf = Shelf.Albums
                    }
                } else {
                    if (likedAlbums.isNotEmpty()) item { Header(R.string.library) }
                    albumItems(likedAlbums, liked, onAlbum, catalog::toggleLike)
                    if (history.isNotEmpty()) item { Header(R.string.history) }
                    albumItems(history, liked, onAlbum, catalog::toggleLike)
                }
                if (state.liked.isEmpty() && state.library.isEmpty()) {
                    item { Text(stringResource(R.string.library_empty), modifier = Modifier.padding(vertical = 16.dp)) }
                }
            }
        }
    }
}
