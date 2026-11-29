package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.RecommendController
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.search.SearchController
import io.github.ilevs.peerlude.search.SearchResult

private const val BYTES_PER_MB = 1_048_576f
private const val MESSAGE_LINES = 3
private const val POPULAR_SHOWN = 10
private val ARTIST_TILE_WIDTH = 104.dp

/** Albums from the catalog (the app picks the release), or raw releases from the tracker. */
@Composable
fun SearchScreen(
    catalog: CatalogController,
    controller: SearchController,
    recs: RecommendController,
    onAlbum: (Album) -> Unit,
    onOpen: (SearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalogState by catalog.state.collectAsState()
    val state by controller.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showAlbums by rememberSaveable { mutableStateOf(true) }
    val isLoading = if (showAlbums) catalogState.isLoading else state.isLoading
    val message = if (showAlbums) catalogState.message else state.message
    val keyboard = LocalSoftwareKeyboardController.current
    val search = {
        // The keyboard stays up otherwise and covers the results, which the app draws under it.
        keyboard?.hide()
        if (query.isNotBlank()) {
            if (showAlbums) catalog.search(query.trim()) else controller.search(query.trim())
            controller.rememberQuery(query.trim())
        }
    }
    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchBar(query = query, onQuery = { query = it }, enabled = !isLoading, onSearch = search)
        ModeChips(showAlbums, onShowAlbums = { showAlbums = it })
        if (isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        message?.let { ErrorText(it) }
        // An empty field shows recommendations and what was searched for before; a tap searches it again.
        if (query.isBlank()) {
            Suggestions(
                recs = recs,
                catalog = catalog,
                queries = state.queries,
                onQuery = {
                    query = it
                    showAlbums = true
                    search()
                },
                onAlbum = onAlbum,
                modifier = Modifier.weight(1f),
            )
        } else {
            SearchResults(
                albums = catalogState.albums.takeIf { showAlbums },
                liked = catalogState.liked.map { it.id }.toSet(),
                results = state.results,
                onAlbum = onAlbum,
                onLike = catalog::toggleLike,
                onOpen = onOpen,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Artists for the user (a tap searches their albums), the recent [queries], then the chart's albums. */
@Composable
private fun Suggestions(
    recs: RecommendController,
    catalog: CatalogController,
    queries: List<String>,
    onQuery: (String) -> Unit,
    onAlbum: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by recs.state.collectAsState()
    val liked =
        catalog.state
            .collectAsState()
            .value.liked
            .map { it.id }
            .toSet()
    LazyColumn(modifier = modifier) {
        if (state.forYou.isNotEmpty()) {
            item { Header(if (state.isPersonal) R.string.for_you else R.string.popular_artists) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.forYou, key = { it.id }) { artist ->
                        ArtistTile(
                            artist,
                            isPicked = false,
                            onClick = { onQuery(artist.name) },
                            modifier = Modifier.width(ARTIST_TILE_WIDTH),
                        )
                    }
                }
            }
        }
        if (queries.isNotEmpty()) item { Header(R.string.recent_queries) }
        items(queries) { query ->
            Text(
                text = query,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable { onQuery(query) }.padding(vertical = 12.dp),
            )
        }
        // Under the queries, so the user's own searches stay in sight.
        if (state.popularAlbums.isNotEmpty()) item { Header(R.string.popular_albums) }
        albumItems(state.popularAlbums.take(POPULAR_SHOWN), liked, onAlbum, catalog::toggleLike)
    }
}

/** Albums when [albums] is not null, otherwise tracker [results]. */
@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    enabled: Boolean,
    onSearch: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            label = { Text(stringResource(R.string.search_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier =
                Modifier
                    .weight(
                        1f,
                    ).remoteKeys(
                        LocalFocusManager.current,
                        LocalSoftwareKeyboardController.current,
                        LocalInputModeManager.current,
                    ),
        )
        Button(
            onClick = onSearch,
            enabled = query.isNotBlank() && enabled,
            modifier = Modifier.padding(start = 8.dp),
        ) { Text(stringResource(R.string.search)) }
    }
}

/** [albums] when not null, else tracker [results]. */
@Composable
private fun SearchResults(
    albums: List<Album>?,
    liked: Set<String>,
    results: List<SearchResult>,
    onAlbum: (Album) -> Unit,
    onLike: (Album) -> Unit,
    onOpen: (SearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier) {
        if (albums != null) {
            albumItems(albums, liked, onAlbum, onLike)
        } else {
            items(results, key = { "${it.source}/${it.id}" }) { result ->
                TwoLineRow(
                    title = result.title,
                    details =
                        stringResource(
                            R.string.result_details,
                            result.category,
                            result.sizeBytes / BYTES_PER_MB,
                            result.seeds,
                        ),
                    onClick = { onOpen(result) },
                )
                HorizontalDivider()
            }
        }
    }
}

internal fun LazyListScope.albumItems(
    albums: List<Album>,
    liked: Set<String>,
    onAlbum: (Album) -> Unit,
    onLike: (Album) -> Unit,
) {
    items(albums, key = { it.id }) { album ->
        TwoLineRow(
            title = album.title,
            details = listOf(album.artist, album.year).filter(String::isNotEmpty).joinToString(" · "),
            onClick = { onAlbum(album) },
            coverUrl = album.coverUrl,
        ) {
            LikeButton(album, album.id in liked, onLike)
        }
        HorizontalDivider()
    }
}

@Composable
internal fun Header(
    @StringRes text: Int,
) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun TwoLineRow(
    title: String,
    details: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverUrl: String? = null,
    content: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        coverUrl?.let { Cover(url = it, modifier = Modifier.size(56.dp)) }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        content()
    }
}

/** A few lines at most: on a head unit's small screen long tracker errors left no room for the results. */
@Composable
private fun ErrorText(
    message: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = message,
        color = MaterialTheme.colorScheme.error,
        maxLines = MESSAGE_LINES,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Albums from the catalog or raw releases from the trackers. */
@Composable
private fun ModeChips(
    showAlbums: Boolean,
    onShowAlbums: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = showAlbums,
            onClick = { onShowAlbums(true) },
            label = { Text(stringResource(R.string.albums)) },
        )
        FilterChip(
            selected = !showAlbums,
            onClick = { onShowAlbums(false) },
            label = { Text(stringResource(R.string.releases)) },
        )
    }
}
