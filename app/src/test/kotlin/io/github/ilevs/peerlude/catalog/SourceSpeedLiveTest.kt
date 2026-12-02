package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.prefetchStart
import io.github.ilevs.peerlude.playback.listAudio
import io.github.ilevs.peerlude.search.AllSources
import io.github.ilevs.peerlude.search.Knaben
import io.github.ilevs.peerlude.search.NnmClub
import io.github.ilevs.peerlude.search.Rutor
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentsCsv
import io.github.ilevs.peerlude.search.bundledTrackers
import io.github.ilevs.peerlude.search.trackerHttpClient
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * How long each source of an album takes to deliver its first track's opening, all candidates at once, against the
 * order the app ranks them in: does the app's pick start first? Prints one SPEED line per candidate and the metrics.
 * Needs SOURCE_SPEED=true and a Soulseek account in SOULSEEK_LOGIN / SOULSEEK_PASSWORD.
 */
class SourceSpeedLiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val client = trackerHttpClient(proxy = null)
    private val trackers =
        AllSources(
            listOf(Rutor(client = { client }), TorrentsCsv(client = { client })),
            fallback = listOf(Knaben(client = { client }), NnmClub(client = { client })) + bundledTrackers(client),
        )
    private lateinit var engine: TorrentEngine
    private lateinit var soulseek: SoulseekEngine

    @Test(timeout = TIMEOUT_MS)
    fun ranksSourcesByTheirStart() {
        assumeTrue("SOURCE_SPEED is not set", System.getenv("SOURCE_SPEED") == "true")
        soulseek = SoulseekEngine(temp.newFolder("soulseek"))
        val login = System.getenv("SOULSEEK_LOGIN").orEmpty()
        soulseek.connect(login, System.getenv("SOULSEEK_PASSWORD").orEmpty(), share = false)
        engine = TorrentEngine(temp.newFolder("torrents"))
        val results =
            engine.use {
                ALBUMS.map { album ->
                    // Each kind's search time counts too: the race starts both searches at the tap.
                    val (found, trackersMs) = timed { runCatching { trackers.search(query(album)) } }
                    val (files, soulseekMs) = timed { soulseek.search(query(album)) { enoughToRace(album, it, RACE) } }
                    println("SPEED ${album.title}: trackers searched in $trackersMs ms, Soulseek in $soulseekMs ms")
                    val torrents = rankTorrents(album, found.getOrDefault(emptyList())).take(TORRENTS)
                    measure(album, torrents, soulseekFolders(album, files).take(FOLDERS)).map {
                        it.copy(
                            firstByteMs = it.firstByteMs?.plus(soulseekMs),
                            openingMs = it.openingMs?.plus(if (it.kind == TORRENT) trackersMs else soulseekMs),
                        )
                    }
                }
            }
        report(results)
    }

    private fun measure(
        album: Album,
        torrents: List<SearchResult>,
        folders: List<List<SoulseekFile>>,
    ): List<Start> {
        val started = System.currentTimeMillis()
        val opening = ConcurrentHashMap<Int, Long>()
        val hashes = ConcurrentHashMap.newKeySet<String>()
        val listed = ConcurrentHashMap.newKeySet<Int>()
        val workers =
            torrents.mapIndexed { rank, pick ->
                thread(isDaemon = true) {
                    val onListed = { hash: String ->
                        hashes += hash
                        listed += rank
                    }
                    runCatching { startTorrent(album, pick, started, onListed) }
                        .onSuccess { ms -> ms?.let { opening[rank] = it } }
                        .onFailure { println("SPEED ${album.title}: torrent #$rank failed: $it") }
                }
            }
        val firsts = folders.map { it[0] }
        val firstByte = watchSoulseek(firsts, started) { i, ms -> opening.putIfAbsent(torrents.size + i, ms) }
        workers.forEach { it.join(WAIT_MS) }
        engine.remove(hashes)
        val releases =
            torrents.mapIndexed { rank, pick ->
                val features = "${pick.source} s${pick.seeds} l${pick.leeches} ${pick.sizeBytes / MB}MB «${pick.title}»"
                Start(album.title, TORRENT, rank, features, null, opening[rank], rank in listed)
            }
        val users =
            firsts.mapIndexed { rank, f ->
                val features = "${f.user} ${f.speed / KB}KB/s slots${f.freeSlots} q${f.queue} ${f.size / MB}MB"
                Start(album.title, SOULSEEK_KIND, rank, features, firstByte[rank], opening[torrents.size + rank])
            }
        return releases + users
    }

    // Ms from [started] until the opening of the album's first track is on disk, or null if not in time.
    private fun startTorrent(
        album: Album,
        pick: SearchResult,
        started: Long,
        listed: (String) -> Unit,
    ): Long? {
        val handle = lookInto(trackers, engine, album, pick).getOrThrow()
        val first = listAudio(handle, album.title).second.first()
        listed(handle.infoHash().toHex())
        val left = WAIT_MS - (System.currentTimeMillis() - started)
        val ref = TorrentRef(handle.infoHash().toHex(), first.index)
        return if (prefetchStart(engine, ref, left, handle) { false }) System.currentTimeMillis() - started else null
    }

    // Requests every file at once and polls them for WAIT_MS; returns the ms of each one's first byte by index.
    private fun watchSoulseek(
        files: List<SoulseekFile>,
        started: Long,
        opened: (Int, Long) -> Unit,
    ): Map<Int, Long> {
        files.forEach { runCatching { soulseek.download(it) } }
        val firstByte = mutableMapOf<Int, Long>()
        val done = mutableSetOf<Int>()
        while (System.currentTimeMillis() - started < WAIT_MS && done.size < files.size) {
            files.forEachIndexed { i, file ->
                val have = soulseek.progress(file)
                val now = System.currentTimeMillis() - started
                if (have > 0) firstByte.putIfAbsent(i, now)
                if (have >= minOf(file.size, OPENING_BYTES) && done.add(i)) opened(i, now)
            }
            Thread.sleep(POLL_MS)
        }
        files.forEach(soulseek::cancel)
        return firstByte
    }

    private fun report(results: List<List<Start>>) {
        results.flatten().forEach(::println)
        val measured = results.filter { it.any { start -> start.openingMs != null } }
        println("METRIC source_albums_measured=${measured.size}")
        // Before: the first tracker release that holds the album, else the Soulseek user who sends first.
        val old = { starts: List<Start> -> (oldPick(starts) ?: soulseekPick(starts))?.openingMs }
        printPicks("old", measured.map { old(it) to best(it) })
        // After: the race, the first of the best three releases and the Soulseek winner to send the opening.
        val race = { starts: List<Start> ->
            (starts.filter { it.kind == TORRENT && it.rank < RACED_TORRENTS } + listOfNotNull(soulseekPick(starts)))
                .mapNotNull(Start::openingMs)
                .minOrNull()
        }
        printPicks("race", measured.map { race(it) to best(it) })
    }

    private fun printPicks(
        name: String,
        picks: List<Pair<Long?, Long>>,
    ) {
        val opening = picks.map { (it.first ?: WAIT_MS * 2) / MS_IN_S }
        val regrets = picks.zip(opening).map { (pick, s) -> s - pick.second / MS_IN_S }
        println("SPEED $name picks (s, best s): ${picks.zip(opening).map { (pick, s) -> s to pick.second / MS_IN_S }}")
        println("METRIC source_pick_${name}_opening_median_s=${median(opening)}")
        println("METRIC source_pick_${name}_regret_median_s=${median(regrets)}")
        println("METRIC source_pick_${name}_wrong=${regrets.count { it > WRONG_S }}/${picks.size}")
    }

    private fun best(starts: List<Start>) = starts.mapNotNull(Start::openingMs).min()

    private fun oldPick(starts: List<Start>) = starts.firstOrNull { it.kind == TORRENT && it.listed }

    // The Soulseek user the app's race takes: the first of the best few to send a byte.
    private fun soulseekPick(starts: List<Start>) =
        starts
            .filter { it.kind == SOULSEEK_KIND && it.rank < RACE && it.firstByteMs != null }
            .minByOrNull { it.firstByteMs ?: Long.MAX_VALUE }

    private fun <T> timed(block: () -> T): Pair<T, Long> {
        val start = System.currentTimeMillis()
        return block() to System.currentTimeMillis() - start
    }

    // The client's threads must stop before the JVM exits, or the test process dies with SIGSEGV.
    @After
    fun disconnect() = SoulseekEngine(temp.root).disconnect()

    private data class Start(
        val album: String,
        val kind: String,
        val rank: Int,
        val features: String,
        val firstByteMs: Long?,
        val openingMs: Long?,
        val listed: Boolean = true,
    ) {
        override fun toString() =
            "SPEED $album | $kind #$rank | first byte ${firstByteMs ?: "-"} ms | " +
                "opening ${openingMs ?: "none"} ms | $features"
    }

    private companion object {
        val ALBUMS =
            listOf(
                Album("1", "Пыяла", "АИГЕЛ", "2020"),
                Album("2", "The Dark Side of the Moon", "Pink Floyd", "1973"),
                Album("3", "OK Computer", "Radiohead", "1997"),
                Album("4", "Группа крови", "Кино", "1988"),
                Album("5", "Untrue", "Burial", "2007"),
                Album("6", "Antipositive", "Little Big", "2018"),
                Album("7", "Random Access Memories", "Daft Punk", "2013"),
                Album("8", "Вендетта", "Земфира", "2005"),
            )

        fun query(album: Album) = "${album.artist} ${album.title}"

        fun median(values: List<Double>) = values.sorted().getOrElse(values.size / 2) { 0.0 }

        const val TORRENT = "torrent"
        const val SOULSEEK_KIND = "soulseek"
        const val TORRENTS = 4
        const val FOLDERS = 8

        // The app races this many Soulseek users at once.
        const val RACE = 5
        const val RACED_TORRENTS = 3
        const val WAIT_MS = 60_000L
        const val POLL_MS = 100L
        const val OPENING_BYTES = 1L shl 20
        const val MB = 1L shl 20
        const val KB = 1024
        const val MS_IN_S = 1000.0

        // A pick more than this much slower than the fastest source counts as wrong.
        const val WRONG_S = 3.0
        const val TIMEOUT_MS = 20 * 60_000L
    }
}
