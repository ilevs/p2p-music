package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.LikedTrack
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.parseAlbums
import io.github.ilevs.peerlude.parseTracks
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.listAudio
import io.github.ilevs.peerlude.playback.playingIndex
import io.github.ilevs.peerlude.playback.torrentAlbum
import io.github.ilevs.peerlude.search.ARCHIVE
import io.github.ilevs.peerlude.search.InternetArchive
import io.github.ilevs.peerlude.search.SOULSEEK
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentSource
import io.github.ilevs.peerlude.search.open
import io.github.ilevs.peerlude.search.openFolder
import io.github.ilevs.peerlude.search.prefetch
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Logger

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
    val likedTracks: List<LikedTrack> = emptyList(),
    val isLoading: Boolean = false,
    val message: String? = null,
    /** The album whose [sources] were found, or null while they are searched for. */
    val sourcesOf: String? = null,
    /** Where [sourcesOf] can play from: those that sent their opening first by [starts], then the rest. */
    val sources: List<SearchResult> = emptyList(),
    /** Ms from the album's tap until each source's first track opening was on disk, by [SearchResult.id]. */
    val starts: Map<String, Long> = emptyMap(),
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

/** The automatic choice among an album's [CatalogState.sources]: all of them race, trackers and Soulseek alike. */
val AutoSource =
    SearchResult(
        id = "auto",
        title = "",
        category = "",
        sizeBytes = 0,
        seeds = 0,
        leeches = 0,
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
    /** Free audio on archive.org, raced with the trackers and Soulseek; none when null. */
    private val archive: InternetArchive? = null,
) {
    private val mutableState =
        MutableStateFlow(
            CatalogState(
                library = settings.library().map { it.album },
                liked = settings.liked(),
                likedArtists = settings.likedArtists,
                likedTracks = settings.likedTracks,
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

    // Soulseek (and Internet Archive) albums raced in this run, by catalog id: going back needs no race.
    private val soulseekAlbums = ConcurrentHashMap<String, OpenedAlbum>()

    // Counts the user's picks of an album or a source, so a race does not override a later one.
    private val picks = AtomicInteger()

    /**
     * Puts [album] in "My albums", or with [artist] its artist in "Favorite artists"; takes it out when it is
     * there.
     */
    fun toggleLike(
        album: Album,
        artist: Boolean = false,
    ) {
        if (artist) {
            val liked = state.value.likedArtists.none { it.artist == album.artist }
            settings.likedArtists = withLike(settings.likedArtists, album, liked, Album::artist)
            if (liked) settings.stampArtist(album.artist)
        } else {
            settings.setLiked(album, state.value.liked.none { it.id == album.id })
        }
        mutableState.update { it.copy(liked = settings.liked(), likedArtists = settings.likedArtists) }
    }

    /** Puts [track] in the library's "Tracks", or takes it out when it is there. */
    fun toggleLike(track: LikedTrack) {
        settings.setLiked(track, state.value.likedTracks.none { it.key == track.key })
        mutableState.update { it.copy(likedTracks = settings.likedTracks) }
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
     * Its sources race (see [SourceRace]): the first to list the album shows its tracks at once, and the first to
     * send its first track's opening plays instead, if no track of the album sounds yet.
     */
    fun open(
        album: Album,
        track: String? = null,
    ) {
        // The tapped album gets the bandwidth.
        warming?.cancel()
        mutableState.update {
            val opened = (listOf(album) + it.opened).distinctBy(Album::id).take(OPENED_KEPT)
            it.copy(
                sourcesOf = null,
                sources = emptyList(),
                starts = emptyMap(),
                picked = null,
                foldersOf = null,
                opened = opened,
            )
        }
        scope.launch(io) { mutableState.showTracks(album, tracklist(album, Long.MAX_VALUE)) }
        // A track tapped in the search, or in the liked ones by its title in the player, plays as its album opens.
        val playFile = track?.let { name -> { file: AudioFile -> file.track == name || file.title == name } }
        // A later tap of the same album starts a race of its own; this one must not switch over it.
        val pick = picks.incrementAndGet()
        val unchanged = { pick == picks.get() }
        stream.openAlbum(album.coverUrl, album.id, album.artist, album.title, playFile = playFile) {
            val race = SourceRace(album, mutableState) { !unchanged() || stream.state.value.albumId != album.id }
            enterSources(race)
            val shown = race.next(Long.MAX_VALUE) ?: throw IOException(race.failure(source.name))
            log.info { "album «${album.title}»: «${shown.opened.name}»" }
            race.shown = shown
            mutableState.update { it.copy(picked = shown.pick) }
            if (shown.startMs != null) {
                mutableState.choose(race, shown, settings, soulseekAlbums, stream.engine)
            } else {
                scope.launch { playFastest(race, shown, unchanged) }
            }
            matchTracks(album, tracklist(album, TRACKS_WAIT_MS), shown.opened)
        }
    }

    // The saved release (offline too), the trackers' best few and the Soulseek users, all at once.
    private val enterSources = { race: SourceRace ->
        val album = race.album
        settings.library().firstOrNull { it.album.id == album.id }?.let {
            race.raceSaved(stream.engine, SearchResult(it.hash, album.title, "", 0, 0, 0))
        }
        race.raceTrackers(searches, source, stream.engine)
        archive?.let { race.raceArchive(it) { tracklist(album, TRACKS_WAIT_MS) } }
        val user = settings.load()
        val raced = soulseekAlbums[album.id]
        if (raced != null) {
            race.run(SOULSEEK) { race.started(Lap(SearchResult(album.id, raced.name, "", 0, 0, 0, SOULSEEK), raced)) }
        } else if (user.soulseekLogin.isNotBlank()) {
            race.raceSoulseek(stream.soulseek, user)
        }
    }

    /**
     * Waits for the first of [race]'s sources to send its opening and plays the album from it instead of [shown],
     * unless that was [shown] itself, a track of [shown] sounds already (or sounded and waits), or the user picked
     * another source or album since (the third argument says whether not).
     * A track tapped and still waiting starts from the new source. A property, not a function: detekt caps the
     * class's functions.
     */
    private val playFastest: suspend (SourceRace, Lap, () -> Boolean) -> Unit = { race, shown, unchanged ->
        val album = race.album
        val winner = withContext(io) { race.firstStart(START_WAIT_MS) }
        // A track that sounded and now waits after a seek or a stall keeps its release: a late winner would restart
        // it from the top (CI, 2026-12-04: the vibe's track went back to 0:00 and stopped).
        val sounding = stream.playingIndex() != null || stream.currentSounded
        when {
            !unchanged() || stream.state.value.albumId != album.id -> {
                race.finish(null)
            }

            winner == null || winner.pick == shown.pick || sounding -> {
                mutableState.choose(race, shown, settings, soulseekAlbums, stream.engine)
            }

            else -> {
                // The same line as an open's: the install check reads which release the album plays from.
                log.info { "album «${album.title}»: «${winner.opened.name}», sent first" }
                mutableState.choose(race, winner, settings, soulseekAlbums, stream.engine)
                val waiting = stream.playingIndex(waiting = true)
                stream.openAlbum(album.coverUrl, album.id, album.artist, album.title, waiting) {
                    matchTracks(album, tracklist(album, TRACKS_WAIT_MS), winner.opened)
                }
            }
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
        picks.incrementAndGet()
        val track = if (stream.state.value.albumId == albumId) stream.playingIndex() else null
        // Kept for the album only once it sent the track, so a dead release does not replace a live one.
        val kept = { opened: OpenedAlbum ->
            opened.hash?.let { hash ->
                settings.addToLibrary(SavedAlbum(album, hash))
                mutableState.update { it.copy(library = settings.library().map { saved -> saved.album }) }
            }
            // The race marks the source that won it.
            if (pick != AutoSource) mutableState.update { it.copy(picked = pick) }
        }
        stream.openAlbum(album.coverUrl, album.id, album.artist, album.title, track, kept) {
            val folder = state.value.folders[pick.id]
            val opened =
                if (pick.source == ARCHIVE) {
                    val files = checkNotNull(archive).files(pick.id)
                    if (files.isEmpty()) throw IOException(text(R.string.album_not_in_release, pick.title, album.title))
                    OpenedAlbum(null, album.title, files)
                } else if (folder != null) {
                    soulseekAlbums.getOrPut(pick.id) { openFolder(stream.soulseek, listOf(folder), pick.title) }
                } else if (pick == AutoSource) {
                    val race = SourceRace(album, mutableState) { stream.state.value.albumId != album.id }
                    enterSources(race)
                    val lap = race.firstStart(START_WAIT_MS) ?: throw IOException(race.failure(source.name))
                    mutableState.choose(race, lap, settings, soulseekAlbums, stream.engine)
                    lap.opened
                } else {
                    torrentAlbum(lookInto(source, stream.engine, album, pick).getOrThrow(), album.title)
                }
            matchTracks(album, tracklist(album, TRACKS_WAIT_MS), opened)
        }
    }

    /**
     * Searches the trackers for where the album [albumId] can play from, unless that is known already, then
     * Soulseek for the users' folders with it.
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
                val items = withContext(io) { runCatching { archive?.search(album.artist, album.title) } }
                mutableState.showOthers(
                    album,
                    items
                        .getOrNull()
                        .orEmpty()
                        .filter { namesAlbum(album, it) }
                        .take(ARCHIVE_ITEMS_LISTED),
                )
            }
            val shared = withContext(io) { runCatching { findFolders(stream.soulseek, settings.load(), album) } }
            if (state.value.sourcesOf == album.id) mutableState.showFolders(album, shared.getOrDefault(emptyList()))
        }
    }

    /**
     * Writes the history with each album's .torrent, and the liked albums, artists and tracks, so another device
     * plays them offline.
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
            val tracks = JSONArray(settings.likedTracks.map { it.toJson() })
            val file =
                JSONObject()
                    .put("albums", JSONArray(albums))
                    .put("liked", liked)
                    .put("liked_artists", artists)
                    .put("liked_tracks", tracks)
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
            val tracks = parseTracks(file.optJSONArray("liked_tracks")?.toString() ?: "[]")
            tracks.reversed().forEach { settings.setLiked(it, true) }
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
                it.copy(
                    library = library,
                    liked = settings.liked(),
                    likedArtists = settings.likedArtists,
                    likedTracks = settings.likedTracks,
                )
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

// The tracker releases found for [album] and its Soulseek sources found so far, as [ranked] orders them.
// Not private: called from lambdas, and lint forbids synthetic accessors; not in the class: detekt caps its functions.
internal fun MutableStateFlow<CatalogState>.showSources(
    album: Album,
    found: List<SearchResult>,
) = update {
    // Soulseek folders and Internet Archive items found before the trackers answered stay.
    val others =
        if (it.sourcesOf ==
            album.id
        ) {
            it.sources.filter { s -> s.source == SOULSEEK || s.source == ARCHIVE }
        } else {
            emptyList()
        }
    val sources = listOf(AutoSource) + rankTorrents(album, found) + others
    it.copy(sourcesOf = album.id, sources = ranked(sources, it.starts))
}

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

// Tries the releases found for the album but those [tried] already, then those found by the artist alone, until one
// holds the album: the artist's most seeded release is often another album. The second search runs only if the first
// gave none. Not in the class: detekt caps its functions.
internal fun openRelease(
    album: Album,
    searches: SearchCache,
    source: TorrentSource,
    engine: TorrentEngine,
    tried: List<SearchResult>,
): Pair<SearchResult, TorrentHandle> {
    val searched = System.nanoTime()
    val exact = runCatching { searches.search("${album.artist} ${album.title}") }.getOrDefault(emptyList())
    val searchMs = (System.nanoTime() - searched) / NANOS_IN_MS
    log.info { "search «${album.artist} ${album.title}»: ${exact.size} found in $searchMs ms" }
    val wide by lazy { runCatching { searches.search(album.artist) } }
    val picks =
        sequence {
            yieldAll(rankTorrents(album, exact) - tried.toSet())
            yieldAll(rankTorrents(album, wide.getOrDefault(emptyList()) - exact.toSet()))
        }
    val opened =
        picks.take(MAX_RELEASES_TRIED - tried.size).firstNotNullOfOrNull { pick ->
            lookInto(source, engine, album, pick).getOrNull()?.let { pick to it }
        }
    val answers = wide.exceptionOrNull()?.let { " ${it.message}" }.orEmpty()
    return opened ?: throw IOException(text(R.string.album_not_on_trackers, album.title, source.name) + answers)
}
