package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.parseAlbums
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.listAudio
import io.github.ilevs.peerlude.playback.torrentAlbum
import io.github.ilevs.peerlude.search.SOULSEEK
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentSource
import io.github.ilevs.peerlude.search.folderResult
import io.github.ilevs.peerlude.search.open
import io.github.ilevs.peerlude.search.openFolder
import io.github.ilevs.peerlude.search.prefetch
import io.github.ilevs.peerlude.search.raceOpening
import io.github.ilevs.peerlude.text
import io.github.ilevs.peerlude.toJson
import io.github.ilevs.peerlude.toSavedAlbum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.TorrentHandle
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

// The first track of this many Soulseek users is requested at once; the first to send wins.
private const val RACE_SIZE = 5
private const val RACE_ROUNDS = 2

// Soulseek folders listed among an album's sources, besides the automatic choice.
private const val FOLDERS_LISTED = 8

// Albums the player remembers from this run; the playing track's is among the last few.
private const val OPENED_KEPT = 20
private const val MAX_RELEASES_TRIED = 6
private const val NANOS_IN_MS = 1_000_000

// An opened release waits this long for the catalog's track list, then shows its own file names.
private const val TRACKS_WAIT_MS = 3_000L

private val none = emptyList<Album>() to emptyList<FoundTrack>()

// The albums of the top tracks found, for a tap in the tracks tab.
private const val TRACKS_PREFETCHED = 3

// Shows in logcat under the tag "peerlude": which release was opened and how long each try took.
private val log = Logger.getLogger("peerlude")

data class CatalogState(
    /** What [albums] were searched for. */
    val query: String = "",
    val albums: List<Album> = emptyList(),
    val library: List<Album> = emptyList(),
    val liked: List<Album> = emptyList(),
    /** Each liked artist by an album of theirs. */
    val likedArtists: List<Album> = emptyList(),
    val isLoading: Boolean = false,
    val message: String? = null,
    /** The album whose [sources] were found, or null while they are searched for. */
    val sourcesOf: String? = null,
    /** Where [sourcesOf] can play from, the expected fastest first; Soulseek, the slowest, last. */
    val sources: List<SearchResult> = emptyList(),
    /** The source the album plays from, when it was picked in this run of the app. */
    val picked: SearchResult? = null,
    /** The tracks the catalog found for the query, each with its album. */
    val foundTracks: List<FoundTrack> = emptyList(),
    /** The catalog's track names of the albums fetched so far, by album id. */
    val tracks: Map<String, List<String>> = emptyMap(),
    /** The files of each Soulseek folder among [sources], by its result id. */
    val folders: Map<String, List<SoulseekFile>> = emptyMap(),
    /** The album whose Soulseek folders were searched for, or are being searched for. */
    val foldersOf: String? = null,
    /** Albums opened in this run, newest first: the vibe's and an artist page's are in none of the lists above. */
    val opened: List<Album> = emptyList(),
)

/** The Soulseek choice among an album's [CatalogState.sources]. */
val SoulseekSource =
    SearchResult(
        id = SOULSEEK,
        title = SOULSEEK,
        category = "",
        sizeBytes = 0,
        seeds = 0,
        leeches = 0,
        source = SOULSEEK,
    )

/** Album search in the catalog, and playing an album from a release the app picks on the tracker. */
class CatalogController(
    /** Album searches by catalog name, in the order their rows are merged. */
    private val catalogs: List<Pair<String, (String) -> List<Album>>>,
    private val source: TorrentSource,
    private val stream: StreamController,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** The catalog's track names of an album, waiting at most the given ms for another caller; empty when unknown. */
    private val tracklist: (Album, Long) -> List<String> = { _, _ -> emptyList() },
    /** The tracks named in a query, each with its album. */
    private val findTracks: (String) -> List<FoundTrack> = { emptyList() },
    /** What the search showed before, found again as the user types; none when null. */
    private val seen: SeenIndex? = null,
) {
    private val mutableState =
        MutableStateFlow(
            CatalogState(
                library = settings.library().map { it.album },
                liked = settings.liked(),
                likedArtists = settings.likedArtists,
            ),
        )
    val state: StateFlow<CatalogState> = mutableState.asStateFlow()

    private val searches = SearchCache(source)

    // The magnet of the release a tap on an album opens first, when it opens it by its magnet; see lookInto.
    private val tapMagnet = { album: Album ->
        rankTorrents(album, searches.search("${album.artist} ${album.title}"))
            .firstOrNull()
            ?.takeIf { namesAlbum(album, it) }
            ?.let(source::magnet)
    }

    // Soulseek albums raced in this run, by catalog id: their files keep downloading, so going back needs no race.
    private val soulseekAlbums = ConcurrentHashMap<String, OpenedAlbum>()

    /**
     * Puts [album] in "Мои альбомы", or with [artist] its artist in "Любимые исполнители"; takes it out when it is
     * there.
     */
    fun toggleLike(
        album: Album,
        artist: Boolean = false,
    ) {
        if (artist) {
            val liked = state.value.likedArtists.none { it.artist == album.artist }
            settings.likedArtists = withLike(settings.likedArtists, album, liked, Album::artist)
        } else {
            settings.setLiked(album, state.value.liked.none { it.id == album.id })
        }
        mutableState.update { it.copy(liked = settings.liked(), likedArtists = settings.likedArtists) }
    }

    // The search under way: a newer one, typed on, replaces it, so a slow older answer never covers a newer one.
    private var searching: Job? = null

    // The found tracks' openings being fetched; a newer search or a tap stops it.
    private var warming: Job? = null

    /**
     * Asks all catalogs at once and shows each answer as it comes, merged with those before it; fails only when
     * every catalog fails. The tracks show as soon as their catalog answers, without waiting for the albums. Then,
     * while the user looks at them, makes the search a tap would and fetches the metadata. Logs the first rows' time
     * from [typedAt], the [System.nanoTime] of the last keystroke.
     */
    fun search(
        query: String,
        typedAt: Long = System.nanoTime(),
    ) {
        searching?.cancel()
        warming?.cancel()
        mutableState.update { it.copy(query = query) }
        run {
            val (known, knownTracks) = seen?.find(query, settings.liked() + settings.library().map { it.album }) ?: none
            val shown = AtomicBoolean()
            if (known.isNotEmpty() || knownTracks.isNotEmpty()) {
                mutableState.update { it.copy(albums = known, foundTracks = knownTracks) }
                shown.logFirst(query, typedAt, "seen")
            }
            val answered = arrayOfNulls<List<Album>>(catalogs.size)
            val answers =
                coroutineScope {
                    launch {
                        val found = timed("tracks") { findTracks(query) }.getOrDefault(emptyList())
                        ensureActive()
                        val tracks = (knownTracks + found).distinctBy { it.title to it.album.id }
                        mutableState.update { it.copy(foundTracks = tracks) }
                        if (found.isNotEmpty()) shown.logFirst(query, typedAt, "tracks")
                        found.take(TRACKS_PREFETCHED).forEach { prefetch(it.album) }
                        warming =
                            scope.launch(io) {
                                val list = { album: Album -> tracklist(album, TRACKS_WAIT_MS) }
                                // One at a time, so the playing track keeps its bandwidth.
                                for (track in found.take(settings.load().tracksAhead)) {
                                    warmTrack(track, tapMagnet, stream, list) { !isActive }
                                }
                            }
                    }
                    catalogs
                        .mapIndexed { i, (name, catalog) ->
                            async {
                                timed(name) { catalog(query) }.onSuccess { albums ->
                                    // A newer search replaced this one while the catalog answered.
                                    ensureActive()
                                    // Under the lock, so a merge of fewer answers never comes after one of more.
                                    synchronized(answered) {
                                        answered[i] = albums
                                        val merged = mergeAlbums(listOf(known) + answered.filterNotNull())
                                        mutableState.update { it.copy(albums = merged) }
                                        if (albums.isNotEmpty()) shown.logFirst(query, typedAt, name)
                                    }
                                }
                            }
                        }.awaitAll()
                }
            val failures = answers.mapNotNull { it.exceptionOrNull() }
            // Offline, what was seen before still shows.
            if (failures.size == answers.size && known.isEmpty() && knownTracks.isEmpty()) {
                throw IOException(failures.joinToString("; ") { it.message ?: "$it" })
            }
            seen?.add(state.value.albums, state.value.foundTracks)
            // Each on its own, so a slow tracker or a silent magnet holds up no other album.
            albumsAhead(state.value.albums, state.value.foundTracks.take(TRACKS_PREFETCHED)).forEach(::prefetch)
            null
        }.let { searching = it }
    }

    /**
     * Fetches the opening of a track from the release a tap would open, until the second argument says stop; see
     * [warmTrack]. Blocking. A property, not a function: detekt caps the class's functions.
     */
    val warm: (FoundTrack, () -> Boolean) -> Boolean? = { track, stop ->
        warmTrack(track, tapMagnet, stream, { tracklist(it, TRACKS_WAIT_MS) }, stop)
    }

    /**
     * Fetches [album]'s track list, so it shows the moment the album is tapped, and makes the search a tap would and
     * fetches its release's metadata, in the background.
     */
    fun prefetch(album: Album) {
        scope.launch(io) { mutableState.showTracks(album, tracklist(album, Long.MAX_VALUE)) }
        scope.launch(io) {
            val started = System.nanoTime()
            // The release a tap opens first, when it opens it by its magnet; see lookInto.
            val pick = runCatching { rankTorrents(album, searches.search("${album.artist} ${album.title}")) }
            val first = pick.getOrNull()?.firstOrNull()?.takeIf { namesAlbum(album, it) }
            val magnet = runCatching { first?.let { source.prefetch(it, stream.engine) } }
            val ms = (System.nanoTime() - started) / NANOS_IN_MS
            log.info { "prefetch «${album.title}»: ${first?.source} «${first?.title}» $magnet in $ms ms" }
        }
    }

    /**
     * Opens from the library when the album was played before (works offline), else from a new release.
     * The search runs as part of the player's open, so the player shows this album loading, then its tracks
     * or the reason it was not found; the track before plays on until one of the new tracks is tapped.
     * Soulseek only when the trackers have no release that holds the album, or fail.
     */
    fun open(
        album: Album,
        track: String? = null,
    ) {
        // The tapped album gets the bandwidth.
        warming?.cancel()
        mutableState.update {
            val opened = (listOf(album) + it.opened).distinctBy(Album::id).take(OPENED_KEPT)
            it.copy(sourcesOf = null, sources = emptyList(), picked = null, foldersOf = null, opened = opened)
        }
        scope.launch(io) { mutableState.showTracks(album, tracklist(album, Long.MAX_VALUE)) }
        // A track tapped in the search plays as soon as its album opens.
        val playFile = track?.let { name -> { file: AudioFile -> file.track == name } }
        stream.openAlbum(album.coverUrl, album.id, album.artist, album.title, playFile = playFile) {
            val torrent = runCatching { openTorrent(album) }
            val why = torrent.exceptionOrNull()?.let { it.message ?: it.toString() }
            val opened =
                torrent.getOrNull() ?: soulseekAlbums.getOrPut(album.id) {
                    soulseekAlbum(stream.soulseek, settings.load(), album, checkNotNull(why))
                }
            if (opened.hash == null) mutableState.update { it.copy(picked = SoulseekSource) }
            log.info { "album «${album.title}»: «${opened.name}»" }
            matchTracks(album, tracklist(album, TRACKS_WAIT_MS), opened)
        }
    }

    /**
     * Opens the album [albumId] from [pick], one of its [CatalogState.sources], and keeps that release for it.
     * A track of the album playing now goes on until the new source has the same track ready, then plays from it.
     */
    fun playFrom(
        albumId: String,
        pick: SearchResult,
    ) {
        val album = findAlbum(settings, state.value.albums + state.value.opened, albumId) ?: return
        val track = if (stream.state.value.albumId == albumId) stream.playingIndex() else null
        // Kept for the album only once it sent the track, so a dead release does not replace a live one.
        val kept = { opened: OpenedAlbum ->
            opened.hash?.let { hash ->
                settings.addToLibrary(SavedAlbum(album, hash))
                mutableState.update { it.copy(library = settings.library().map { saved -> saved.album }) }
            }
            mutableState.update { it.copy(picked = pick) }
        }
        stream.openAlbum(album.coverUrl, album.id, album.artist, album.title, track, kept) {
            val folder = state.value.folders[pick.id]
            val opened =
                if (folder != null) {
                    soulseekAlbums.getOrPut(pick.id) { openFolder(stream.soulseek, listOf(folder), pick.title) }
                } else if (pick.source == SOULSEEK) {
                    soulseekAlbums.getOrPut(album.id) {
                        soulseekAlbum(stream.soulseek, settings.load(), album, text(R.string.source_picked, SOULSEEK))
                    }
                } else {
                    torrentAlbum(lookInto(source, stream.engine, album, pick).getOrThrow(), album.title)
                }
            matchTracks(album, tracklist(album, TRACKS_WAIT_MS), opened)
        }
    }

    /**
     * Searches the trackers for where the album [albumId] can play from, unless that is known already, then
     * Soulseek for the users' folders with it, which come after the automatic Soulseek choice.
     */
    fun findSources(albumId: String) {
        // Opening the album already listed its releases; its Soulseek folders are searched for at the first look.
        if (state.value.sourcesOf == albumId && state.value.foldersOf == albumId) return
        val album = findAlbum(settings, state.value.albums + state.value.opened, albumId) ?: return
        mutableState.update { it.copy(foldersOf = album.id) }
        scope.launch {
            if (state.value.sourcesOf != album.id) {
                val found = withContext(io) { runCatching { searches.search("${album.artist} ${album.title}") } }
                mutableState.showSources(album, found.getOrDefault(emptyList()))
            }
            val shared = withContext(io) { runCatching { findFolders(stream.soulseek, settings.load(), album) } }
            val folders = shared.getOrDefault(emptyList())
            mutableState.update { state ->
                if (state.sourcesOf != album.id) return@update state
                val listed = folders.map(::folderResult)
                val byId = listed.map(SearchResult::id).zip(folders)
                state.copy(sources = state.sources + listed, folders = state.folders + byId)
            }
        }
    }

    // The saved release, else a new one; saved only once the torrent proved to hold the album.
    private fun openTorrent(album: Album): OpenedAlbum {
        val saved = settings.library().firstOrNull { it.album.id == album.id }
        // Older versions saved releases that do not hold the album; such a one is searched for again.
        val kept = runCatching { saved?.let { torrentAlbum(stream.engine.handle(it.hash), album.title) } }
        val opened =
            kept.getOrNull()
                ?: torrentAlbum(openRelease(album, searches, source, stream.engine, mutableState), album.title)
        settings.addToLibrary(SavedAlbum(album, checkNotNull(opened.hash)))
        mutableState.update { it.copy(library = settings.library().map { saved -> saved.album }) }
        return opened
    }

    /**
     * Writes the history with each album's .torrent, and the liked albums and artists, so another device plays them
     * offline.
     */
    fun exportLibrary(output: OutputStream) {
        run {
            val albums =
                settings.library().map { saved ->
                    val torrent = File(stream.engine.torrentsDir, "${saved.hash}.torrent").takeIf { it.exists() }
                    saved.toJson().put("torrent", torrent?.readBytes()?.let(Base64.getEncoder()::encodeToString))
                }
            val liked = JSONArray(settings.liked().map { it.toJson() })
            val artists = JSONArray(settings.likedArtists.map { it.toJson() })
            val file =
                JSONObject().put("albums", JSONArray(albums)).put("liked", liked).put("liked_artists", artists)
            output.use { it.write(file.toString().toByteArray()) }
            text(R.string.albums_saved, albums.size)
        }
    }

    /** Adds albums from an export file; their .torrent files are checked and cached. */
    fun importLibrary(input: InputStream) {
        run {
            val file = JSONObject(input.use { String(it.readBytes()) })
            // Files from before likes have no "liked".
            val liked = parseAlbums(file.optJSONArray("liked")?.toString() ?: "[]")
            liked.reversed().forEach { settings.setLiked(it, true) }
            val artists = parseAlbums(file.optJSONArray("liked_artists")?.toString() ?: "[]")
            settings.likedArtists = (artists + settings.likedArtists).distinctBy { it.artist }
            val albums = file.getJSONArray("albums")
            // Oldest first, so the file's order survives addToLibrary putting each one on top.
            for (i in albums.length() - 1 downTo 0) {
                val item = albums.getJSONObject(i)
                val torrent = item.optString("torrent").takeIf(String::isNotEmpty)
                val hash =
                    torrent?.let {
                        stream.engine
                            .openTorrent(Base64.getDecoder().decode(it))
                            .infoHash()
                            .toHex()
                    }
                settings.addToLibrary(item.toSavedAlbum().let { if (hash != null) it.copy(hash = hash) else it })
            }
            val library = settings.library().map { it.album }
            mutableState.update {
                it.copy(library = library, liked = settings.liked(), likedArtists = settings.likedArtists)
            }
            text(R.string.albums_added, albums.length())
        }
    }

    // The block returns a message for the user, or null.
    private fun run(block: suspend () -> String?): Job {
        mutableState.update { it.copy(isLoading = true, message = null) }
        return scope.launch {
            val result = runCatching { withContext(io) { block() } }
            // Replaced by a newer search, which shows its own answer.
            if (result.exceptionOrNull() is CancellationException) return@launch
            val message = result.getOrElse { it.message ?: it.toString() }
            mutableState.update { it.copy(isLoading = false, message = message) }
        }
    }
}

/** [albums] with [album] first when [liked], else without it; [key] tells which entry is the same one. */
internal fun withLike(
    albums: List<Album>,
    album: Album,
    liked: Boolean,
    key: (Album) -> String,
): List<Album> {
    val others = albums.filterNot { key(it) == key(album) }
    return if (liked) listOf(album) + others else others
}

// An album played before is in the history; one that only Soulseek had is still in the search results.
internal fun findAlbum(
    settings: SettingsStore,
    found: List<Album>,
    id: String,
): Album? = settings.library().firstOrNull { it.album.id == id }?.album ?: found.firstOrNull { it.id == id }

// The tracker releases found for [album], the expected fastest first, then Soulseek, which takes the longest.
// Not private: called from lambdas, and lint forbids synthetic accessors; not in the class: detekt caps its functions.
internal fun MutableStateFlow<CatalogState>.showSources(
    album: Album,
    found: List<SearchResult>,
) = update { it.copy(sourcesOf = album.id, sources = rankTorrents(album, found) + SoulseekSource) }

internal fun MutableStateFlow<CatalogState>.showTracks(
    album: Album,
    tracks: List<String>,
) {
    if (tracks.isNotEmpty()) update { it.copy(tracks = it.tracks + (album.id to tracks)) }
}

// [opened]'s files in the catalog's order and names; the install check reads the log line as a metric.
internal fun matchTracks(
    album: Album,
    tracks: List<String>,
    opened: OpenedAlbum,
): OpenedAlbum {
    val started = System.nanoTime()
    val matched = withTracks(album, tracks, opened)
    val ms = (System.nanoTime() - started) / NANOS_IN_MS
    log.info { "match «${album.title}»: ${matched.files.count { it.track != null }}/${tracks.size} in $ms ms" }
    return matched
}

// The handle of [pick] if it holds the album, else why not: a release that fails to open is one more miss.
internal fun lookInto(
    source: TorrentSource,
    engine: TorrentEngine,
    album: Album,
    pick: SearchResult,
): Result<TorrentHandle> {
    val started = System.nanoTime()
    val opened =
        runCatching {
            // A release named after the album opens the usual way; the rest are only looked into,
            // and their .torrent answers at once where a magnet can take its whole wait.
            val handle =
                if (namesAlbum(album, pick)) source.open(pick, engine) else engine.openTorrent(source.torrentFile(pick))
            handle.also { listAudio(it, album.title) }
        }
    val ms = (System.nanoTime() - started) / NANOS_IN_MS
    log.info { "open ${pick.source} «${pick.title}» (seeds ${pick.seeds}): $opened in $ms ms" }
    return opened
}

/**
 * Races the first track of the best few Soulseek users that have [album] in a folder of its own; the winner
 * sends the rest of the album right after it, so the next track is on disk before it is needed.
 * [why] says what the trackers said, or why Soulseek was picked.
 */
internal fun soulseekAlbum(
    soulseek: SoulseekEngine,
    user: UserSettings,
    album: Album,
    why: String,
): OpenedAlbum {
    connectSoulseek(soulseek, user, why)
    val folders =
        soulseekFolders(
            album,
            soulseek.search("${album.artist} ${album.title}") { enoughToRace(album, it, RACE_SIZE) },
        ).sortedBy { it[0].user in soulseek.failedUsers }
    if (folders.isEmpty()) throw IOException(text(R.string.album_not_on_soulseek, why, album.title))
    val tracks =
        folders
            .take(RACE_SIZE * RACE_ROUNDS)
            .chunked(RACE_SIZE)
            .firstNotNullOfOrNull { round -> raceOpening(soulseek, round) }
            ?: throw IOException(text(R.string.album_soulseek_busy, why, album.title))
    tracks.drop(1).forEach { runCatching { soulseek.download(it) } }
    return OpenedAlbum(null, album.title, tracks.mapIndexed { i, f -> AudioFile(i, f.name, f.size, f.toUri()) })
}

// The users' Soulseek folders with [album], the best first, as [soulseekFolders] ranks them. Blocking. Not private:
// called from a lambda, and lint forbids synthetic accessors.
internal fun findFolders(
    soulseek: SoulseekEngine,
    user: UserSettings,
    album: Album,
): List<List<SoulseekFile>> {
    connectSoulseek(soulseek, user, SOULSEEK)
    val files = soulseek.search("${album.artist} ${album.title}") { enoughToRace(album, it, FOLDERS_LISTED) }
    return soulseekFolders(album, files).sortedBy { it[0].user in soulseek.failedUsers }.take(FOLDERS_LISTED)
}

internal fun connectSoulseek(
    soulseek: SoulseekEngine,
    user: UserSettings,
    why: String,
) {
    if (user.soulseekLogin.isBlank()) throw IOException(text(R.string.album_soulseek_no_login, why))
    soulseek.connect(user.soulseekLogin.trim(), user.soulseekPassword, user.seeding)
}

// Tries the releases found for the album, then those found by the artist alone, until one holds the album:
// the artist's most seeded release is often another album. The second search runs only if the first gave none.
// Not in the class: detekt caps its functions.
internal fun openRelease(
    album: Album,
    searches: SearchCache,
    source: TorrentSource,
    engine: TorrentEngine,
    state: MutableStateFlow<CatalogState>,
): TorrentHandle {
    val searched = System.nanoTime()
    val exact = runCatching { searches.search("${album.artist} ${album.title}") }.getOrDefault(emptyList())
    val searchMs = (System.nanoTime() - searched) / NANOS_IN_MS
    log.info { "search «${album.artist} ${album.title}»: ${exact.size} found in $searchMs ms" }
    state.showSources(album, exact)
    val wide by lazy { runCatching { searches.search(album.artist) } }
    val picks =
        sequence {
            yieldAll(rankTorrents(album, exact))
            yieldAll(rankTorrents(album, wide.getOrDefault(emptyList()) - exact.toSet()))
        }
    val opened =
        picks.take(MAX_RELEASES_TRIED).firstNotNullOfOrNull { pick ->
            lookInto(source, engine, album, pick).getOrNull()?.also {
                state.update { it.copy(picked = pick) }
            }
        }
    val answers = wide.exceptionOrNull()?.let { " ${it.message}" }.orEmpty()
    return opened ?: throw IOException(text(R.string.album_not_on_trackers, album.title, source.name) + answers)
}
