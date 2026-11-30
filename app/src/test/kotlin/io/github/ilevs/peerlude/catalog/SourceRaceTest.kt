package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.search.SearchResult
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class SourceRaceTest {
    private val album = Album("a", "Пыяла", "АИГЕЛ", "2020")
    private val state = MutableStateFlow(CatalogState(sourcesOf = album.id))

    @Test
    fun theFirstToSendWinsOverTheFirstListed() {
        val race = SourceRace(album, state) { false }
        val seedless = result("rutor", seeds = 1)
        val peer = result("peer")
        val peerMayStart = CountDownLatch(1)
        val dropped = mutableListOf<String>()
        race.run("rutor") {
            race.listed(seedless, opened("rutor"))
            peerMayStart.await()
            Thread.sleep(SLOW_MS)
            race.started(Lap(seedless, opened("rutor"), lost = { dropped += "rutor" }))
        }
        race.run("peer") {
            peerMayStart.await()
            race.started(Lap(peer, opened("peer")))
        }

        // The seedless release lists first, so its tracks show at once...
        val shown = checkNotNull(race.next(Long.MAX_VALUE))
        assertEquals(seedless, shown.pick)
        assertNull(shown.startMs)
        peerMayStart.countDown()
        // ...but the peer sends first and plays.
        val winner = checkNotNull(race.firstStart(WAIT_MS))
        assertEquals(peer, winner.pick)
        race.finish(winner)
        assertTrue(race.isOver)
        // The release that sent after the race was over drops what it got.
        assertNull(race.next(WAIT_MS))
        assertEquals(listOf("rutor"), dropped)
        // The picker lists the sources by how soon they sent.
        assertEquals(listOf(peer.id, seedless.id), ranked(listOf(seedless, peer), state.value.starts).map { it.id })
    }

    @Test
    fun noSourceAtAllEndsTheRace() {
        val race = SourceRace(album, state) { false }
        race.run("trackers") { error("nothing found") }
        assertNull(race.next(WAIT_MS))
        assertNull(race.firstStart(WAIT_MS))
    }

    private fun result(
        id: String,
        seeds: Int = 0,
    ) = SearchResult(id, id, "", 0, seeds, 0, source = id)

    private fun opened(name: String) = OpenedAlbum(null, name, emptyList())

    private companion object {
        const val WAIT_MS = 5_000L
        const val SLOW_MS = 300L
    }
}
