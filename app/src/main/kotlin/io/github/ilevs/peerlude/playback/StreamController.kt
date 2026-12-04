package io.github.ilevs.peerlude.playback

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.os.bundleOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import io.github.ilevs.peerlude.LastPlayed
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.cast.FILE_NAME_EXTRA
import io.github.ilevs.peerlude.catalog.albumFiles
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.isAudioFile
import io.github.ilevs.peerlude.engine.parseSoulseekUri
import io.github.ilevs.peerlude.engine.parseTorrentUri
import io.github.ilevs.peerlude.engine.prefetchStart
import io.github.ilevs.peerlude.engine.restart
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.engine.trackerCounts
import io.github.ilevs.peerlude.library.albumKey
import io.github.ilevs.peerlude.library.keyAlbum
import io.github.ilevs.peerlude.library.use
import io.github.ilevs.peerlude.text
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.TorrentHandle
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.logging.Logger
import kotlin.concurrent.read
import kotlin.random.Random

private const val STATS_INTERVAL_MS = 1_000L
private const val MAX_RESTARTS = 3
private const val SAVE_INTERVAL_MS = 5_000L
private const val PREFETCH_MS = 30_000L

/** The catalog album of a queued track, in its [MediaMetadata.extras]. */
const val ALBUM_ID = "album_id"

// Shows in logcat under the tag "peerlude", as the catalog's release tries do.
private val log = Logger.getLogger("peerlude")

data class AudioFile(
    val index: Int,
    val name: String,
    val size: Long,
    /** The media URI of a file outside a torrent (Soulseek); torrent files are addressed by [index]. */
    val uri: String? = null,
    /** The catalog track this file holds, and [label], its version ("live") when not the original. */
    val track: String? = null,
    val label: String? = null,
) {
    /** The catalog track's name with its label, else the file's name without its folders and extension. */
    val title: String
        get() =
            track?.let { listOfNotNull(it, label).joinToString(" · ") }
                ?: name.substringAfterLast('/').substringBeforeLast('.')
}

/** An album ready to play: its torrent's [hash], or null for files outside a torrent, its [name] and [files]. */
data class OpenedAlbum(
    val hash: String?,
    val name: String,
    val files: List<AudioFile>,
)

data class StreamState(
    val torrentName: String? = null,
    val files: List<AudioFile> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
    // A torrent that stopped on an error is being started again; shown instead of the error.
    val isReconnecting: Boolean = false,
    val coverUrl: String? = null,
    /** The catalog album in the player, whose source can be changed; null for a release or magnet opened as is. */
    val albumId: String? = null,
    /** The catalog album's artist and title: shown while it loads, and in every track's metadata. */
    val artist: String? = null,
    val albumTitle: String? = null,
    val startupMs: Long? = null,
    val seekMs: Long? = null,
    val peers: Int = 0,
    val downloadRate: Int = 0,
    val trackersUp: Int = 0,
    val trackers: Int = 0,
    val dhtNodes: Long = 0,
)

/**
 * The streaming prototype: open a magnet, list its audio files, play them as one queue,
 * and measure how long playback takes to start and to recover after a seek.
 */
class StreamController(
    val engine: TorrentEngine,
    val soulseek: SoulseekEngine,
    private val settings: SettingsStore,
    val player: Player,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** The loudness of what [player] plays; the app's player feeds it, see [MeteredRenderers]. */
    val meter: LoudnessMeter = LoudnessMeter(),
    /** Held for reading while an album opens, so the cache eviction leaves it alone. */
    private val openLock: ReentrantReadWriteLock = ReentrantReadWriteLock(),
    /** The waveforms of its tracks, for the full player's seek bar; none without one. */
    val waveforms: Waveforms? = null,
    /** Called on the main thread with the [albumKey] of each album shown. */
    private val onShown: (String) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(StreamState())

    /** What the player's next button does instead of the queue's next track, while a stream like "Мой вайб" plays. */
    var skip: (() -> Unit)? = null

    val state: StateFlow<StreamState> = mutableState.asStateFlow()

    /** The torrent of the album the player shows, null for none or a Soulseek one. */
    @Volatile
    var hash: String? = null
        private set

    // Read by a prefetch on the io thread, to stop as soon as another album is tapped.
    @Volatile
    private var opens = 0
    private var startClock = 0L
    private var seekClock = 0L
    private var statsJob: Job? = null
    private var retriedTrack: String? = null
    private var restarts = 0

    // The file a shared link points at, played as soon as its album opens.
    private var linkedFile: ((AudioFile) -> Boolean)? = null

    // Torrent tracks that played in this run: their opening bytes are on disk, so switching back needs no wait.
    private val sounded = ConcurrentHashMap.newKeySet<TorrentRef>()

    /** Whether the current track sounded already in this run: a stall or a seek in it is not a first wait. */
    val currentSounded: Boolean
        get() =
            player.currentMediaItem
                ?.mediaId
                ?.let(::parseTorrentUri)
                ?.let(sounded::contains) == true

    init {
        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) onReady()
                }

                override fun onPlayerError(error: PlaybackException) = onError(error)

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = player.shuffleFromCurrent()
            },
        )
        // The car can lose power at any moment, so the spot to resume from is saved while playing.
        scope.launch {
            var counted: String? = null
            while (isActive) {
                val mediaId = player.currentMediaItem?.mediaId
                // Each track played counts once as a use of its album, from a torrent or Soulseek.
                if (player.isPlaying && mediaId != null && mediaId != counted) {
                    soulseek.albumKey(mediaId)?.let { settings.use(it, System.currentTimeMillis()) }
                    counted = mediaId
                }
                val ref = mediaId?.let(::parseTorrentUri)
                if (player.isPlaying && ref != null) {
                    settings.saveLastPlayed(LastPlayed(ref.hash, ref.fileIndex, player.currentPosition))
                    ref.toUri().takeIf { it !in settings.played }?.let { settings.played += it }
                }
                delay(SAVE_INTERVAL_MS)
            }
        }
    }

    /**
     * Opens a magnet or a `slsk://` link (see [linkTarget]); one that points at a file (a shared track) plays it,
     * one of a whole release only lists its tracks.
     */
    fun open(link: String) {
        val slsk = parseSlskLink(link)
        val (magnet, file) = splitMagnetFile(link)
        if (slsk != null) {
            linkedFile = { it.uri?.let(::parseSoulseekUri)?.path == slsk.path }
            openAlbum(null) { soulseekFolder(soulseek, settings.load(), slsk) }
            return
        }
        // Count peers while the metadata is still on its way, so a stuck magnet shows why.
        hash =
            runCatching {
                AddTorrentParams
                    .parseMagnetUri(magnet)
                    .infoHashes.best
                    .toHex()
            }.getOrNull()
        watchStats()
        linkedFile = file?.let { index -> { it.index == index } }
        openAlbum(null) { torrentAlbum(engine.openMagnet(magnet), null) }
    }

    /**
     * Opens the album that [open] returns off the main thread (a torrent or Soulseek files of the catalog album
     * [albumId], if any) and lists its tracks. Nothing plays until a track is tapped: the track before plays on,
     * and the first track's opening bytes come in meanwhile, so a tap on it sounds at once. With [playAt] (another
     * source of the album playing), that track plays as soon as its opening bytes are in, so the sound goes on; a
     * source that does not send them in time is an error, and the track before plays on. [onOpened] runs off the
     * main thread for an album that opened (and, with [playAt], sends). [playFile] picks a file to play at once.
     */
    fun openAlbum(
        coverUrl: String?,
        albumId: String? = null,
        artist: String? = null,
        albumTitle: String? = null,
        playAt: Int? = null,
        onOpened: (OpenedAlbum) -> Unit = {},
        playFile: ((AudioFile) -> Boolean)? = null,
        open: () -> OpenedAlbum,
    ) {
        val before = state.value
        val linked = linkedFile.also { linkedFile = null } ?: playFile
        mutableState.update {
            StreamState(isLoading = true, albumId = albumId, artist = artist, albumTitle = albumTitle)
        }
        watchStats()
        val mine = ++opens
        scope.launch {
            val result =
                runCatching {
                    withContext(io) {
                        openLock.read {
                            openSending(engine, playAt, { mine != opens }, sounded::contains, open).also(onOpened)
                        }
                    }
                }
            // A slower open of an album tapped earlier must not replace the one tapped after it.
            if (mine != opens) return@launch
            result
                .onSuccess { album ->
                    log.info { "shows «${album.name}»" }
                    hash = album.hash
                    (album.hash ?: album.files.firstNotNullOfOrNull { it.uri }?.let(soulseek::albumKey))?.let {
                        settings.use(it, System.currentTimeMillis())
                        state.value.albumId?.let { id -> settings.keyAlbum(id, it) }
                        onShown(it)
                    }
                    restarts = 0
                    mutableState.update {
                        it.copy(torrentName = album.name, files = album.files, isLoading = false, coverUrl = coverUrl)
                    }
                    watchStats()
                    val shared = linked?.let { album.files.firstOrNull(it) }
                    if (playAt != null) {
                        (album.files.getOrNull(playAt) ?: album.files.firstOrNull())?.let(::play)
                    } else if (shared != null) {
                        play(shared)
                    } else {
                        launch(io) { prefetchTrack(engine, album, 0) { mine != opens } }
                    }
                }.onFailure { error ->
                    val message = error.message ?: error.toString()
                    if (albumId != null && albumId == before.albumId) {
                        // Another source of the album in the player failed: its tracks stay, from the source it had.
                        mutableState.value = before.copy(error = message)
                    } else {
                        mutableState.update { it.copy(isLoading = false, error = message) }
                    }
                }
        }
    }

    /** The opened torrent's audio files as a queue, for the player, the notification and the car. */
    fun queueItems(): List<MediaItem> {
        val torrentHash = hash
        val current = state.value
        return current.files.mapNotNull {
            val uri =
                it.uri ?: torrentHash?.let { hash -> TorrentRef(hash, it.index).toUri() } ?: return@mapNotNull null
            // A release opened as is has no catalog album: its name stands in.
            val album = current.albumTitle ?: current.torrentName
            queueItem(uri, it.title, it.name, current.artist, album, current.coverUrl, current.albumId)
        }
    }

    /** Plays [file] and the album's tracks after it, or the [alone] file (a track of "Мой вайб"). */
    fun play(
        file: AudioFile,
        alone: Boolean = false,
    ) {
        val items = queueItems()
        val at = state.value.files.indexOf(file)
        if (at !in items.indices) return
        if (alone) playQueue(listOf(items[at]), 0) else playQueue(items, at)
    }

    /**
     * Plays [items] from [at] as one queue. With a [title] (a library tab's tracks, across albums and releases),
     * the player names the queue instead of the album; next, previous and shuffle go over all of [items].
     */
    fun playQueue(
        items: List<MediaItem>,
        at: Int,
        title: String? = null,
    ) {
        if (at !in items.indices) return
        startClock = SystemClock.elapsedRealtime()
        seekClock = 0L
        mutableState.update { it.copy(startupMs = null, error = null) }
        player.playlistMetadata = title?.let { MediaMetadata.Builder().setTitle(it).build() } ?: MediaMetadata.EMPTY
        player.setMediaItems(items, at, 0L)
        player.shuffleFromCurrent()
        player.prepare()
        player.play()
        title?.let { log.info { "queue «$it»: ${items.size} tracks from ${at + 1}" } }
    }

    fun seekTo(positionMs: Long) {
        seekClock = SystemClock.elapsedRealtime()
        // The CI's vibe end check seeks near a track's end; this says whether the seek reached the player.
        log.info { "seek to $positionMs ms of ${player.duration}, seekable ${player.isCurrentMediaItemSeekable}" }
        player.seekTo(positionMs)
    }

    // shortcut: one retry per track, because libtorrent reports a piece as verified while its blocks still wait
    // in the write queue, and the file then reads as zeros ("no extractor could read the stream"); read through
    // libtorrent's read_piece if errors show up in the middle of tracks.
    internal fun onError(error: PlaybackException) {
        val track = player.currentMediaItem?.mediaId
        if (track != null && track != retriedTrack) {
            retriedTrack = track
            player.prepare()
        } else {
            // Without this the player just sits at 0:00 with no reason on screen.
            val reason = error.cause?.message ?: error.errorCodeName
            mutableState.update { it.copy(error = text(R.string.track_failed, reason)) }
        }
    }

    // Not private: called from the listener object, and lint forbids synthetic accessors.
    internal fun onReady() {
        player.currentMediaItem
            ?.mediaId
            ?.let(::parseTorrentUri)
            ?.let(sounded::add)
        retriedTrack = null
        restarts = 0
        val now = SystemClock.elapsedRealtime()
        when {
            seekClock > 0 -> mutableState.update { it.copy(seekMs = now - seekClock) }
            startClock > 0 -> mutableState.update { it.copy(startupMs = now - startClock) }
        }
        seekClock = 0L
        startClock = 0L
    }

    /**
     * Reopens [saved] from its first track, or else the last played torrent at the saved spot.
     * Returns the queue for the session, or null when there is nothing to play.
     */
    @OptIn(UnstableApi::class) // MediaItemsWithStartPosition, the only way to resume at a position
    suspend fun restore(saved: SavedAlbum? = null): MediaSession.MediaItemsWithStartPosition? {
        val spot = saved?.let { LastPlayed(it.hash, -1, 0L) } ?: settings.lastPlayed() ?: return null
        // A torrent saved for an album it does not hold (a discography picked by older versions) is not resumed.
        val (name, files) =
            runCatching { withContext(io) { listAudio(engine.handle(spot.hash), saved?.album?.title) } }
                .getOrDefault(null to emptyList())
        hash = spot.hash
        mutableState.update {
            val album = saved?.album
            StreamState(torrentName = name, files = files, coverUrl = album?.coverUrl, albumId = album?.id)
        }
        watchStats()
        val index = if (saved != null) 0 else files.indexOfFirst { it.index == spot.fileIndex }
        return if (index !in
            files.indices
        ) {
            null
        } else {
            MediaSession.MediaItemsWithStartPosition(queueItems(), index, spot.positionMs)
        }
    }

    private fun watchStats() {
        statsJob?.cancel()
        statsJob =
            scope.launch {
                while (isActive) {
                    val handle = withContext(io) { hash?.let(engine::find) }
                    if (state.value.isLoading) {
                        // The DHT alone while an album opens: the peers and trackers of the album before would mislead.
                        mutableState.update { it.copy(dhtNodes = engine.dhtNodes) }
                    } else if (handle != null) {
                        val (status, trackers) = withContext(io) { handle.status() to trackerCounts(handle) }
                        // An error pauses the torrent silently, and the track just never starts: start it again,
                        // and tell the user only about a torrent that keeps stopping.
                        val isStopped = status.errorCode().isError
                        val isLost = isStopped && restarts >= MAX_RESTARTS
                        if (isStopped && !isLost) {
                            restarts++
                            val playing = player.currentMediaItem?.mediaId?.let(::parseTorrentUri)
                            log.info { "restart «${status.name()}» after: ${status.errorCode().message}" }
                            withContext(io) { restart(engine, handle, playing?.takeIf { it.hash == hash }?.fileIndex) }
                        }
                        val isWaiting = player.playbackState == Player.STATE_BUFFERING
                        mutableState.update {
                            it.copy(
                                peers = status.numPeers(),
                                downloadRate = status.downloadRate(),
                                error = if (isLost) text(R.string.release_stopped) else it.error,
                                isReconnecting = !isLost && (isStopped || it.isReconnecting && isWaiting),
                                // Shows a blocked tracker or DHT when a torrent finds no peers.
                                trackersUp = trackers.first,
                                trackers = trackers.second,
                                dhtNodes = engine.dhtNodes,
                            )
                        }
                    }
                    delay(STATS_INTERVAL_MS)
                }
            }
    }
}

/**
 * The place in the album's queue of the track playing now, or with [waiting] of the one tapped and still waiting
 * for its sound; null when there is none in this album.
 */
fun StreamController.playingIndex(waiting: Boolean = false): Int? {
    val sounds = if (waiting) player.playWhenReady && !player.isPlaying else player.isPlaying
    val playing = player.currentMediaItem?.mediaId?.takeIf { sounds } ?: return null
    return queueItems().indexOfFirst { it.mediaId == playing }.takeIf { it >= 0 }
}

/** A queued track: [uri] with what the player, the notification and the car show of it. */
fun queueItem(
    uri: String,
    title: String,
    fileName: String,
    artist: String? = null,
    album: String? = null,
    coverUrl: String? = null,
    albumId: String? = null,
): MediaItem =
    MediaItem
        .Builder()
        .setMediaId(uri)
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata
                .Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                // The notification and the car show it too.
                .setArtworkUri(coverUrl?.let(Uri::parse))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                // The player's heart likes the album of the track playing, which can be another one.
                .setExtras(bundleOf(FILE_NAME_EXTRA to fileName, ALBUM_ID to albumId))
                .build(),
        ).build()

// The track playing comes first in the shuffle, so "next" plays another one instead of ending the queue at once.
@OptIn(UnstableApi::class) // setShuffleOrder, the only way to order a shuffle
internal fun Player.shuffleFromCurrent() {
    val exo = this as? ExoPlayer ?: return
    if (!exo.shuffleModeEnabled || exo.mediaItemCount < 2) return
    val order = shuffledFrom(exo.currentMediaItemIndex, exo.mediaItemCount, Random.Default)
    exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, Random.nextLong()))
}

/** The queue's [count] places in a random order that starts at [current]. */
internal fun shuffledFrom(
    current: Int,
    count: Int,
    random: Random,
): IntArray = (listOf(current) + (0 until count).filter { it != current }.shuffled(random)).toIntArray()

// Blocks until track [index] (or the first) of a torrent [album] can start, at most PREFETCH_MS, or until [stop] holds;
// false when it cannot start yet. Not in the class: detekt caps its functions. Not private: called from a lambda, and
// lint forbids synthetic accessors.
internal fun prefetchTrack(
    engine: TorrentEngine,
    album: OpenedAlbum,
    index: Int,
    stop: () -> Boolean,
): Boolean {
    val first = album.files.getOrNull(index) ?: album.files.firstOrNull()
    // Soulseek and Internet Archive files: the race already got their opening bytes.
    val hash = album.hash
    if (hash == null || first == null) return true
    val started = SystemClock.elapsedRealtime()
    // A failure here only means the player waits for the track, as it did before.
    val ready = runCatching { prefetchStart(engine, TorrentRef(hash, first.index), PREFETCH_MS, stop = stop) }
    log.info { "prefetch «${first.title}»: $ready in ${SystemClock.elapsedRealtime() - started} ms" }
    return ready.getOrDefault(false)
}

// The album [open] returns; with [playAt], only once that track can start, else an error: the track before plays on.
// A track that already [sounded] from this torrent in this run starts at once: going back to a source is instant.
internal fun openSending(
    engine: TorrentEngine,
    playAt: Int?,
    stop: () -> Boolean,
    sounded: (TorrentRef) -> Boolean,
    open: () -> OpenedAlbum,
): OpenedAlbum {
    val album = open()
    val track = playAt?.let { album.files.getOrNull(it) ?: album.files.firstOrNull() }
    val isWarm = track != null && album.hash?.let { sounded(TorrentRef(it, track.index)) } == true
    if (playAt != null && !isWarm && !prefetchTrack(engine, album, playAt, stop)) {
        throw IOException(text(R.string.source_no_start, album.name))
    }
    return album
}

// With an [album], only its files; a torrent that does not hold it is an error, not a reason to play another.
internal fun listAudio(
    handle: TorrentHandle,
    album: String? = null,
): Pair<String, List<AudioFile>> {
    val info = handle.torrentFile()
    val storage = info.files()
    val files =
        (0 until storage.numFiles())
            .filter { isAudioFile(storage.fileName(it)) }
            .map { AudioFile(it, storage.filePath(it), storage.fileSize(it)) }
            .sortedBy { it.name }
    val name = info.name()
    val ofAlbum = if (album == null) files else albumFiles(album, name, files)
    if (album != null && ofAlbum.isEmpty()) throw IOException(text(R.string.album_not_in_release, name, album))
    return name to ofAlbum
}

/** [handle]'s album as [listAudio] finds it. */
internal fun torrentAlbum(
    handle: TorrentHandle,
    album: String?,
): OpenedAlbum {
    val (name, files) = listAudio(handle, album)
    return OpenedAlbum(handle.infoHash().toHex(), name, files)
}
