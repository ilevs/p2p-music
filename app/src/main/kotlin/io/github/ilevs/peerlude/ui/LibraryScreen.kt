package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController

/** "Мои альбомы", the liked albums, and under them the other albums opened before. */
@Composable
fun LibraryScreen(
    catalog: CatalogController,
    onAlbum: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    val liked = state.liked.map { it.id }.toSet()
    val history = state.library.filterNot { it.id in liked }
    LazyColumn(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (state.liked.isNotEmpty()) item { Header(R.string.library) }
        albumItems(state.liked, liked, onAlbum, catalog::toggleLike)
        if (history.isNotEmpty()) item { Header(R.string.history) }
        albumItems(history, liked, onAlbum, catalog::toggleLike)
        if (state.liked.isEmpty() && history.isEmpty()) {
            item { Text(stringResource(R.string.library_empty), modifier = Modifier.padding(vertical = 16.dp)) }
        }
    }
}
