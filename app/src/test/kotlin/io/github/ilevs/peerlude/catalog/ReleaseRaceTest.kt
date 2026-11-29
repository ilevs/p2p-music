package io.github.ilevs.peerlude.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch

class ReleaseRaceTest {
    @Test
    fun theFirstToFillWinsWhateverItsRank() {
        val third = CountDownLatch(1)
        val race =
            raceFirstFilled(
                3,
                { "release $it" },
                { release, stop ->
                    val isThird = release == "release 2"
                    if (isThird) third.countDown() else third.await()
                    isThird || waitForStop(stop)
                },
                { 0L },
            )
        assertEquals(2 to "release 2", race)
    }

    @Test
    fun withNoneFilledTheMostDownloadedWinsAndTheBetterRankedOnATie() {
        val bytes = mapOf("a" to 5L, "b" to 9L, "c" to 9L)
        val race = raceFirstFilled(3, { listOf("a", "b", "c")[it] }, { _, _ -> false }, { bytes.getValue(it) })
        assertEquals(1 to "b", race)
    }

    @Test
    fun aReleaseStillOpeningDoesNotHoldUpTheWinner() {
        val never = CountDownLatch(1)
        val race =
            raceFirstFilled(
                2,
                { rank ->
                    if (rank == 0) never.await()
                    listOf("stuck", "live")[rank]
                },
                { _, _ -> true },
                { 0L },
            )
        never.countDown()
        assertEquals(1 to "live", race)
    }

    @Test
    fun noneOpenedIsNoWinner() {
        assertNull(raceFirstFilled<String>(3, { error("no metadata") }, { _, _ -> true }, { 0L }))
    }

    // A loser's wait ends once it is told to stop, and it did not fill.
    private fun waitForStop(stop: () -> Boolean): Boolean {
        while (!stop()) Thread.sleep(1)
        return false
    }
}
