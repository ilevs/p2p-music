package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.FoundTrack
import io.github.ilevs.peerlude.catalog.RecommendController
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.catalog.newReleases
import io.github.ilevs.peerlude.catalog.normalize
import io.github.ilevs.peerlude.catalog.unheard
import io.github.ilevs.peerlude.playback.linkTarget
import kotlinx.coroutines.delay

private const val MESSAGE_LINES = 3
private const val CATALOG_PAUSE_MS = 300L
private const val SHOWN = 10
private val ARTIST_TILE_WIDTH = 104.dp
private val ALBUM_TILE_WIDTH = 128.dp

/** What the results show: the artists named in the query and then albums, the albums alone, their artists, or the
 * tracks. The trackers' raw releases are on the debug screen. */
private enum class Kind(
    @param:StringRes val title: Int,
) {
    Top(R.string.top),
    Albums(R.string.albums),
    Artists(R.string.artists),
    Tracks(R.string.tracks),
}

/** Albums from the catalog, the app picks the release; a pasted link opens. */
@Composable
fun SearchScreen(
    catalog: CatalogController,
    recs: RecommendController,
    onAlbum: (Album) -> Unit,
    onArtist: (String) -> Unit,
    onLink: (String) -> Unit,
    onTrack: (FoundTrack) -> Unit,
    onWarm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalogState by catalog.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(Kind.Top) }
    val keyboard = LocalSoftwareKeyboardController.current
    // What the results are for.
    var searched by rememberSaveable { mutableStateOf("") }
    // When the query last changed: ilia's goal is rows under a second from there (2026-11-30).
    var typedAt by remember { mutableLongStateOf(System.nanoTime()) }
    val find = {
        searched = query.trim()
        catalog.search(query.trim(), typedAt)
    }
    // On opening and on starting a new query, so the search finds its connections open.
    val warm by rememberUpdatedState(onWarm)
    LaunchedEffect(query.isBlank()) { warm() }
    // ilia, 2026-11-29: the search runs as he types, once the typing pauses.
    LaunchedEffect(query) {
        typedAt = System.nanoTime()
        delay(CATALOG_PAUSE_MS)
        // After the pause, unless the search key or a tap searched it meanwhile; a pasted link waits for the key.
        if (query.isNotBlank() && searched != query.trim() && linkTarget(query) == null) find()
    }
    val search = search@{
        // The keyboard stays up otherwise and covers the results, which the app draws under it.
        keyboard?.hide()
        linkTarget(query)?.let { return@search onLink(it) }
        if (query.isNotBlank()) {
            // Typed on, it is searched already; again only after a failure, as MusicBrainz's 503.
            if (searched != query.trim() || catalogState.message != null) find()
        }
    }
    // Heard words search at once, timed from the recognizer's answer as typing is from the last keystroke.
    val voice =
        rememberVoiceSearch {
            query = it
            typedAt = System.nanoTime()
            search()
        }
    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchField(query, { query = it }, search, voice)
        KindChips(kind, onKind = { kind = it })
        Status(catalogState.isLoading, catalogState.message)
        // An empty field shows recommendations; a tap on an artist searches their albums.
        if (query.isBlank()) {
            ClipboardLink(onLink)
            Suggestions(recs, catalog, onQuery = {
                query = it
                search()
            }, onAlbum = onAlbum, modifier = Modifier.weight(1f))
        } else {
            SearchResults(
                albums = catalogState.albums.takeIf { kind == Kind.Top || kind == Kind.Albums }.orEmpty(),
                artists = artists(kind, catalogState.albums, query),
                tracks = catalogState.foundTracks.takeIf { kind == Kind.Tracks }.orEmpty(),
                onArtist = onArtist,
                catalog = catalog,
                onAlbum = onAlbum,
                onTrack = onTrack,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The search field, whose hints take turns: music first, a friend's link among them; beside it a microphone where
 * the device recognizes speech. The remote reaches it by right from an empty field.
 */
@Composable
private fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onVoice: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val mic = remember { FocusRequester() }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PillField(
            query,
            onQuery,
            R.string.search_field,
            R.string.search_hint,
            // A text field keeps right for its cursor.
            Modifier.weight(1f).onPreviewKeyEvent {
                val toMic =
                    onVoice != null &&
                        query.isBlank() &&
                        it.type == KeyEventType.KeyDown &&
                        it.key == Key.DirectionRight
                if (toMic) mic.requestFocus()
                toMic
            },
            onSearch,
            R.array.search_hints,
        )
        onVoice?.let {
            IconButton(onClick = it, modifier = Modifier.focusRequester(mic)) {
                Icon(painterResource(R.drawable.ic_voice_search), stringResource(R.string.voice_search))
            }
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

        Kind.Albums, Kind.Tracks -> {
            emptyList()
        }
    }
}

/**
 * New releases the user is likely to like, artists for the user (a tap searches their albums), then albums of those
 * artists. Albums and artists already in the history or the likes are left out: these are for what was not heard.
 */
@Composable
private fun Suggestions(
    recs: RecommendController,
    catalog: CatalogController,
    onQuery: (String) -> Unit,
    onAlbum: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by recs.state.collectAsState()
    val catalogState by catalog.state.collectAsState()
    val heard = catalogState.library + catalogState.liked
    val fresh = newReleases(state.newReleases, "", heard).take(SHOWN)
    val discover = unheard(state.discover, heard).filterNot { album -> fresh.any { it.id == album.id } }.take(SHOWN)
    val liked = catalogState.liked.map { it.id }.toSet()
    val columns = albumColumns()
    LazyColumn(modifier = modifier) {
        if (fresh.isNotEmpty()) {
            item { Header(R.string.new_releases) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(fresh, key = { it.id }) { album ->
                        AlbumTile(album, onClick = { onAlbum(album) }, modifier = Modifier.width(ALBUM_TILE_WIDTH))
                    }
                }
            }
        }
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
        if (discover.isNotEmpty()) item { Header(R.string.not_heard_yet) }
        albumItems(discover, liked, onAlbum, catalog::toggleLike, columns)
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

@Composable
private fun SearchResults(
    albums: List<Album>,
    artists: List<Album>,
    onArtist: (String) -> Unit,
    catalog: CatalogController,
    onAlbum: (Album) -> Unit,
    tracks: List<FoundTrack>,
    onTrack: (FoundTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    val columns = albumColumns()
    LazyColumn(modifier = modifier) {
        artistItems(artists, state.likedArtists.map { it.artist }.toSet(), onArtist) { catalog.toggleLike(it, true) }
        albumItems(albums, state.liked.map { it.id }.toSet(), onAlbum, catalog::toggleLike, columns)
        items(tracks, key = { "track/${it.album.id}/${it.title}" }) { track ->
            TwoLineRow(
                title = track.title,
                details = "${track.album.artist} · ${track.album.title}",
                onClick = { onTrack(track) },
                coverUrl = track.album.coverUrl,
            )
            HorizontalDivider()
        }
    }
}
