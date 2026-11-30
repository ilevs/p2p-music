package io.github.ilevs.peerlude.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatTest {
    @Test
    fun silenceDoesNotPulse() {
        val beat = Beat()
        repeat(100) { assertEquals(0f, beat.next(0f), 0f) }
    }

    @Test
    fun aHitOverQuietPulsesAndFades() {
        val beat = Beat()
        repeat(100) { beat.next(0.1f) }
        val hit = beat.next(0.8f)
        assertTrue("hit $hit", hit > 0.5f)
        var after = hit
        repeat(30) { after = beat.next(0.1f) }
        assertTrue("after $after", after < 0.1f)
    }
}
