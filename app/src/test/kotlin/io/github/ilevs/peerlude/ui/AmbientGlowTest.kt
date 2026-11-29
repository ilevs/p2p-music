package io.github.ilevs.peerlude.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val RED = 0xFFE01010.toInt()
private const val DARK_RED = 0xFFD00808.toInt()
private const val BLUE = 0xFF1020F0.toInt()
private const val YELLOW = 0xFFF0F000.toInt()

class AmbientGlowTest {
    @Test
    fun theColourCoveringMostOfTheCoverComesFirst() {
        val pixels = IntArray(60) { RED } + IntArray(60) { DARK_RED } + IntArray(50) { BLUE } + IntArray(20) { YELLOW }
        val colors = dominantColors(pixels, count = 3)
        assertEquals(3, colors.size)
        // The two reds are one cluster, between them; blue next, yellow last.
        assertTrue(Integer.toHexString(colors[0]), colors[0] shr 16 and 0xFF in 0xD0..0xE0)
        assertEquals(BLUE, colors[1])
        assertEquals(YELLOW, colors[2])
    }

    @Test
    fun anEmptyCoverHasNoColours() {
        assertEquals(emptyList<Int>(), dominantColors(IntArray(0)))
    }
}
