package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
 * artists, where a tap shows only that artist's albums ([onArtist] opens the page of those the library has none of).
 */
@Composable
fun LibraryScreen(
    catalog: CatalogController,
    onAlbum: (Album) -> Unit,
    onArtist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    var showArtists by rememberSaveable { mutableStateOf(false) }
    var artist by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val liked = state.liked.map { it.id }.toSet()
    // As typed, the albums whose title or artist holds the text.
    val ofArtist = { albums: List<Album> ->
        albums.filter {
            (artist == null || it.artist == artist) &&
                "${it.artist} ${it.title}".contains(query.trim(), ignoreCase = true)
        }
    }
    val likedAlbums = ofArtist(state.liked)
    val history = ofArtist(state.library.filterNot { it.id in liked })
    val likedArtists = state.likedArtists.map { it.artist }.toSet()
    val onArtistLike = { album: Album -> catalog.toggleLike(album, artist = true) }
    val onArtistTap = { name: String ->
        if ((state.liked + state.library).any { it.artist == name }) {
            artist = name
            showArtists = false
        } else {
            onArtist(name)
        }
    }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PillField(
            query = query,
            onQuery = { query = it },
            name = R.string.library_search_field,
            hint = R.string.library_search_hint,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        )
        LibraryChips(
            showArtists = showArtists,
            artist = artist,
            onArtists = {
                showArtists = it
                artist = null
            },
            onAllArtists = { artist = null },
        )
        LazyColumn {
            if (showArtists) {
                val all = ofArtist(state.likedArtists + state.liked + state.library)
                artistItems(all, likedArtists, onArtistTap, onArtistLike)
            } else {
                if (artist == null && state.likedArtists.isNotEmpty()) {
                    item { Header(R.string.liked_artists) }
                    artistItems(ofArtist(state.likedArtists), likedArtists, onArtistTap, onArtistLike)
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

/** Albums or artists; the artist picked from the artists, whose tap shows all albums again. */
@Composable
private fun LibraryChips(
    showArtists: Boolean,
    artist: String?,
    onArtists: (Boolean) -> Unit,
    onAllArtists: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = !showArtists,
            onClick = { onArtists(false) },
            label = { Text(stringResource(R.string.albums)) },
        )
        FilterChip(
            selected = showArtists,
            onClick = { onArtists(true) },
            label = { Text(stringResource(R.string.artists)) },
        )
        artist?.let {
            InputChip(
                selected = true,
                onClick = onAllArtists,
                label = { Text(it) },
                trailingIcon = { Icon(Icons.Filled.Clear, stringResource(R.string.clear)) },
            )
        }
    }
}
