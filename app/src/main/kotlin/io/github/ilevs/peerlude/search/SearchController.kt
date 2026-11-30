package io.github.ilevs.peerlude.search

import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.catalog.audioFolders
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.awaitBytes
import io.github.ilevs.peerlude.engine.raceFolders
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.playback.torrentAlbum
import io.github.ilevs.peerlude.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** [SearchResult.source] of a Soulseek folder. */
const val SOULSEEK = "Soulseek"

// Enough folders to show, and the most the list shows.
private const val ENOUGH_FOLDERS = 10
private const val MAX_FOLDERS = 30
private const val ALBUM_TRACKS = 3

// The file connection of a firewalled downloader (any phone behind NAT) opens about 41 s after the request.
private const val RACE_MS = 60_000L

// What the winner of a Soulseek race must send before its album replaces the one playing: a second or more of sound.
private const val OPENING_BYTES = 1L shl 20
private const val OPENING_MS = 30_000L

// The releases a user is likely to tap: the top of the list, by seeds.
private const val RELEASES_PREFETCHED = 6

data class SearchState(
    val results: List<SearchResult> = emptyList(),
    val isLoading: Boolean = false,
    val message: String? = null,
    /** The search history of both searches, newest first. */
    val queries: List<String> = emptyList(),
)

/**
 * Search on the built-in trackers, and on Soulseek when they find nothing.
 */
class SearchController(
    private val source: TorrentSource,
    private val soulseek: SoulseekEngine,
    private val engine: TorrentEngine,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableState = MutableStateFlow(SearchState(queries = settings.queries()))
    val state: StateFlow<SearchState> = mutableState.asStateFlow()

    // The files of each Soulseek folder in the results, by its result id.
    @Volatile
    private var folders = emptyMap<String, List<SoulseekFile>>()

    /** Puts [query], searched for in the catalog or on the trackers, first in the search history. */
    fun rememberQuery(query: String) {
        settings.addQuery(query)
        mutableState.update { it.copy(queries = settings.queries()) }
    }

    // The search under way: a newer one, typed on, replaces it, so a slow older answer never covers a newer one.
    private var searching: Job? = null

    fun search(query: String) {
        searching?.cancel()
        run {
            val torrents = runCatching { source.search(query) }
            val found = torrents.getOrDefault(emptyList()).sortedByDescending { it.seeds }
            if (found.isEmpty()) {
                val trackers = torrents.exceptionOrNull()?.message ?: "${source.name}: ${text(R.string.nothing_found)}"
                val (results, answer) = searchSoulseek(query)
                // Soulseek first: a long tracker error is cut off on a small screen.
                results to "$SOULSEEK: $answer. $trackers"
            } else {
                // Each on its own, so a slow tracker page or a silent magnet holds up no other.
                found.take(RELEASES_PREFETCHED).forEach { result ->
                    scope.launch(io) { runCatching { source.prefetch(result, engine) } }
                }
                found to null
            }
        }.let { searching = it }
    }

    /** The release or Soulseek folder of [result], ready to play; a folder's tracks start downloading. Blocking. */
    fun open(result: SearchResult): OpenedAlbum {
        if (result.id !in folders) return torrentAlbum(source.open(result, engine), null)
        // One user often keeps us queued for minutes; the same release under the same folder name sits with others.
        val twins = folders.values.filter { folderResult(it).title.equals(result.title, ignoreCase = true) }
        val opened = runCatching { openFolder(soulseek, twins, result.title) }
        // Users who sent nothing go below the rest, so the next tap tries someone else.
        if (opened.isFailure) {
            mutableState.update { state ->
                val sorted = state.results.sortedBy { folders[it.id]?.get(0)?.user in soulseek.failedUsers }
                state.copy(results = sorted)
            }
        }
        return opened.getOrThrow()
    }

    // Folders that match [query] as results, and what Soulseek answered, for the message.
    private fun searchSoulseek(query: String): Pair<List<SearchResult>, String> {
        val user = settings.load()
        val found =
            runCatching {
                check(user.soulseekLogin.isNotBlank()) { text(R.string.soulseek_no_login) }
                soulseek.connect(user.soulseekLogin.trim(), user.soulseekPassword, user.seeding)
                // Albums before stray tracks; stable, so a free slot and speed still lead within each.
                audioFolders(soulseek.search(query) { audioFolders(it).size >= ENOUGH_FOLDERS })
                    .sortedByDescending { it.size >= ALBUM_TRACKS }
                    .sortedBy { it[0].user in soulseek.failedUsers }
                    .take(MAX_FOLDERS)
            }
        val list = found.getOrDefault(emptyList())
        // Added to, not replaced: a search cancelled by a newer one still ends here later, and replacing would drop
        // the folders on screen (a tapped one then went to the trackers: "no element matching the predicate").
        // shortcut: the map only grows, by MAX_FOLDERS a search; clear it if sessions search thousands of times.
        folders = folders + list.associateBy(::folderId)
        val answer =
            found.exceptionOrNull()?.let { it.message ?: it.toString() }
                ?: if (list.isEmpty()) text(R.string.nothing_found) else text(R.string.soulseek_folders, list.size)
        return list.map(::folderResult) to answer
    }

    private fun run(block: () -> Pair<List<SearchResult>, String?>): Job {
        mutableState.update { it.copy(isLoading = true, message = null) }
        return scope.launch {
            val result = runCatching { withContext(io) { block() } }
            // Replaced by a newer search, which shows its own answer.
            if (result.exceptionOrNull() is CancellationException) return@launch
            mutableState.update { state ->
                result.fold(
                    onSuccess = { (results, message) ->
                        state.copy(results = results, isLoading = false, message = message)
                    },
                    onFailure = { state.copy(isLoading = false, message = it.message ?: it.toString()) },
                )
            }
        }
    }
}

/** The first of [twins] (one folder [title] at several users) to send, its tracks downloading in order. Blocking. */
internal fun openFolder(
    soulseek: SoulseekEngine,
    twins: List<List<SoulseekFile>>,
    title: String,
): OpenedAlbum {
    // Waiting on without a sender would spin forever, so say so and let the user pick another folder.
    val files =
        raceOpening(soulseek, twins)
            ?: throw IOException(text(R.string.soulseek_folder_stalled, twins.size, title))
    // In order: the user sends them one after another, so each next track is on disk before it is needed.
    files.drop(1).forEach { runCatching { soulseek.download(it) } }
    return OpenedAlbum(null, title, files.mapIndexed { i, f -> AudioFile(i, f.name, f.size, f.toUri()) })
}

/**
 * The first of [folders] whose user sends its first track's opening, or null. The race proves only that some bytes
 * came, and a winner who stops there would cut the track playing for silence; such a user is marked failed.
 */
internal fun raceOpening(
    soulseek: SoulseekEngine,
    folders: List<List<SoulseekFile>>,
): List<SoulseekFile>? {
    val files = soulseek.raceFolders(folders, RACE_MS)
    val first = files?.first()
    val opened = first != null && runCatching { soulseek.awaitOpening(first) }.isSuccess
    if (first != null && !opened) {
        soulseek.failedUsers += first.user
        soulseek.cancel(first)
    }
    return files?.takeIf { opened }
}

private fun SoulseekEngine.awaitOpening(file: SoulseekFile): Long =
    awaitBytes(file, minOf(file.size, OPENING_BYTES) - 1, OPENING_MS)

internal fun folderId(folder: List<SoulseekFile>): String = "$SOULSEEK:${folder[0].user}:${folder[0].folder}"

internal fun folderResult(folder: List<SoulseekFile>): SearchResult =
    SearchResult(
        id = folderId(folder),
        title = folder[0].folder.substringAfterLast('\\').substringAfterLast('/'),
        category = text(R.string.soulseek_folder_category, folder[0].user, folder.size),
        sizeBytes = folder.sumOf(SoulseekFile::size),
        seeds = folder[0].freeSlots,
        leeches = 0,
        source = SOULSEEK,
    )
