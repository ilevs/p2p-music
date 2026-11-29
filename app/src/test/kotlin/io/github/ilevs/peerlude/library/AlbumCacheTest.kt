package io.github.ilevs.peerlude.library

import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.UserSettings
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.parseSoulseekUri
import io.github.ilevs.peerlude.engine.toUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.thread
import kotlin.random.Random

class AlbumCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun evictsTheLeastUsedUntilTheRestFitsAndNeverAPinnedOne() {
        val albums =
            listOf(
                CachedAlbum("liked", bytes = 5, score = 0.0, pinned = true),
                CachedAlbum("old", bytes = 3, score = 0.1, pinned = false),
                CachedAlbum("daily", bytes = 3, score = 9.0, pinned = false),
                CachedAlbum("once", bytes = 3, score = 1.0, pinned = false),
            )
        assertEquals(listOf("old", "once"), evict(albums, limitBytes = 8))
        assertEquals(listOf("old", "once", "daily"), evict(albums, limitBytes = 0))
        assertEquals(emptyList<String>(), evict(albums, limitBytes = 14))
    }

    @Test
    fun aUseHalvesInAWeek() {
        assertEquals(1.0, Use(2.0, 0).at(WEEK_MS), DELTA)
        assertEquals(2.0, Use(2.0, 0).bump(WEEK_MS).score, DELTA)
        assertEquals(1.0, null.bump(0).score, DELTA)
    }

    @Test
    fun keysASoulseekTrackByItsFolderAndATorrentTrackByItsHash() {
        val soulseek = SoulseekEngine(temp.newFolder())
        val track = SoulseekFile("user", "@@music\\Artist\\Album\\01.flac", SIZE).toUri()
        soulseek.target(requireNotNull(parseSoulseekUri(track))).apply {
            checkNotNull(parentFile).mkdirs()
            writeText("x")
        }
        val key = requireNotNull(soulseek.albumKey(track))
        assertEquals(setOf(key), soulseek.folders.keys)
        assertEquals(HASH, soulseek.albumKey(TorrentRef(HASH, 2).toUri()))
    }

    @Test
    fun readsTheLimitInGigabytes() {
        assertEquals(1_500_000_000L, UserSettings(cacheLimitGb = "1,5").cacheLimitBytes())
        assertNull(UserSettings(cacheLimitGb = " ").cacheLimitBytes())
    }

    // A listener with favourite albums (a few played often), new albums tried once, and recent ones replayed:
    // the share of plays that found their album still cached, with this policy and with plain LRU.
    @Test
    fun keepsMoreOfWhatIsReplayedThanLeastRecentlyUsed() {
        for (capacity in listOf(SMALL_CACHE, BIG_CACHE)) {
            val lrfu = hitRate(capacity) { use, now -> use.at(now) }
            val lru = hitRate(capacity) { use, _ -> use.atMs.toDouble() }
            println("METRIC cache_replay_hit_pct_$capacity=${(lrfu * PERCENT).toInt()}")
            println("METRIC cache_replay_hit_pct_lru_$capacity=${(lru * PERCENT).toInt()}")
            if (capacity == SMALL_CACHE) assertTrue("LRFU $lrfu, LRU $lru", lrfu > lru)
        }
    }

    private fun hitRate(
        capacity: Int,
        score: (Use, Long) -> Double,
    ): Double {
        val random = Random(seed = 7)
        val weights = (1..FAVOURITES).map { 1.0 / it }
        val recent = mutableListOf<String>()
        val uses = mutableMapOf<String, Use>()
        var hits = 0
        var next = 0
        repeat(PLAYS) { step ->
            val now = step * PLAY_EVERY_MS
            val roll = random.nextDouble()
            val album =
                when {
                    roll < FAVOURITE_SHARE -> "fav${pick(random, weights)}"
                    roll < REPLAY_SHARE && recent.isNotEmpty() -> recent.takeLast(RECENT).random(random)
                    else -> "new${next++}".also { recent += it }
                }
            if (album in uses) hits++
            uses[album] = uses[album].bump(now)
            val cached = uses.map { (hash, use) -> CachedAlbum(hash, 1, score(use, now), hash == album) }
            evict(cached, capacity.toLong()).forEach(uses::remove)
        }
        return hits.toDouble() / PLAYS
    }

    @Test
    fun likedAlbumsArePinnedWhateverTheirSource() {
        val torrent = SavedAlbum(Album("t", "T", "A", "2000"), HASH)
        val soulseek = "slsk:user/Album"
        val keys = mapOf("s" to soulseek, "other" to "slsk:user/Other")
        val pinned = pinnedKeys(setOf("shown"), setOf("t", "s"), listOf(torrent), keys)
        assertEquals(setOf("shown", HASH, soulseek), pinned)
        val albums = (pinned + "slsk:user/Other").map { CachedAlbum(it, SIZE, 0.0, it in pinned) }
        assertEquals(listOf("slsk:user/Other"), evict(albums, 0))
    }

    @Test
    fun evictionWaitsOutAnAlbumThatOpens() {
        val lock = ReentrantReadWriteLock()
        val opening = CountDownLatch(1)
        val done = CountDownLatch(1)
        val open =
            thread {
                lock.read {
                    opening.countDown()
                    done.await()
                }
            }
        opening.await()
        var ran = false
        assertNull(lock.unlessOpening { ran = true })
        assertFalse(ran)
        done.countDown()
        open.join()
        assertEquals(1, lock.unlessOpening { 1 })
    }

    private fun pick(
        random: Random,
        weights: List<Double>,
    ): Int {
        var roll = random.nextDouble() * weights.sum()
        return weights.indexOfFirst { weight -> (roll - weight).also { roll = it } < 0 }.coerceAtLeast(0)
    }

    private companion object {
        const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L
        const val DELTA = 1e-9
        const val PLAYS = 3000
        const val PLAY_EVERY_MS = 4 * 60 * 60 * 1000L
        const val FAVOURITES = 30
        const val FAVOURITE_SHARE = 0.6
        const val REPLAY_SHARE = 0.75
        const val RECENT = 5
        const val SMALL_CACHE = 5
        const val BIG_CACHE = 10
        const val PERCENT = 100
        const val SIZE = 100L
        const val HASH = "0123456789abcdef0123456789abcdef01234567"
    }
}
