package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.prefetchStart
import io.github.ilevs.peerlude.playback.listAudio
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentSource
import org.libtorrent4j.TorrentHandle
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger
import kotlin.concurrent.thread

// The best releases by the tracker numbers, opened at once; the first to send its first track's opening wins.
internal const val RELEASES_RACED = 3

// Each racer's time to send that opening, once it has its metadata; then the one that got the most wins.
private const val FILL_MS = 8_000L
private const val NANOS_IN_MS = 1_000_000

private val log = Logger.getLogger("peerlude")

private class Entrant<T : Any>(
    val rank: Int,
    val opened: T?,
    val filled: Boolean,
)

/**
 * Opens [count] candidates at once, each on its own thread, then [fill]s its buffer; the first filled wins and the
 * others are told to stop. With none filled, the opened one with the highest [score] wins, the better ranked on a
 * tie. Returns the winner's rank (its index) and value, or null when none opened. A candidate still opening when
 * another won is left to finish alone and is not filled.
 */
internal fun <T : Any> raceFirstFilled(
    count: Int,
    open: (Int) -> T?,
    fill: (T, () -> Boolean) -> Boolean,
    score: (T) -> Long,
): Pair<Int, T>? {
    val finished = LinkedBlockingQueue<Entrant<T>>()
    val won = AtomicBoolean()
    repeat(count) { rank ->
        thread(isDaemon = true, name = "release race $rank") {
            val opened = runCatching { open(rank) }.getOrNull()
            val filled = opened != null && !won.get() && runCatching { fill(opened, won::get) }.getOrDefault(false)
            finished.put(Entrant(rank, opened, filled))
        }
    }
    val entrants = mutableListOf<Entrant<T>>()
    while (entrants.size < count && entrants.none { it.filled }) entrants += finished.take()
    won.set(true)
    val winner =
        entrants.firstOrNull { it.filled }
            ?: entrants.sortedBy { it.rank }.filter { it.opened != null }.maxByOrNull { score(checkNotNull(it.opened)) }
    return winner?.let { it.rank to checkNotNull(it.opened) }
}

/**
 * Races the first [RELEASES_RACED] of [ranked] for [album]: the tracker numbers are old and often too high,
 * the bytes that really arrive are not. Returns the winner with its handle, or null when none holds the album.
 * The losers keep their metadata, so a switch to one of them in the source menu opens at once.
 */
internal fun raceReleases(
    source: TorrentSource,
    engine: TorrentEngine,
    album: Album,
    ranked: List<SearchResult>,
): Pair<SearchResult, TorrentHandle>? {
    val racing = ranked.take(RELEASES_RACED)
    val started = System.nanoTime()
    val race =
        raceFirstFilled(
            racing.size,
            { lookInto(source, engine, album, racing[it]).getOrNull() },
            { handle, stop -> fillFirstTrack(engine, handle, album.title, stop) },
            { it.status().totalDone() },
        )
    val ms = (System.nanoTime() - started) / NANOS_IN_MS
    log.info { "release race: winner ${race?.first?.plus(1)} of ${racing.size} in $ms ms" }
    return race?.let { (rank, handle) -> racing[rank] to handle }
}

private fun fillFirstTrack(
    engine: TorrentEngine,
    handle: TorrentHandle,
    album: String,
    stop: () -> Boolean,
): Boolean {
    val first = listAudio(handle, album).second.firstOrNull() ?: return false
    return prefetchStart(engine, TorrentRef(handle.infoHash().toHex(), first.index), FILL_MS, stop)
}
