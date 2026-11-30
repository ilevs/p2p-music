package io.github.ilevs.peerlude.library

import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.parseSoulseekUri
import io.github.ilevs.peerlude.engine.parseTorrentUri
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.pow

// A week: an album played daily keeps a high score, one played once a month ago is worth little.
private const val HALF_LIFE_MS = 7 * 24 * 60 * 60 * 1000.0
private const val SOULSEEK_KEY = "slsk:"
private const val BYTES_PER_GB = 1_000_000_000.0

// Album keys kept for albums not liked: enough for the history (100) to keep its keys until one is liked.
private const val ALBUM_KEYS_SIZE = 200

// Below this an album is as good as never used, and its entry goes: about 46 days after its last use.
private const val FORGOTTEN_SCORE = 0.01

/**
 * How much an album was used, LRFU style (Lee et al., IEEE Trans. Computers 2001): every play or open adds 1 and the
 * sum halves every [HALF_LIFE_MS], so both a frequent and a recent album score high.
 */
data class Use(
    val score: Double,
    val atMs: Long,
)

/** The score at [nowMs]. */
fun Use.at(nowMs: Long): Double = score * 0.5.pow((nowMs - atMs) / HALF_LIFE_MS)

/** [this] with one more use at [nowMs]; null is an album never used. */
fun Use?.bump(nowMs: Long): Use = Use((this?.at(nowMs) ?: 0.0) + 1, nowMs)

/** One torrent's downloaded data on the device. [pinned]: liked, playing or on screen, never deleted. */
data class CachedAlbum(
    val hash: String,
    val bytes: Long,
    val score: Double,
    val pinned: Boolean,
)

/** The albums to delete, lowest score first, until the rest fits in [limitBytes]. Pinned ones stay even over it. */
fun evict(
    albums: List<CachedAlbum>,
    limitBytes: Long,
): List<String> {
    var total = albums.sumOf { it.bytes }
    // A sequence, so each album's size is subtracted before the next one is checked.
    return albums
        .filterNot { it.pinned }
        .sortedBy { it.score }
        .asSequence()
        .takeWhile { total > limitBytes }
        .onEach { total -= it.bytes }
        .map { it.hash }
        .toList()
}

/** Counts one use of torrent [hash]. Main thread only, so two uses never overwrite each other. */
fun SettingsStore.use(
    hash: String,
    nowMs: Long,
) {
    val all = uses
    uses = all.filterValues { it.at(nowMs) > FORGOTTEN_SCORE } + (hash to all[hash].bump(nowMs))
}

/**
 * Remembers that catalog album [albumId] showed from cache key [key], so a liked one stays whatever its source.
 * Keeps the liked albums' keys and the latest others. Main thread only.
 */
fun SettingsStore.keyAlbum(
    albumId: String,
    key: String,
) {
    val liked = liked().mapTo(HashSet()) { it.id }
    val others = (albumKeys - albumId).toList()
    val kept = others.filterIndexed { i, (id, _) -> id in liked || i >= others.size - ALBUM_KEYS_SIZE }
    albumKeys = kept.toMap() + (albumId to key)
}

/** What eviction never deletes: [keep] and the liked albums, from a torrent in the [library] or any [albumKeys]. */
fun pinnedKeys(
    keep: Set<String>,
    liked: Set<String>,
    library: List<SavedAlbum>,
    albumKeys: Map<String, String>,
): Set<String> =
    keep + library.filter { it.album.id in liked }.map { it.hash } + albumKeys.filterKeys { it in liked }.values

/**
 * Runs [block] only while no album opens (an open holds a read lock): the album opening has no use counted yet and
 * would go first. Null when skipped. Opens wait for [block], so none starts on files it deletes.
 */
fun <T> ReentrantReadWriteLock.unlessOpening(block: () -> T): T? {
    val write = writeLock()
    if (!write.tryLock()) return null
    return try {
        block()
    } finally {
        write.unlock()
    }
}

/** The cache limit in bytes, or null for none. A comma works as the decimal point too. */
fun UserSettings.cacheLimitBytes(): Long? =
    cacheLimitGb
        .trim()
        .replace(',', '.')
        .toDoubleOrNull()
        ?.takeIf { it >= 0 }
        ?.let { (it * BYTES_PER_GB).toLong() }

/** What the cache counts uses and sizes by: a torrent's infohash, or `slsk:<user>/<folder>` for Soulseek files. */
fun SoulseekEngine.albumKey(mediaId: String): String? =
    parseTorrentUri(mediaId)?.hash
        ?: parseSoulseekUri(mediaId)?.let { SOULSEEK_KEY + target(it).parentFile?.relativeTo(dir)?.path }

/** The Soulseek folders on disk, by [albumKey]. */
val SoulseekEngine.folders: Map<String, File>
    get() =
        dir
            .listFiles()
            .orEmpty()
            .flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isDirectory }
            .associateBy { SOULSEEK_KEY + it.relativeTo(dir).path }
