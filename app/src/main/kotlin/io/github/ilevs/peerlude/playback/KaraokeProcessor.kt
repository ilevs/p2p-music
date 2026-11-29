package io.github.ilevs.peerlude.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Frames handed to the sink at once, as the model's output comes in.
private const val OUTPUT_FRAMES = 4_096

/**
 * Removes the vocals from what the player plays when [split] gives a [Split] at a flush (a seek, a new format), and
 * passes the audio through when it gives null. The sink takes the decoded audio in ahead of the speaker as fast as
 * this processor accepts it, so the model runs ahead of playback; until its first chunk the speaker stays silent and
 * the position waits.
 */
@OptIn(UnstableApi::class) // BaseAudioProcessor, the way into the player's audio path
class KaraokeProcessor(
    private val split: (sampleRate: Int) -> Split?,
) : BaseAudioProcessor() {
    private var running: Split? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..2) {
            inputAudioFormat
        } else {
            AudioFormat.NOT_SET
        }

    override fun onFlush() {
        running?.stop()
        running = split(inputAudioFormat.sampleRate)
    }

    override fun onReset() {
        running?.stop()
        running = null
    }

    override fun onQueueEndOfStream() {
        running?.endInput()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val split = running
        if (split == null) {
            replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
        } else {
            split.add(inputBuffer.order(ByteOrder.LITTLE_ENDIAN), inputAudioFormat.channelCount)
        }
    }

    override fun getOutput(): ByteBuffer {
        val split = running
        if (split != null && !hasPendingOutput()) {
            val channels = inputAudioFormat.channelCount
            val samples = split.take(OUTPUT_FRAMES, channels)
            if (samples.isNotEmpty()) {
                val out = replaceOutputBuffer(samples.size * 2)
                samples.forEach(out::putShort)
                out.flip()
            }
        }
        return super.getOutput()
    }

    override fun isEnded(): Boolean = super.isEnded() && running?.isDrained != false
}
