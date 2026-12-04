package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.prefetchStart
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.playback.torrentAlbum
import io.github.ilevs.peerlude.search.ARCHIVE
import io.github.ilevs.peerlude.search.InternetArchive
import io.github.ilevs.peerlude.search.OPENING_BYTES
import io.github.ilevs.peerlude.search.SOULSEEK
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentSource
import io.github.ilevs.peerlude.search.folderId
import io.github.ilevs.peerlude.search.folderResult
import io.github.ilevs.peerlude.search.raceOpening
import io.github.ilevs.peerlude.text
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Logger
import kotlin.concurrent.thread

// The first track of this many Soulseek users is requested at once; the first to send wins.
internal const val RACE_SIZE = 5
internal const val RACE_ROUNDS = 2

// Soulseek folders listed among an album's sources, besides the automatic choice.
internal const val FOLDERS_LISTED = 8

// Tracker releases named after the album that fetch their first track's opening at once.
private const val RACED_TORRENTS = 3

// How long a source may take to send its first track's opening before it is out of the race.
internal const val START_WAIT_MS = 60_000L
private const val POLL_MS = 250L
private const val NANOS_IN_MS = 1_000_000

private val log = Logger.getLogger("peerlude")

/**
 * A source of an album as the race saw it: [opened] lists its files, and [startMs], when not null, says how many ms
 * after the tap its first track's opening was on disk. [chosen] runs when it plays, [lost] when another one does.
 */
internal data class Lap(
    val pick: SearchResult,
    val opened: OpenedAlbum,
    val startMs: Long? = null,
    val chosen: () -> Unit = {},
    val lost: () -> Unit = {},
)

/**
 * The sources of [album], tracker releases and Soulseek users alike, each fetching its first track's opening at
 * once: whichever has it on disk first is the fastest to sound, whatever its seeds or speed on paper promised
 * (a Rutor release with one seed opened at once and then sent nothing, while Soulseek users were never asked:
 * ilia, 2026-11-30). Each runner is a thread of its own; [next] hands their laps over in the order they came.
 * [stop] is the user leaving the album.
 */
internal class SourceRace(
    val album: Album,
    val state: MutableStateFlow<CatalogState>,
    private val stop: () -> Boolean,
) {
    private val laps = LinkedBlockingQueue<Lap>()
    private val running = AtomicInteger()
    private val begun = System.nanoTime()
    private val started = mutableListOf<Lap>()
    private val errors = ConcurrentHashMap.newKeySet<String>()

    /** The torrents the race opened, by info hash. */
    val hashes: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The lap whose tracks the player lists while the race goes on; the player may be reading it. */
    @Volatile
    var shown: Lap? = null

    /** Why Soulseek gave nothing, as a string that takes the trackers' answer and the album; null if it did. */
    @Volatile
    var soulseekMiss: Int? = R.string.album_soulseek_no_login

    @Volatile
    private var over = false

    val isOver: Boolean get() = over || stop()

    /** Runs [block] on a thread of its own; its failure only takes it out of the race, with its reason kept. */
    fun run(
        name: String,
        block: () -> Unit,
    ) {
        running.incrementAndGet()
        thread(isDaemon = true, name = "race $name") {
            runCatching(block).onFailure {
                log.info { "race «${album.title}» $name: $it" }
                errors += it.message ?: it.toString()
            }
            running.decrementAndGet()
            laps.put(TickLap)
        }
    }

    fun listed(
        pick: SearchResult,
        opened: OpenedAlbum,
    ) = laps.put(Lap(pick, opened))

    fun started(lap: Lap) {
        val ms = (System.nanoTime() - begun) / NANOS_IN_MS
        val done = lap.copy(startMs = ms)
        synchronized(started) { started += done }
        log.info { "race «${album.title}»: ${lap.pick.source} «${lap.pick.title}» sent its opening in $ms ms" }
        state.update {
            val starts = it.starts + (lap.pick.id to ms)
            it.copy(starts = starts, sources = if (it.sourcesOf == album.id) ranked(it.sources, starts) else it.sources)
        }
        // Too late: another source plays already.
        if (over) done.lost() else laps.put(done)
    }

    /** The next lap, waiting at most [timeoutMs]; null after that or once every runner is done. */
    fun next(timeoutMs: Long): Lap? {
        // Long.MAX_VALUE ms would overflow into the past.
        val now = System.currentTimeMillis()
        val deadline = if (timeoutMs > Long.MAX_VALUE - now) Long.MAX_VALUE else now + timeoutMs
        var lap: Lap? = null
        var ended = false
        while (lap == null && !ended && System.currentTimeMillis() < deadline) {
            val got = laps.poll(POLL_MS, TimeUnit.MILLISECONDS)
            if (got != null && got !== TickLap) lap = got else ended = running.get() == 0 && laps.isEmpty()
        }
        return lap
    }

    /** The first lap to send its opening, or null if none does in [timeoutMs] or the user left. */
    fun firstStart(timeoutMs: Long): Lap? {
        var first = synchronized(started) { started.firstOrNull() }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (first == null && !stop()) {
            val lap = next(deadline - System.currentTimeMillis()) ?: break
            if (lap.startMs != null) first = lap
        }
        return first
    }

    /** Ends the race; with [lap] playing, it gets the rest of its album and the others drop what they sent. */
    fun finish(lap: Lap?) {
        over = true
        lap ?: return
        lap.chosen()
        synchronized(started) { started.filter { it.pick != lap.pick }.forEach { it.lost() } }
    }

    /** What to tell the user when no source holds the album. */
    fun failure(trackers: String): String {
        val why = errors.joinToString(" ").ifEmpty { text(R.string.album_not_on_trackers, album.title, trackers) }
        return soulseekMiss?.let { text(it, why, album.title) } ?: why
    }
}

// Wakes [SourceRace.next] when a runner ends; never handed out.
private val TickLap = Lap(SearchResult("", "", "", 0, 0, 0), OpenedAlbum(null, "", emptyList()))

/** Races the release saved for the album, [pick] by its hash: it lists at once, and sends at once when cached. */
internal fun SourceRace.raceSaved(
    engine: TorrentEngine,
    pick: SearchResult,
) = run("saved") { raceOpened(engine, pick, torrentAlbum(engine.handle(pick.id), album.title)) }

/**
 * Searches the trackers and races the best few releases named after the album. When none of them holds it, the
 * other releases found, by the album and then by the artist alone, are tried one after another, as before.
 */
internal fun SourceRace.raceTrackers(
    searches: SearchCache,
    source: TorrentSource,
    engine: TorrentEngine,
) = run("trackers") {
    val found = searches.search("${album.artist} ${album.title}")
    state.showSources(album, found)
    val raced = rankTorrents(album, found).filter { namesAlbum(album, it) }.take(RACED_TORRENTS)
    val tried = CountDownLatch(raced.size)
    val held = AtomicBoolean()
    val onTried = { holds: Boolean ->
        if (holds) held.set(true)
        tried.countDown()
    }
    raced.forEach { pick -> run(pick.title) { raceRelease(source, engine, pick, onTried) } }
    tried.await()
    if (!held.get()) {
        val (pick, handle) = openRelease(album, searches, source, engine, raced)
        raceOpened(engine, pick, torrentAlbum(handle, album.title))
    }
}

// Opens [pick] and races it; [tried] hears at once whether it holds the album, before its opening is fetched.
private fun SourceRace.raceRelease(
    source: TorrentSource,
    engine: TorrentEngine,
    pick: SearchResult,
    tried: (Boolean) -> Unit,
) {
    val opened = runCatching { torrentAlbum(lookInto(source, engine, album, pick).getOrThrow(), album.title) }
    tried(opened.isSuccess)
    // A release that does not hold the album is no reason to tell the user anything.
    opened.onSuccess { raceOpened(engine, pick, it) }
}

private fun SourceRace.raceOpened(
    engine: TorrentEngine,
    pick: SearchResult,
    opened: OpenedAlbum,
) {
    val hash = checkNotNull(opened.hash)
    hashes += hash
    listed(pick, opened)
    val ref = TorrentRef(hash, opened.files.first().index)
    if (prefetchStart(engine, ref, START_WAIT_MS) { isOver }) started(Lap(pick, opened))
}

/**
 * Searches Soulseek and races the first track of the best few users with the album in a folder of its own; the
 * winner sends the rest of the album only once it plays. The users found join the album's sources.
 */
internal fun SourceRace.raceSoulseek(
    soulseek: SoulseekEngine,
    user: UserSettings,
) = run(SOULSEEK) {
    soulseekMiss = null
    connectSoulseek(soulseek, user, SOULSEEK)
    val found = soulseek.search("${album.artist} ${album.title}") { enoughToRace(album, it, RACE_SIZE) }
    val folders = soulseekFolders(album, found).sortedBy { it[0].user in soulseek.failedUsers }
    if (folders.isEmpty()) soulseekMiss = R.string.album_not_on_soulseek
    state.showFolders(album, folders.take(FOLDERS_LISTED))
    val files =
        folders
            .take(RACE_SIZE * RACE_ROUNDS)
            .chunked(RACE_SIZE)
            .firstNotNullOfOrNull { round -> if (isOver) null else raceOpening(soulseek, round) }
    if (files == null) {
        if (folders.isNotEmpty()) soulseekMiss = R.string.album_soulseek_busy
        return@run
    }
    val folder = folders.first { it[0] == files[0] }
    val opened = OpenedAlbum(null, album.title, files.mapIndexed { i, f -> AudioFile(i, f.name, f.size, f.toUri()) })
    started(
        Lap(
            folderResult(folder),
            opened,
            chosen = { files.drop(1).forEach { runCatching { soulseek.download(it) } } },
            lost = { soulseek.cancel(files[0]) },
        ),
    )
}

// Internet Archive items named after the album whose files are listed; the first with free audio races.
private const val ARCHIVE_ITEMS_TRIED = 3

/**
 * Searches the Internet Archive and races the first item named after the album that has free audio: its first
 * track's opening is fetched over HTTP, and the player streams the rest from archive.org. The items found join
 * the album's sources.
 */
internal fun SourceRace.raceArchive(archive: InternetArchive) =
    run(ARCHIVE) {
        val found = archive.search(album.artist, album.title).filter { namesAlbum(album, it) }
        state.showOthers(album, found)
        val (pick, files) =
            found
                .take(ARCHIVE_ITEMS_TRIED)
                .firstNotNullOfOrNull { item -> archive.files(item.id).takeIf { it.isNotEmpty() }?.let { item to it } }
                ?: return@run
        val opened = OpenedAlbum(null, album.title, files)
        listed(pick, opened)
        archive.opening(checkNotNull(files[0].uri), OPENING_BYTES)
        if (!isOver) started(Lap(pick, opened))
    }

/**
 * Ends [race] with [lap] playing: a release is kept for the album, so it opens offline next time; a Soulseek album
 * is kept for this run in [soulseekAlbums], its files still downloading. The releases that lost leave [engine] with
 * the openings they fetched, unless the history holds them: three releases an album filled an emulator's disk (CI).
 */
internal fun MutableStateFlow<CatalogState>.choose(
    race: SourceRace,
    lap: Lap,
    settings: SettingsStore,
    soulseekAlbums: MutableMap<String, OpenedAlbum>,
    engine: TorrentEngine,
) {
    race.finish(lap)
    val hash = lap.opened.hash
    if (hash == null) {
        soulseekAlbums[race.album.id] = lap.opened
    } else {
        settings.addToLibrary(SavedAlbum(race.album, hash))
    }
    val keep = settings.library().map { it.hash } + listOfNotNull(hash, race.shown?.opened?.hash)
    val lost = race.hashes - keep.toSet()
    if (lost.isNotEmpty()) thread(isDaemon = true, name = "race cleanup") { engine.remove(lost) }
    update { it.copy(picked = lap.pick, library = settings.library().map { saved -> saved.album }) }
}

/** Adds the Soulseek [folders] of [album] to its sources, once each. */
internal fun MutableStateFlow<CatalogState>.showFolders(
    album: Album,
    folders: List<List<SoulseekFile>>,
) = update { state ->
    val listed = folders.filter { folder -> state.sourcesOf != album.id || state.sources.none { it.id == folderId(folder) } }
    state.withOthers(album, listed.map(::folderResult)).copy(folders = state.folders + listed.map(::folderId).zip(listed))
}

/** Adds [others], found besides the trackers' releases (Internet Archive items), to [album]'s sources, once each. */
internal fun MutableStateFlow<CatalogState>.showOthers(
    album: Album,
    others: List<SearchResult>,
) = update { it.withOthers(album, others) }

// Found before the trackers answered: the trackers' releases join them then (showSources).
private fun CatalogState.withOthers(
    album: Album,
    others: List<SearchResult>,
): CatalogState {
    val known = if (sourcesOf == album.id) sources else listOf(AutoSource)
    val listed = others.filter { result -> known.none { it.id == result.id } }
    return copy(sourcesOf = album.id, sources = ranked(known + listed, starts))
}

/** [sources] by how soon each sent its opening, [AutoSource] first; those not measured last, in the order they came. */
internal fun ranked(
    sources: List<SearchResult>,
    starts: Map<String, Long>,
): List<SearchResult> = sources.sortedBy { if (it == AutoSource) -1 else starts[it.id] ?: Long.MAX_VALUE }
