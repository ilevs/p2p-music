package io.github.ilevs.peerlude.ui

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
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController

/**
 * The liked artists, "Мои альбомы", the liked albums, and under them the other albums opened before; or all these
 * artists, where a tap shows only that artist's albums ([onArtistSearch] searches those the library has none of).
 */
@Composable
fun LibraryScreen(
    catalog: CatalogController,
    onAlbum: (Album) -> Unit,
    onArtistSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    var showArtists by rememberSaveable { mutableStateOf(false) }
    var artist by rememberSaveable { mutableStateOf<String?>(null) }
    val liked = state.liked.map { it.id }.toSet()
    val ofArtist = { albums: List<Album> -> albums.filter { artist == null || it.artist == artist } }
    val likedAlbums = ofArtist(state.liked)
    val history = ofArtist(state.library.filterNot { it.id in liked })
    val likedArtists = state.likedArtists.map { it.artist }.toSet()
    val onArtist = { name: String ->
        if ((state.liked + state.library).any { it.artist == name }) {
            artist = name
            showArtists = false
        } else {
            onArtistSearch(name)
        }
    }
    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !showArtists,
                onClick = { showArtists = false },
                label = { Text(stringResource(R.string.albums)) },
            )
            FilterChip(
                selected = showArtists,
                onClick = {
                    showArtists = true
                    artist = null
                },
                label = { Text(stringResource(R.string.artists)) },
            )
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
        LazyColumn {
            if (showArtists) {
                val all = state.likedArtists + state.liked + state.library
                artistItems(all, likedArtists, onArtist, catalog::toggleArtistLike)
            } else {
                if (artist == null && state.likedArtists.isNotEmpty()) {
                    item { Header(R.string.liked_artists) }
                    artistItems(state.likedArtists, likedArtists, onArtist, catalog::toggleArtistLike)
                }
                if (likedAlbums.isNotEmpty()) item { Header(R.string.library) }
                albumItems(likedAlbums, liked, onAlbum, catalog::toggleLike)
                if (history.isNotEmpty()) item { Header(R.string.history) }
                albumItems(history, liked, onAlbum, catalog::toggleLike)
            }
            if (state.liked.isEmpty() && state.library.isEmpty() && state.likedArtists.isEmpty()) {
                item { Text(stringResource(R.string.library_empty), modifier = Modifier.padding(vertical = 16.dp)) }
            }
        }
    }
}
