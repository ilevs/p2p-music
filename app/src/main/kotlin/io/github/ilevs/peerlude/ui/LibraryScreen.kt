package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.LikedTrack
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.library.likedItems
import io.github.ilevs.peerlude.playback.StreamController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the library shows: albums, their artists, the liked tracks, or the tracks on the device. */
private enum class Shelf(
    @StringRes val label: Int,
) {
    Albums(R.string.albums),
    Artists(R.string.artists),
    Tracks(R.string.tracks),
    Cached(R.string.cached_tracks),
}

/**
 * The liked artists, "My albums", the liked albums, and under them the other albums opened before; or all these
 * artists, where a tap shows only that artist's albums ([onArtist] opens the page of those the library has none of);
 * or the liked tracks, where a tap plays them from that one; or the tracks on the device. The search above filters each
 * of them. Every list is newest first: by when it was liked, played or downloaded.
 */
@Composable
fun LibraryScreen(
    catalog: CatalogController,
    stream: StreamController,
    settings: SettingsStore,
    onAlbum: (Album) -> Unit,
    onTrack: (LikedTrack) -> Unit,
    onArtist: (String) -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    var shelf by rememberSaveable { mutableStateOf(Shelf.Albums) }
    var artist by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    // As typed, the albums whose title or artist holds the text.
    val ofArtist = { albums: List<Album> ->
        albums.filter {
            (artist == null || it.artist == artist) &&
                "${it.artist} ${it.title}".contains(query.trim(), ignoreCase = true)
        }
    }
    val onArtistTap = { name: String ->
        if ((state.liked + state.library).any { it.artist == name }) {
            artist = name
            shelf = Shelf.Albums
        } else {
            onArtist(name)
        }
    }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The settings live in the library's corner, not in the tabs (ilia, 2026-11-30). A row of their own: a
        // remote reaches them up from the field, which keeps left and right for its cursor.
        Row(modifier = Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.tab_library),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onSettings) {
                Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.tab_settings))
            }
        }
        PillField(
            query = query,
            onQuery = { query = it },
            name = R.string.library_search_field,
            hint = R.string.library_search_hint,
            modifier = Modifier.fillMaxWidth(),
        )
        LibraryChips(shelf, artist, onAllArtists = { artist = null }) {
            shelf = it
            if (it != Shelf.Albums) artist = null
        }
        when (shelf) {
            Shelf.Cached -> {
                CachedTracks(stream, settings, query)
            }

            Shelf.Tracks -> {
                LikedTracks(catalog, stream, settings, query, onTrack)
            }

            Shelf.Albums, Shelf.Artists -> {
                LibraryList(catalog, settings, shelf == Shelf.Artists, artist, ofArtist, onAlbum, onArtistTap)
            }
        }
    }
}

/** The albums or, with [artists], the artists of the library and the liked ones; [ofArtist] filters each list. */
@Composable
private fun LibraryList(
    catalog: CatalogController,
    settings: SettingsStore,
    artists: Boolean,
    artist: String?,
    ofArtist: (List<Album>) -> List<Album>,
    onAlbum: (Album) -> Unit,
    onArtist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    val liked = state.liked.map { it.id }.toSet()
    val likedArtists = state.likedArtists.map { it.artist }.toSet()
    val onArtistLike = { album: Album -> catalog.toggleLike(album, artist = true) }
    // Read again as the library changes: each like and each played album stamps its artist.
    val added = remember(state.likedArtists, state.likedTracks, state.liked, state.library) { settings.artistsAdded }
    val columns = albumColumns()
    LazyColumn(modifier = modifier) {
        if (artists) {
            val all = state.likedArtists + state.likedTracks.map { it.album } + state.liked + state.library
            artistItems(newestArtists(ofArtist(all), added), likedArtists, onArtist, onArtistLike)
        } else {
            if (artist == null && state.likedArtists.isNotEmpty()) {
                item { Header(R.string.favorite_artists) }
                artistItems(ofArtist(state.likedArtists), likedArtists, onArtist, onArtistLike)
            }
            val likedAlbums = ofArtist(state.liked)
            if (likedAlbums.isNotEmpty()) item { Header(R.string.library) }
            albumItems(likedAlbums, liked, onAlbum, catalog::toggleLike, columns)
            val history = ofArtist(state.library.filterNot { it.id in liked })
            if (history.isNotEmpty()) item { Header(R.string.history) }
            albumItems(history, liked, onAlbum, catalog::toggleLike, columns)
        }
        if (state.liked.isEmpty() && state.library.isEmpty() && state.likedArtists.isEmpty()) {
            item { Text(stringResource(R.string.library_empty), modifier = Modifier.padding(vertical = 16.dp)) }
        }
    }
}

/**
 * The liked tracks, newest first, filtered as the user types; the heart takes the like back. A tap plays them all
 * from that one, those whose release is on the device; a track whose release is not opens its album ([onTrack]).
 */
@Composable
private fun LikedTracks(
    catalog: CatalogController,
    stream: StreamController,
    settings: SettingsStore,
    query: String,
    onTrack: (LikedTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    val tracks =
        state.likedTracks.filter {
            "${it.title} ${it.album.artist} ${it.album.title}".contains(query.trim(), ignoreCase = true)
        }
    val scope = rememberCoroutineScope()
    val queue = stringResource(R.string.player_queue, stringResource(R.string.tracks))
    // The tab's tracks, as filtered, are the queue: next and shuffle go over them all (ilia, 2026-12-02).
    val play = { track: LikedTrack ->
        scope.launch {
            val items = withContext(Dispatchers.IO) { stream.engine.likedItems(tracks, settings.library()) }
            val at = tracks.indexOf(track)
            if (items[at] == null) {
                onTrack(track)
            } else {
                stream.playQueue(items.filterNotNull(), items.take(at).count { it != null }, queue)
            }
        }
    }
    LazyColumn(modifier = modifier) {
        items(tracks, key = { it.key }) { track ->
            TwoLineRow(
                title = track.title,
                details = "${track.album.artist} · ${track.album.title}",
                onClick = { play(track) },
                coverUrl = track.album.coverUrl,
            ) {
                TrackLikeButton(track, catalog)
            }
            HorizontalDivider()
        }
        if (state.likedTracks.isEmpty()) {
            item { Text(stringResource(R.string.liked_tracks_empty), modifier = Modifier.padding(vertical = 16.dp)) }
        }
    }
}

/** The shelves; the artist picked from the artists, whose tap shows all albums again. */
@Composable
private fun LibraryChips(
    shelf: Shelf,
    artist: String?,
    onAllArtists: () -> Unit,
    onShelf: (Shelf) -> Unit,
) {
    // One line that scrolls: on a 320 dp screen the chips wrapped their labels a letter or two per line.
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        Shelf.entries.forEach {
            FilterChip(
                selected = shelf == it,
                onClick = { onShelf(it) },
                label = { Text(stringResource(it.label), maxLines = 1) },
            )
        }
        artist?.let {
            InputChip(
                selected = true,
                onClick = onAllArtists,
                label = { Text(it, maxLines = 1) },
                trailingIcon = { Icon(Icons.Filled.Clear, stringResource(R.string.clear)) },
            )
        }
    }
}
