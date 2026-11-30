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
        model: Separator,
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
    fun takesInNoMoreThanTheNextChunk() {
        val model = mdxSeparator { it }
        val bytes = ByteBuffer.allocate(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        input.forEach(bytes::putShort)
        bytes.flip()
        Split(RATE, model, { 0f }, noEvents).add(bytes, 2)
        // The rest stays with the player, which then keeps handing it over and takes the mix meanwhile.
        assertEquals(model.chunk - model.trim, input.size / 2 - bytes.remaining() / 4)
    }

    @Test
    fun aModelThatKeepsEverythingGivesTheInputBackInPlace() {
        val out = play(mdxSeparator { it }, voice = 0f)
        assertEquals(input.size, out.size)
        // The STFT round trip only drops the Nyquist bin and rounds.
        val worst = input.indices.maxOf { abs(input[it] - out[it]) }
        assertTrue("worst sample error $worst", worst <= 4)
    }

    @Test
    fun theVoiceSliderMixesTheOriginalBackIn() {
        val silentModel = mdxSeparator { FloatArray(SPECTRUM_SIZE) }
        assertTrue(play(silentModel, voice = 0f).all { it == 0.toShort() })
        val original = play(silentModel, voice = 1f)
        assertTrue(input.indices.all { abs(input[it] - original[it]) <= 1 })
    }

    @Test
    fun spleeterRemovesWhatItsMaskCallsVocalsInPlace() {
        val none = { _: FloatArray -> FloatArray(SPLEETER_SIZE) }
        // No vocals found: the instrumental is the mix itself.
        val kept = play(spleeterSeparator(none, { it }), voice = 0f)
        assertEquals(input.size, kept.size)
        assertTrue(input.indices.all { abs(input[it] - kept[it]) <= 4 })
        // All of it vocals: the tones, under 11 kHz, are gone; only the clicks where they start and stop stay.
        val gone = play(spleeterSeparator({ it }, none), voice = 0f)
        val edge = 2 * 8_192
        assertTrue((edge until gone.size - edge).all { abs(gone[it].toInt()) <= 4 })
    }
}
