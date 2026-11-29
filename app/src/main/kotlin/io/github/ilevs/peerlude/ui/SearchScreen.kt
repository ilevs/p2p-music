package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.cast.CastController
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.RecommendController
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.catalog.normalize
import io.github.ilevs.peerlude.search.SearchController
import io.github.ilevs.peerlude.search.SearchResult

private const val BYTES_PER_MB = 1_048_576f
private const val MESSAGE_LINES = 3
private const val POPULAR_SHOWN = 10
private val ARTIST_TILE_WIDTH = 104.dp

/** What the results show: the artists named in the query and then albums, the albums alone, their artists, or the
 * trackers' releases. */
private enum class Kind(
    @param:StringRes val title: Int,
) {
    Top(R.string.top),
    Albums(R.string.albums),
    Artists(R.string.artists),
    Releases(R.string.releases),
}

/** Albums from the catalog (the app picks the release), or raw releases from the tracker. */
@Composable
fun SearchScreen(
    catalog: CatalogController,
    controller: SearchController,
    recs: RecommendController,
    onAlbum: (Album) -> Unit,
    onOpen: (SearchResult) -> Unit,
    cast: CastController,
    modifier: Modifier = Modifier,
) {
    val catalogState by catalog.state.collectAsState()
    val state by controller.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(Kind.Top) }
    val showAlbums = kind != Kind.Releases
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
        SearchBar(query = query, onQuery = { query = it }, enabled = !isLoading, onSearch = search, cast = cast)
        KindChips(kind, onKind = { kind = it })
        if (isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        // A few lines at most: on a head unit's small screen long tracker errors left no room for the results.
        message?.let { ErrorText(it) }
        // An empty field shows recommendations and what was searched for before; a tap searches it again.
        if (query.isBlank()) {
            Suggestions(recs, catalog, state.queries, onQuery = {
                query = it
                search()
            }, onAlbum = onAlbum, modifier = Modifier.weight(1f))
        } else {
            SearchResults(
                albums = catalogState.albums.takeIf { showAlbums && kind != Kind.Artists },
                artists = artists(kind, catalogState.albums, query),
                onArtist = {
                    // The artist's own albums: search for the name alone.
                    query = it
                    kind = Kind.Albums
                    search()
                },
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

@Composable
private fun KindChips(
    kind: Kind,
    onKind: (Kind) -> Unit,
) {
    // Four chips are wider than a phone: they scroll.
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        Kind.entries.forEach {
            FilterChip(selected = kind == it, onClick = { onKind(it) }, label = { Text(stringResource(it.title)) })
        }
    }
}

/** Each artist of [albums] once, by their likeliest album; on top the one the [query] names. */
private fun artists(
    kind: Kind,
    albums: List<Album>,
    query: String,
): List<Album> {
    val artists = albums.distinctBy { it.artist }
    return when (kind) {
        Kind.Artists -> {
            artists
        }

        // The artist the query is (or begins), not one it merely holds: "Pink Floyd The Dark Side of the Moon" asks
        // for the album, and an artist named like the album would push the album down (CI, API 27).
        Kind.Top -> {
            artists
                .filter { normalize(query) in normalize(it.artist) }
                .sortedByDescending { artist -> albums.count { it.artist == artist.artist } }
                .take(1)
        }

        else -> {
            emptyList()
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

/** One rounded field with a magnifier, its arrow searches; casting beside it. */
@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    enabled: Boolean,
    onSearch: () -> Unit,
    cast: CastController,
) {
    // Named apart from the hint, which goes once the field has text: the remote, a screen reader and the checks
    // find the field by it.
    val name = stringResource(R.string.search_field)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = query,
            onValueChange = onQuery,
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotBlank()) {
                    Row {
                        IconButton(
                            onClick = { onQuery("") },
                        ) { Icon(Icons.Filled.Clear, stringResource(R.string.clear)) }
                        IconButton(onClick = onSearch, enabled = enabled) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.search))
                        }
                    }
                }
            },
            singleLine = true,
            shape = CircleShape,
            colors =
                TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier =
                Modifier
                    .weight(1f)
                    .semantics { contentDescription = name }
                    .remoteKeys(
                        LocalFocusManager.current,
                        LocalSoftwareKeyboardController.current,
                        LocalInputModeManager.current,
                    ),
        )
        CastButton(cast)
    }
}

/** [albums] when not null, else tracker [results]. */
@Composable
private fun SearchResults(
    albums: List<Album>?,
    artists: List<Album>,
    onArtist: (String) -> Unit,
    liked: Set<String>,
    results: List<SearchResult>,
    onAlbum: (Album) -> Unit,
    onLike: (Album) -> Unit,
    onOpen: (SearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier) {
        artistItems(artists, onArtist)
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

/** Each artist of [albums] once, by the cover of the first album of theirs, round. */
internal fun LazyListScope.artistItems(
    albums: List<Album>,
    onArtist: (String) -> Unit,
) {
    items(albums.distinctBy { it.artist }, key = { "artist/${it.artist}" }) { album ->
        TwoLineRow(
            title = album.artist,
            details = stringResource(R.string.artist),
            onClick = { onArtist(album.artist) },
            coverUrl = album.coverUrl,
            coverShape = CircleShape,
        )
        HorizontalDivider()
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
    coverShape: Shape = RectangleShape,
    content: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        coverUrl?.let { Cover(url = it, modifier = Modifier.size(56.dp).clip(coverShape)) }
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
