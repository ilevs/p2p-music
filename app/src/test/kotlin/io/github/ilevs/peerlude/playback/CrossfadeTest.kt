package io.github.ilevs.peerlude.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class CrossfadeTest {
    @Test
    fun fadeKeepsTheLoudnessAndEndsOnTheNewTrack() {
        assertEquals(0f, fadeVolumes(0f).first, 1e-6f)
        assertEquals(1f, fadeVolumes(0f).second, 1e-6f)
        assertEquals(1f, fadeVolumes(1f).first, 1e-6f)
        assertEquals(0f, fadeVolumes(1f).second, 1e-6f)
        // Equal power: no dip in the middle of the fade.
        listOf(0.25f, 0.5f, 0.75f).forEach { t ->
            val (incoming, outgoing) = fadeVolumes(t)
            assertEquals(1f, incoming * incoming + outgoing * outgoing, 1e-5f)
        }
    }
}
