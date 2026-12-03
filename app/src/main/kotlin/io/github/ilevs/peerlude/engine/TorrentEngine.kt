package io.github.ilevs.peerlude.engine

import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.text
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.FileCompletedAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.load_torrent_limits
import org.libtorrent4j.swig.settings_pack
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val METADATA_TIMEOUT_MS = 60_000L
private const val MS_PER_SECOND = 1_000L
private const val WAIT_STEP_MS = 500L
private const val MIN_UPLOAD_BYTES_PER_SECOND = 1024
private const val MIN_RECONNECT_SECONDS = 5
private const val REMOVE_TIMEOUT_MS = 5_000L

// ngosang/trackerslist trackers_best.txt of 2026-12-02. In the sources research of that day they doubled the test
// magnets that got their metadata in 60 s (10-11 of 32 to 20-21); Knaben's bare hashes went from 6 of 16 to 16.
internal val BEST_TRACKERS =
    listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.tracker.cl:1337/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.qu.ax:6969/announce",
        "udp://tracker-udp.gbitt.info:80/announce",
        "udp://tracker.corpscorp.online:80/announce",
        "udp://tracker.bittor.pw:1337/announce",
        "udp://tracker.dler.org:6969/announce",
        "http://tracker2.dler.org:80/announce",
        "http://tracker.dler.com:6969/announce",
        "udp://tracker.ducks.party:1984/announce",
        "udp://tracker.tryhackx.org:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.nyaa.vc:6969/announce",
        "udp://tracker.gmi.gd:6969/announce",
        "udp://tracker.t-rb.org:6969/announce",
        "udp://tracker.ixuexi.click:6969/announce",
    )

// Two searches' worth: 6 albums and up to 16 tracks' releases each, warm when the user goes back to them.
private const val MAX_PREFETCHED = 40

/**
 * One libtorrent session for the whole app. Blocking calls: use them off the main thread.
 * Exception messages are shown to the user as they are, so they are in Russian.
 *
 * Torrents are added with nothing selected; reading a file through [TorrentDataSource]
 * is what makes it download, so a discography torrent never pulls every album.
 */
class TorrentEngine(
    dataDir: File,
    private val settings: SettingsPack = SettingsPack(),
    /** Files of earlier sessions to keep on disk at the session start, by infohash and file index; null: all. */
    private val keep: ((hash: String, fileIndex: Int) -> Boolean)? = null,
    /** Called on libtorrent's thread for each file that finished downloading. */
    private val onFileDone: (TorrentRef) -> Unit = {},
) : Closeable {
    /** Open trackers added to every torrent, so a bare hash or a release whose trackers died still finds peers. */
    @Volatile
    var openTrackers: List<String> = BEST_TRACKERS

    /** Cached .torrent files, `<infohash>.torrent`. */
    val torrentsDir = File(dataDir, "torrents")

    /** The downloaded audio: what the cache settings keep or drop. */
    val downloadsDir = File(dataDir, "downloads")

    init {
        torrentsDir.mkdirs()
        downloadsDir.mkdirs()
        // A torrent with nothing selected counts as finished, and libtorrent would drop its seeds right after
        // the metadata; then the first track waits until they are found again.
        settings.setBoolean(settings_pack.bool_types.close_redundant_connections.swigValue(), false)
        // Peers dropped while nothing was selected are retried after this many seconds, not libtorrent's 60.
        settings.setInteger(settings_pack.int_types.min_reconnect_time.swigValue(), MIN_RECONNECT_SECONDS)
        // Ask every tracker of a magnet at once, not tier by tier, so the metadata comes from the fastest one.
        settings.setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
        settings.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
        // Peer traffic is always RC4-encrypted (owner's ask): peers without encryption are refused, and "both"
        // would let a handshake fall back to plaintext after it, which hides nothing from the network.
        val forced = settings_pack.enc_policy.pe_forced.swigValue()
        settings.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), forced)
        settings.setInteger(settings_pack.int_types.in_enc_policy.swigValue(), forced)
        val rc4 = settings_pack.enc_level.pe_rc4.swigValue()
        settings.setInteger(settings_pack.int_types.allowed_enc_level.swigValue(), rc4)
        settings.setBoolean(settings_pack.bool_types.prefer_rc4.swigValue(), true)
    }

    // Signalled on every alert we listen to; waiters re-check their condition after it.
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    private val sessionLazy =
        lazy {
            keep?.let { trimDownloads(torrentsDir, downloadsDir, it) }
            SessionManager().apply {
                addListener(
                    object : AlertListener {
                        override fun types(): IntArray =
                            intArrayOf(
                                AlertType.ADD_TORRENT.swig(),
                                AlertType.METADATA_RECEIVED.swig(),
                                AlertType.PIECE_FINISHED.swig(),
                                // The prefetch waits for it before it narrows a file to its first pieces.
                                AlertType.FILE_PRIO.swig(),
                                AlertType.FILE_COMPLETED.swig(),
                            )

                        override fun alert(alert: Alert<*>) {
                            if (alert is FileCompletedAlert) {
                                onFileDone(TorrentRef(alert.handle().infoHash().toHex(), alert.index()))
                            }
                            lock.withLock { changed.signalAll() }
                        }
                    },
                )
                start(SessionParams(settings))
            }
        }
    private val session: SessionManager by sessionLazy

    // Torrents added by [prefetch] and not opened since, oldest first. Guarded by itself.
    private val prefetched = LinkedHashSet<String>()

    /**
     * Off caps uploads at 1 KB/s: libtorrent has no real zero, 0 means unlimited.
     * Starts the session if it is not running, which the app does at launch so the first magnet finds the DHT ready.
     */
    fun setSeeding(enabled: Boolean) {
        settings.uploadRateLimit(if (enabled) 0 else MIN_UPLOAD_BYTES_PER_SECOND)
        session.applySettings(settings)
    }

    /** Stops the session. A session left running crashed the JVM of the tests when it exited (exit value 139). */
    override fun close() {
        if (sessionLazy.isInitialized()) session.stop()
    }

    /** Adds a magnet link (or finds it in the session) and waits [timeoutMs] for its metadata. */
    fun openMagnet(
        magnet: String,
        timeoutMs: Long = METADATA_TIMEOUT_MS,
    ): TorrentHandle {
        val hash = parseMagnet(magnet).infoHashes.best.toHex()
        // An opened torrent stays in the session: [prefetch] no longer removes it.
        synchronized(prefetched) { prefetched.remove(hash) }
        if (find(hash) == null && !addCached(hash)) {
            session.download(withTrackers(magnet, openTrackers), downloadsDir, TorrentFlags.DEFAULT_DONT_DOWNLOAD)
        }
        val handle = awaitMetadata(hash, timeoutMs)
        File(torrentsDir, "$hash.torrent").takeUnless { it.exists() }?.writeBytes(torrentFileBytes(handle))
        return handle
    }

    /**
     * Starts fetching the metadata of [magnet] before the user taps it, so that [openMagnet] finds it there.
     * Downloads no file. Not queued by libtorrent, which runs only a few auto-managed torrents at once and could
     * pause the playing one. Over [MAX_PREFETCHED], the oldest never opened one is removed, with its peers.
     */
    fun prefetch(magnet: String) {
        val params = parseMagnet(withTrackers(magnet, openTrackers))
        val hash = params.infoHashes.best.toHex()
        synchronized(prefetched) {
            if (prefetched.remove(hash)) {
                prefetched += hash
                return
            }
            // Opened, playing or being opened: not this method's to remove.
            if (find(hash) != null) return
            prefetched += hash
            if (prefetched.size > MAX_PREFETCHED) {
                val oldest = prefetched.first()
                prefetched -= oldest
                find(oldest)?.let { session.remove(it) }
            }
        }
        params.savePath = downloadsDir.absolutePath
        params.flags =
            params.flags
                .and_(TorrentFlags.AUTO_MANAGED.inv())
                .and_(TorrentFlags.PAUSED.inv())
                .or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
        session.swig().async_add_torrent(params.swig())
    }

    /** Adds a .torrent file (or finds it in the session) and caches it. */
    fun openTorrent(bytes: ByteArray): TorrentHandle {
        val info =
            try {
                TorrentInfo.bdecode(bytes)
            } catch (e: IllegalArgumentException) {
                throw IOException(text(R.string.not_a_torrent_file), e)
            }
        val hash = info.infoHash().toHex()
        synchronized(prefetched) { prefetched.remove(hash) }
        File(torrentsDir, "$hash.torrent").takeUnless { it.exists() }?.writeBytes(bytes)
        // A magnet of this torrent that found no peers yet would keep waiting; the file has the metadata.
        find(hash)?.takeUnless { it.status().hasMetadata() }?.let {
            session.remove(it)
            awaitUntil(REMOVE_TIMEOUT_MS) { find(hash) == null }
        }
        if (find(hash) == null && !addCached(hash)) throw IOException(text(R.string.torrent_not_added, hash))
        return awaitMetadata(hash)
    }

    /** A torrent that was opened before, from the session or from the .torrent cache. */
    fun handle(hash: String): TorrentHandle {
        synchronized(prefetched) { prefetched.remove(hash) }
        if (find(hash) == null &&
            !addCached(hash)
        ) {
            throw IOException(text(R.string.torrent_not_found, hash))
        }
        return awaitMetadata(hash)
    }

    /** Removes [hashes] from the session and deletes their downloaded files. The .torrent cache stays. */
    fun remove(hashes: Collection<String>) {
        synchronized(prefetched) { prefetched.removeAll(hashes.toSet()) }
        hashes.forEach { hash ->
            find(hash)?.let { session.remove(it) }
            downloadPaths(hash).forEach { it.deleteRecursively() }
        }
    }

    val dhtNodes: Long get() = if (sessionLazy.isInitialized()) session.dhtNodes() else 0

    fun find(hash: String): TorrentHandle? = session.find(Sha1Hash.parseHex(hash))?.takeIf { it.isValid }

    // Loads the whole .torrent, not just its info dictionary, so the torrent keeps its trackers.
    private fun addCached(hash: String): Boolean {
        val file = File(torrentsDir, "$hash.torrent")
        if (!file.exists()) return false
        val error = error_code()
        val params = libtorrent.load_torrent_file(file.absolutePath, error, load_torrent_limits())
        if (error.value() != 0) throw IOException(text(R.string.torrent_damaged, hash, error.message()))
        params.setSave_path(downloadsDir.absolutePath)
        params.setFlags(params.getFlags().or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD))
        // A cached magnet was saved without its trackers; a release's own ones stay first.
        params.setTrackers(params.getTrackers().apply { addAll(openTrackers - toSet()) })
        session.swig().async_add_torrent(params)
        return true
    }

    /**
     * Blocks until [condition] holds, re-checked on every alert, at most [timeoutMs]; false when it timed out.
     * Interrupting the thread cancels the wait.
     */
    fun awaitUntil(
        timeoutMs: Long,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = if (timeoutMs == Long.MAX_VALUE) Long.MAX_VALUE else System.currentTimeMillis() + timeoutMs
        lock.withLock {
            while (!condition()) {
                if (System.currentTimeMillis() >= deadline) return false
                try {
                    // Bounded wait: an alert may fire between the check and the await.
                    changed.await(WAIT_STEP_MS, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException(e.message)
                }
            }
        }
        return true
    }
}

// Not private: called from the class, and lint forbids synthetic accessors.
internal fun TorrentEngine.awaitMetadata(
    hash: String,
    timeoutMs: Long = METADATA_TIMEOUT_MS,
): TorrentHandle {
    val isReady = awaitUntil(timeoutMs) { find(hash)?.status()?.hasMetadata() == true }
    if (!isReady) {
        val seconds = timeoutMs / MS_PER_SECOND
        throw IOException(text(R.string.no_peers, seconds))
    }
    return requireNotNull(find(hash))
}

// Deletes the files [keep] drops. Runs before the session starts, so no torrent has them open.
// Not private: called from the class, and lint forbids synthetic accessors.
internal fun trimDownloads(
    torrentsDir: File,
    downloadsDir: File,
    keep: (hash: String, fileIndex: Int) -> Boolean,
) {
    torrentsDir.listFiles().orEmpty().forEach { torrent ->
        val hash = torrent.nameWithoutExtension
        val info = runCatching { TorrentInfo(torrent) }.getOrNull() ?: return@forEach
        val files = info.files()
        val pieces =
            (0 until files.numFiles())
                .filter { files.fileSize(it) > 0 && !files.padFileAt(it) }
                .associateWith { FileSpan(files.fileOffset(it), files.fileSize(it), info.pieceLength()) }
                .mapValues { (_, span) -> span.pieceAt(0)..span.lastPiece }
        val (kept, dropped) = pieces.keys.partition { keep(hash, it) }
        val keptPieces = kept.flatMapTo(HashSet()) { listOf(pieces.getValue(it).first, pieces.getValue(it).last) }
        // A file that shares a piece with a kept one stays: without it that piece fails its check, and the kept
        // track could not start offline. Files only meet at their first and last pieces.
        dropped
            .filterNot { pieces.getValue(it).first in keptPieces || pieces.getValue(it).last in keptPieces }
            .forEach { File(files.filePath(it, downloadsDir.path)).delete() }
        // The part file holds pieces shared with kept files too.
        if (kept.isEmpty()) File(downloadsDir, ".$hash.parts").delete()
    }
    downloadsDir.walkBottomUp().filter { it != downloadsDir && it.isDirectory }.forEach { it.delete() }
}

/** The infohashes of every torrent opened before: their .torrent files are cached. */
val TorrentEngine.cachedHashes: List<String> get() = torrentsDir.listFiles().orEmpty().map { it.nameWithoutExtension }

/** An audio file of a cached torrent that is whole on disk: [name] is its path in the torrent [torrent]. */
data class WholeFile(
    val ref: TorrentRef,
    val name: String,
    val torrent: String,
    /** When it was last written on disk, in millis: when it finished downloading. */
    val modified: Long = 0L,
)

// libtorrent checked these torrents' pieces in this run, so their file progress is what is on disk.
private val CheckedStates =
    setOf(TorrentStatus.State.DOWNLOADING, TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING)

/**
 * The audio files of every cached torrent that are whole on disk: found whole by libtorrent in this run, or else
 * finished in an earlier one ([done], media URIs), and not deleted since by the cache limit, "Clear" or the
 * switches. Blocking.
 */
fun TorrentEngine.wholeAudio(done: Set<String>): List<WholeFile> =
    torrentsDir.listFiles().orEmpty().flatMap { torrent ->
        val hash = torrent.nameWithoutExtension
        val info = runCatching { TorrentInfo(torrent) }.getOrNull() ?: return@flatMap emptyList()
        val files = info.files()
        val progress = find(hash)?.takeIf { it.status().state() in CheckedStates }?.fileProgress()
        (0 until files.numFiles())
            .filter { isAudioFile(files.fileName(it)) }
            .filter { File(files.filePath(it, downloadsDir.path)).length() == files.fileSize(it) }
            // libtorrent's word first: a file deleted and partly downloaded again may still be in [done].
            .filter {
                progress?.let { p -> p.getOrNull(it) == files.fileSize(it) }
                    ?: (TorrentRef(hash, it).toUri() in done)
            }.map {
                val modified = File(files.filePath(it, downloadsDir.path)).lastModified()
                WholeFile(TorrentRef(hash, it), files.filePath(it), info.name(), modified)
            }
    }

/** Bytes of [hash]'s downloaded files on disk. */
fun TorrentEngine.downloadedBytes(hash: String): Long =
    downloadPaths(hash).sumOf { path -> path.walk().filter { it.isFile }.sumOf { it.length() } }

// The torrent's top folder (or single file) and its part file. shortcut: two torrents with the same top folder
// name share it, and deleting one deletes both; save each torrent under its hash if that shows up.
// Not private: called from the class, and lint forbids synthetic accessors.
internal fun TorrentEngine.downloadPaths(hash: String): List<File> {
    val name = runCatching { TorrentInfo(File(torrentsDir, "$hash.torrent")).name() }.getOrNull()
    return listOfNotNull(name?.let { File(downloadsDir, it) }, File(downloadsDir, ".$hash.parts"))
}

/** [magnet] with each of [trackers] it does not name yet. */
internal fun withTrackers(
    magnet: String,
    trackers: List<String>,
): String =
    magnet +
        trackers
            .map { URLEncoder.encode(it, Charsets.UTF_8.name()) }
            .filterNot { "tr=$it" in magnet }
            .joinToString("") { "&tr=$it" }

// Not private: called from the class, and lint forbids synthetic accessors.
internal fun parseMagnet(magnet: String): AddTorrentParams =
    try {
        AddTorrentParams.parseMagnetUri(magnet)
    } catch (e: IllegalArgumentException) {
        throw IOException(text(R.string.not_a_magnet), e)
    }

// Not private: called from the class, and lint forbids synthetic accessors.
internal fun torrentFileBytes(handle: TorrentHandle): ByteArray {
    val params = AddTorrentParams().apply { torrentInfo = handle.torrentFile() }
    return Vectors.byte_vector2bytes(libtorrent.write_torrent_file_buf_ex(params.swig()))
}

/**
 * Trackers of [handle] that ever answered, and all of them. Not TorrentHandle.trackers(): its entries
 * point into a native vector the GC may free while they are read, which crashed the JVM.
 */
fun trackerCounts(handle: TorrentHandle): Pair<Int, Int> {
    val entries = handle.swig().trackers()
    // The monitor keeps the vector reachable, so not freed, until its entries are read.
    return synchronized(entries) { entries.count { it.verified } to entries.size }
}
