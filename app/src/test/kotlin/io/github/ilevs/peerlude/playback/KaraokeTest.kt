package io.github.ilevs.peerlude.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val RATE = 44_100

class KaraokeTest {
    private val noEvents =
        object : SplitEvents {
            override fun onChunk(
                computeMs: Long,
                audioMs: Long,
            ) = Unit

            override fun onFirstSound() = Unit

            override fun onModelFailed(error: Exception) = Unit
        }

    // 13 s of two tones, left and right apart: more than two chunks and a short last one.
    private val input =
        ShortArray(2 * 13 * RATE) { i ->
            val t = (i / 2).toDouble() / RATE
            val hz = if (i % 2 == 0) 440.0 else 1_250.0
            (sin(2 * PI * hz * t) * 12_000).toInt().toShort()
        }

    // Feeds [input] through a split as the sink would and returns everything it played.
    private fun play(
        model: (FloatArray) -> FloatArray,
        voice: Float,
    ): ShortArray {
        val split = Split(RATE, model, { voice }, noEvents)
        val bytes = ByteBuffer.allocate(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        input.forEach(bytes::putShort)
        bytes.flip()
        val out = ArrayList<Short>()
        val deadline = System.currentTimeMillis() + 120_000
        while (!split.isDrained) {
            assertTrue("the split stalled", System.currentTimeMillis() < deadline)
            if (bytes.hasRemaining()) {
                split.add(bytes, 2)
                if (!bytes.hasRemaining()) split.endInput()
            }
            val taken = split.take(4_096, 2)
            out += taken.toList()
            if (taken.isEmpty()) Thread.sleep(5)
        }
        return out.toShortArray()
    }

    @Test
    fun aModelThatKeepsEverythingGivesTheInputBackInPlace() {
        val out = play({ it }, voice = 0f)
        assertEquals(input.size, out.size)
        // The STFT round trip only drops the Nyquist bin and rounds.
        val worst = input.indices.maxOf { abs(input[it] - out[it]) }
        assertTrue("worst sample error $worst", worst <= 4)
    }

    @Test
    fun theVoiceSliderMixesTheOriginalBackIn() {
        val silentModel = { _: FloatArray -> FloatArray(SPECTRUM_SIZE) }
        assertTrue(play(silentModel, voice = 0f).all { it == 0.toShort() })
        val original = play(silentModel, voice = 1f)
        assertTrue(input.indices.all { abs(input[it] - original[it]) <= 1 })
    }
}
