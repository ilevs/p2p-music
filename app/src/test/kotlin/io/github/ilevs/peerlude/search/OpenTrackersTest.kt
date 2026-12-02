package io.github.ilevs.peerlude.search

import io.github.ilevs.peerlude.engine.BEST_TRACKERS
import io.github.ilevs.peerlude.engine.withTrackers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenTrackersTest {
    @Test
    fun readsTheListWithItsBlankLines() {
        assertEquals(BEST_TRACKERS, parseTrackerList(BEST_TRACKERS.joinToString("\n\n", postfix = "\n\n")))
    }

    @Test
    fun refusesAnythingButTrackerAddresses() {
        assertNull(parseTrackerList("<html><body>Rate limited</body></html>"))
        assertNull(parseTrackerList((BEST_TRACKERS + "javascript:alert(1)").joinToString("\n")))
        assertNull(parseTrackerList(BEST_TRACKERS.take(2).joinToString("\n")))
    }

    @Test
    fun addsOnlyTrackersTheMagnetLacks() {
        val magnet = "magnet:?xt=urn:btih:abc&tr=udp%3A%2F%2Fexplodie.org%3A6969%2Fannounce"
        val trackers = listOf("udp://explodie.org:6969/announce", "http://tracker2.dler.org:80/announce")

        assertEquals("$magnet&tr=http%3A%2F%2Ftracker2.dler.org%3A80%2Fannounce", withTrackers(magnet, trackers))
    }
}
