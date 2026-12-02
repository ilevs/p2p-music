package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.catalog.normalize

/** The page of [artist]: their name, cover and heart, and their albums in the catalogs, searched when it opens. */
@Composable
fun ArtistScreen(
    catalog: CatalogController,
    artist: String,
    onAlbum: (Album) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    // Back from one of their albums the albums are there; searched again only after another search.
    LaunchedEffect(artist) { if (catalog.state.value.query != artist) catalog.search(artist) }
    // Albums of several artists name them all ("madk1d, GRILLYAZH"); this artist must be one of them.
    val albums = state.albums.filter { normalize(artist) in normalize(it.artist) }
    // The heart likes the artist by this name, with the cover of their first album.
    val shown = (albums.firstOrNull() ?: Album("", "", artist, "")).copy(artist = artist)
    Column(modifier = modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            albums.firstOrNull()?.let { Cover(it.coverUrl, Modifier.size(56.dp).clip(CircleShape)) }
            Text(
                text = artist,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            ArtistLikeButton(shown, state.likedArtists.any { it.artist == artist }, { catalog.toggleLike(it, true) })
        }
        if (state.isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.message?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
        val columns = albumColumns()
        LazyColumn(modifier = Modifier.weight(1f)) {
            albumItems(albums, state.liked.map { it.id }.toSet(), onAlbum, catalog::toggleLike, columns)
        }
    }
}

/** The heart that puts the artist of [album] in "Любимые исполнители" or takes them out. */
@Composable
internal fun ArtistLikeButton(
    album: Album,
    isLiked: Boolean,
    onLike: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(if (isLiked) R.string.unlike_artist else R.string.like_artist, album.artist)
    Heart(isLiked, description, { onLike(album) }, modifier)
}
