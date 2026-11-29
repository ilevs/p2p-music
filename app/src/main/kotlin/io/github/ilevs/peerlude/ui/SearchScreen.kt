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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.RecommendController
import io.github.ilevs.peerlude.catalog.normalize
import io.github.ilevs.peerlude.playback.linkTarget
import io.github.ilevs.peerlude.search.SearchController
import io.github.ilevs.peerlude.search.SearchResult
import kotlinx.coroutines.delay

private const val BYTES_PER_MB = 1_048_576f
private const val MESSAGE_LINES = 3
private const val CATALOG_PAUSE_MS = 500L
private const val TRACKERS_PAUSE_MS = 1_500L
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

/** Albums from the catalog (the app picks the release), or raw releases from the tracker; a pasted link opens. */
@Composable
fun SearchScreen(
    catalog: CatalogController,
    controller: SearchController,
    recs: RecommendController,
    onAlbum: (Album) -> Unit,
    onOpen: (SearchResult) -> Unit,
    onLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalogState by catalog.state.collectAsState()
    val state by controller.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(Kind.Top) }
    val showAlbums = kind != Kind.Releases
    val message = if (showAlbums) catalogState.message else state.message
    val keyboard = LocalSoftwareKeyboardController.current
    // What the results are for, and where they come from: the catalog or the trackers.
    var searched by rememberSaveable { mutableStateOf("") }
    val find = {
        searched = "$showAlbums ${query.trim()}"
        if (showAlbums) catalog.search(query.trim()) else controller.search(query.trim())
    }
    // ilia, 2026-11-29: the search runs as he types, once the typing pauses; the trackers answer 429 to one search
    // per key, so they wait longer.
    LaunchedEffect(query, showAlbums) {
        delay(if (showAlbums) CATALOG_PAUSE_MS else TRACKERS_PAUSE_MS)
        // After the pause, unless the search key or a tap searched it meanwhile; a pasted link waits for the key.
        if (query.isNotBlank() && searched != "$showAlbums ${query.trim()}" && linkTarget(query) == null) find()
    }
    val search = search@{
        // The keyboard stays up otherwise and covers the results, which the app draws under it.
        keyboard?.hide()
        linkTarget(query)?.let { return@search onLink(it) }
        if (query.isNotBlank()) {
            controller.rememberQuery(query.trim())
            // Typed on, it is searched already; again only after a failure, as MusicBrainz's 503.
            if (searched != "$showAlbums ${query.trim()}" || message != null) find()
        }
    }
    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PillField(query, { query = it }, R.string.search_field, R.string.search_hint, Modifier.fillMaxWidth(), search)
        KindChips(kind, onKind = { kind = it })
        Status(if (showAlbums) catalogState.isLoading else state.isLoading, message)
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
                onAlbum = {
                    // Typed on without the search key, the query goes to the history once it led somewhere.
                    controller.rememberQuery(query.trim())
                    onAlbum(it)
                },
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
            FilterChip(
                selected = kind == it,
                onClick = { onKind(it) },
                label = { Text(stringResource(it.title), maxLines = 1) },
            )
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

// A few lines at most: on a head unit's small screen long tracker errors left no room for the results.
@Composable
private fun Status(
    isLoading: Boolean,
    message: String?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        message?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                maxLines = MESSAGE_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
