package io.github.ilevs.peerlude.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class WaveformTest {
    @Test
    fun barsAreEnergyAgainstTheLoudestKnownBar() {
        val sums = doubleArrayOf(4.0, 2.0, 0.0, 100.0)
        val counts = intArrayOf(4, 4, 4, 1)
        // The last bar is not downloaded yet: it neither shows nor sets the scale.
        assertArrayEquals(floatArrayOf(1f, 0.5f, 0f, UNKNOWN_BAR), waveformLevels(sums, counts, known = 3), 1e-6f)
        assertArrayEquals(floatArrayOf(0.01f, 0.005f, 0f, 1f), waveformLevels(sums, counts), 1e-6f)
    }

    @Test
    fun silenceIsFlatNotUnknown() {
        assertArrayEquals(floatArrayOf(0f, 0f), waveformLevels(DoubleArray(2), intArrayOf(5, 0)), 0f)
    }
}
