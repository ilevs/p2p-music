package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.awaitMetadata
import io.github.ilevs.peerlude.engine.parseMagnet
import io.github.ilevs.peerlude.engine.prefetchStart
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.torrentAlbum
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

private const val NANOS_IN_MS = 1_000_000

// The albums a user is likely to tap: the top of the list. Each costs one tracker search and one magnet.
private const val ALBUMS_PREFETCHED = 6

// A track's release that sends no metadata or opening pieces in this long is left for the next track.
private const val WARM_MS = 20_000L

private val log = Logger.getLogger("peerlude")

// Logs how long one catalog took, for the CI to show which one the search waited for.
internal fun <T> timed(
    name: String,
    block: () -> List<T>,
): Result<List<T>> {
    val started = System.nanoTime()
    val result = runCatching(block)
    val ms = (System.nanoTime() - started) / NANOS_IN_MS
    log.info { "catalog $name: ${result.map { it.size }.getOrElse { it.message }} in $ms ms" }
    return result
}

// The first rows a search shows, once, by whom: the CI's typed_to_rows_ms, ilia's goal is under a second.
internal fun AtomicBoolean.logFirst(
    query: String,
    typedAt: Long,
    by: String,
) {
    if (getAndSet(true)) return
    val ms = (System.nanoTime() - typedAt) / NANOS_IN_MS
    log.info { "first rows «$query» by $by: $ms ms after typing" }
}

/** The top of [albums] to prefetch: each album once, and none whose found [tracks] prefetch it already. */
internal fun albumsAhead(
    albums: List<Album>,
    tracks: List<FoundTrack>,
): List<Album> {
    val key = { album: Album -> normalize(album.artist) + "|" + normalize(album.title) }
    val tracked = tracks.map { key(it.album) }
    return albums
        .take(ALBUMS_PREFETCHED)
        .distinctBy(key)
        .filterNot { key(it) in tracked }
}

/**
 * Fetches the opening of [found] from the release a tap would open, whose magnet [magnetOf] gives, so the tap sounds
 * at once: the release's metadata, then the track's first pieces, as the player's own prefetch does. The torrent
 * stays among the engine's prefetched ones, which the newest push out. Skips the torrent the player shows, whose
 * pieces are the player's. Blocking; true once the opening is on disk, null when no release has the track.
 */
internal fun warmTrack(
    found: FoundTrack,
    magnetOf: (Album) -> String?,
    stream: StreamController,
    tracklist: (Album) -> List<String>,
    stop: () -> Boolean,
): Boolean? {
    val started = System.nanoTime()
    val album = found.album
    val engine = stream.engine
    val warmed =
        runCatching {
            val magnet = magnetOf(album)?.takeIf { it.isNotEmpty() }
            val hash = magnet?.let { parseMagnet(it).infoHashes.best.toHex() }
            if (magnet == null || hash == null) return@runCatching null
            // The torrent playing has its peers and metadata: its other tracks start at once, and the vibe's window
            // must not drop them as misses. Its pieces are the player's to prioritize, so nothing is fetched.
            if (hash == stream.hash) return@runCatching true
            engine.prefetch(magnet)
            val handle = engine.awaitMetadata(hash, WARM_MS)
            val files = withTracks(album, tracklist(album), torrentAlbum(handle, album.title)).files
            val file = files.firstOrNull { it.track == found.title } ?: return@runCatching null
            prefetchStart(engine, TorrentRef(hash, file.index), WARM_MS, handle, stop)
        }
    val ms = (System.nanoTime() - started) / NANOS_IN_MS
    log.info { "warm «${found.title}»: ${warmed.getOrElse { it.message }} in $ms ms" }
    return warmed.getOrNull()
}
