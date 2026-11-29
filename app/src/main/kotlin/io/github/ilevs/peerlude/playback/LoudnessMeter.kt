package io.github.ilevs.peerlude.playback

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

private const val HISTORY = 64
private const val FULL_SCALE = 32_768f

// Every n-th sample is enough for a loudness envelope, and keeps the audio thread's work small.
private const val SAMPLE_STEP = 4

/**
 * Passes the player's PCM through unchanged and keeps the loudness of each buffer, for the player's glow to pulse
 * with. Reads the decoded audio itself, so it needs no microphone permission, unlike android.media.audiofx.Visualizer.
 */
@OptIn(UnstableApi::class) // BaseAudioProcessor, the way to see the decoded audio
class LoudnessMeter : BaseAudioProcessor() {
    private val times = LongArray(HISTORY)
    private val levels = FloatArray(HISTORY)

    @Volatile
    private var next = 0

    /**
     * The loudness (0 to 1) of the audio processed [agoMs] before now. The sink processes audio this far ahead of
     * the speaker, so the glow reads the past to stay on the beat.
     */
    fun level(agoMs: Long): Float {
        val at = SystemClock.elapsedRealtime() - agoMs
        val last = next
        // Newest first: the first buffer processed before [at] is the one playing at [at].
        return (1..HISTORY).map { (last - it + HISTORY) % HISTORY }.firstOrNull { times[it] in 1..at }?.let {
            levels[it]
        } ?: 0f
    }

    // Float output and other encodings pass by unmeasured: the meter then stays inactive.
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val samples = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var sum = 0.0
        var count = 0
        for (i in 0 until samples.remaining() step SAMPLE_STEP) {
            val sample = samples[i] / FULL_SCALE
            sum += sample * sample
            count++
        }
        val slot = next
        levels[slot] = if (count > 0) sqrt(sum / count).toFloat() else 0f
        times[slot] = SystemClock.elapsedRealtime()
        next = (slot + 1) % HISTORY
        replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
    }
}

/** The player's renderers with [meter] in the audio path. */
@OptIn(UnstableApi::class) // DefaultAudioSink.Builder, the way to add an audio processor
class MeteredRenderers(
    context: Context,
    private val meter: LoudnessMeter,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink =
        DefaultAudioSink
            .Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf(meter))
            .build()
}
