package io.github.ilevs.peerlude.playback

import java.nio.ByteBuffer

private const val FULL_SCALE = 32_767f

// The decoded audio taken in ahead of the speaker, waiting for the model or played from its output: about 17 s.
private const val MAX_AHEAD = 3 * GEN

/** What a [Split] reports: the time of each model call and the first sound. */
interface SplitEvents {
    fun onChunk(
        computeMs: Long,
        audioMs: Long,
    )

    fun onFirstSound()

    fun onModelFailed(error: Exception)
}

/**
 * One run of the model over a stream from a flush on: takes stereo PCM in, separates it on its own thread chunk by
 * chunk and gives back the instrumental mixed with [voice] (0 to 1) of the vocals, which are the original minus it.
 * [model] maps a spectrum of [SPECTRUM_SIZE] floats to the instrumental's.
 */
class Split(
    private val sampleRate: Int,
    private val model: (FloatArray) -> FloatArray,
    private val voice: () -> Float,
    private val events: SplitEvents,
) {
    private class Block(
        val instLeft: FloatArray,
        val instRight: FloatArray,
        val origLeft: FloatArray,
        val origRight: FloatArray,
    ) {
        var read = 0
    }

    private val lock = Object()

    // The input on a timeline that starts TRIM samples of silence early, so the first chunk has context too.
    private val left = FloatArray(TRIM + MAX_AHEAD)
    private val right = FloatArray(TRIM + MAX_AHEAD)
    private var size = TRIM
    private val blocks = ArrayDeque<Block>()
    private var outFrames = 0
    private var isInputEnded = false
    private var isStopped = false
    private var isWorking = true
    private var isHeard = false
    private var isModelBroken = false

    init {
        Thread(::work, "karaoke").apply { isDaemon = true }.start()
    }

    /** All input was separated and played. */
    val isDrained: Boolean get() = synchronized(lock) { !isWorking && blocks.isEmpty() }

    /** Takes what fits of [buffer] (16-bit PCM of [channels]); the rest stays there for later. */
    fun add(
        buffer: ByteBuffer,
        channels: Int,
    ) = synchronized(lock) {
        val room = MAX_AHEAD - (size - TRIM) - outFrames
        val frames = minOf(buffer.remaining() / (2 * channels), room)
        repeat(frames) {
            val l = buffer.getShort() / FULL_SCALE
            left[size] = l
            right[size] = if (channels == 2) buffer.getShort() / FULL_SCALE else l
            size++
        }
        lock.notifyAll()
    }

    fun endInput() =
        synchronized(lock) {
            isInputEnded = true
            lock.notifyAll()
        }

    fun stop() =
        synchronized(lock) {
            isStopped = true
            lock.notifyAll()
        }

    /** Up to [frames] frames of the mix as interleaved 16-bit samples of [channels]; empty while the model runs. */
    fun take(
        frames: Int,
        channels: Int,
    ): ShortArray {
        val gain = voice()
        val out = ShortArray(frames * channels)
        var n = 0
        synchronized(lock) {
            while (n < out.size) {
                val block = blocks.firstOrNull() ?: break
                val i = block.read++
                val l = block.instLeft[i] + gain * (block.origLeft[i] - block.instLeft[i])
                val r = block.instRight[i] + gain * (block.origRight[i] - block.instRight[i])
                if (channels == 2) {
                    out[n++] = l.toPcm()
                    out[n++] = r.toPcm()
                } else {
                    out[n++] = ((l + r) / 2).toPcm()
                }
                if (block.read == block.origLeft.size) blocks.removeFirst()
                outFrames--
            }
        }
        if (n > 0 && !isHeard) {
            isHeard = true
            events.onFirstSound()
        }
        return out.copyOf(n)
    }

    private fun Float.toPcm(): Short = (coerceIn(-1f, 1f) * FULL_SCALE).toInt().toShort()

    private fun work() {
        while (true) {
            val chunk = nextChunk() ?: break
            val (inLeft, inRight, valid) = chunk
            val started = System.nanoTime()
            val (outLeft, outRight) = separate(inLeft, inRight)
            events.onChunk((System.nanoTime() - started) / NS_PER_MS, valid * MS_PER_S / sampleRate)
            val block =
                Block(
                    outLeft.copyOfRange(TRIM, TRIM + valid),
                    outRight.copyOfRange(TRIM, TRIM + valid),
                    inLeft.copyOfRange(TRIM, TRIM + valid),
                    inRight.copyOfRange(TRIM, TRIM + valid),
                )
            synchronized(lock) {
                if (isStopped) return
                blocks.addLast(block)
                outFrames += valid
                left.copyInto(left, 0, valid, size)
                right.copyInto(right, 0, valid, size)
                size -= valid
            }
        }
        synchronized(lock) { isWorking = false }
    }

    // Waits for a full chunk, or the last one; null when stopped or done. The chunk, padded with silence at the
    // end of the stream, and how many of its middle frames are real.
    private fun nextChunk(): Triple<FloatArray, FloatArray, Int>? =
        synchronized(lock) {
            while (!isStopped && size < CHUNK && !isInputEnded) lock.wait()
            if (isStopped || size <= TRIM) return null
            val frames = minOf(size, CHUNK)
            Triple(
                left.copyOf(CHUNK).also { it.fill(0f, frames) },
                right.copyOf(CHUNK).also { it.fill(0f, frames) },
                minOf(GEN, size - TRIM),
            )
        }

    // A model that fails (out of memory, a broken file) leaves the original playing rather than silence.
    private fun separate(
        inLeft: FloatArray,
        inRight: FloatArray,
    ): Pair<FloatArray, FloatArray> {
        if (!isModelBroken) {
            try {
                return instrumental(inLeft, inRight, model)
            } catch (e: IllegalStateException) {
                isModelBroken = true
                events.onModelFailed(e)
            } catch (e: OutOfMemoryError) {
                isModelBroken = true
                events.onModelFailed(IllegalStateException(e))
            }
        }
        return inLeft to inRight
    }

    private companion object {
        const val MS_PER_S = 1_000L
        const val NS_PER_MS = 1_000_000L
    }
}
