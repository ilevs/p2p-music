package io.github.ilevs.peerlude.playback

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import android.os.SystemClock
import io.github.ilevs.peerlude.engine.FileSpan
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.parseSoulseekUri
import io.github.ilevs.peerlude.engine.parseTorrentUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.logging.Logger

/** How many bars a track's waveform has. */
const val WAVEFORM_BARS = 64

/** A bar of a part of the track that is not on disk yet. */
const val UNKNOWN_BAR = -1f

private const val POLL_MS = 1_000L
private const val CODEC_TIMEOUT_US = 10_000L
private const val BYTE_MAX = 255f

// Every n-th sample is enough for a bar's loudness, and keeps the decode cheap.
private const val SAMPLE_STEP = 8

private val log = Logger.getLogger("peerlude")

/**
 * The waveforms of tracks, for the full player's seek bar. A track is decoded from its file on disk as far as it has
 * come in, waiting for the rest without asking for it, so the decode never competes with the sound; finished ones are
 * kept in [dir], so a track played before shows its waveform at once.
 */
class Waveforms(
    private val engine: TorrentEngine,
    private val soulseek: SoulseekEngine,
    private val dir: File,
    // One decode at a time, below the player's threads, so the music never stutters for it.
    private val decoder: CoroutineDispatcher =
        Executors
            .newSingleThreadExecutor { task ->
                Thread {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    task.run()
                }
            }.asCoroutineDispatcher(),
) {
    /**
     * The loudness (0 to 1) of each of [WAVEFORM_BARS] parts of the track [mediaId], [UNKNOWN_BAR] for the parts not
     * on disk yet: again and again as the file comes in, until all of it is known. Nothing for a file the platform
     * cannot decode.
     */
    fun of(mediaId: String): Flow<FloatArray> =
        channelFlow {
            val cached = File(dir, UUID.nameUUIDFromBytes(mediaId.toByteArray()).toString())
            if (cached.length() == WAVEFORM_BARS.toLong()) {
                send(cached.readBytes().map { it.toUByte().toFloat() / BYTE_MAX }.toFloatArray())
                return@channelFlow
            }
            val source = source(mediaId) { !isActive } ?: return@channelFlow
            val started = SystemClock.elapsedRealtime()
            val bars = runCatching { decodeWaveform(source, { !isActive }) { trySend(it) } }.getOrNull()
            if (bars != null && isActive) {
                log.info { "waveform «${source.name}»: ${SystemClock.elapsedRealtime() - started} ms" }
                send(bars)
                // Only a cache: a full disk (or the system clearing the cache dir) must not close the app.
                runCatching {
                    dir.mkdirs()
                    cached.writeBytes(ByteArray(bars.size) { (bars[it] * BYTE_MAX).toInt().toByte() })
                }.onFailure { log.warning { "waveform cache «${source.name}»: $it" } }
            }
        }.conflate().flowOn(decoder)

    // The track's file as it comes in, or null for a track not open here.
    private fun source(
        mediaId: String,
        stop: () -> Boolean,
    ): DownloadingFile? =
        parseSoulseekUri(mediaId)?.let { remote ->
            val done = soulseek.target(remote)
            // The .part file is renamed when complete.
            val part = File(done.path + ".part")
            DownloadingFile(
                remote.size,
                stop,
                done.name,
                file = { if (done.exists()) done else part },
                has = { done.length() == remote.size || part.length() > it },
            )
        } ?: parseTorrentUri(mediaId)?.let { torrentSource(it, stop) }

    private fun torrentSource(
        ref: TorrentRef,
        stop: () -> Boolean,
    ): DownloadingFile? {
        val handle = engine.find(ref.hash)?.takeIf { it.torrentFile() != null } ?: return null
        val info = handle.torrentFile()
        val files = info.files()
        val span = FileSpan(files.fileOffset(ref.fileIndex), files.fileSize(ref.fileIndex), info.pieceLength())
        val file = File(files.filePath(ref.fileIndex, handle.savePath()))
        return DownloadingFile(
            span.size,
            stop,
            file.name,
            { file },
            { handle.havePiece(span.pieceAt(it)) },
            span::pieceEnd,
        )
    }
}

/**
 * A file of [size] bytes that is still coming in: a read waits until [has] holds for its position, and reads at
 * most to [readableUntil] that position, from [file]. A read throws once [stop] holds.
 */
private class DownloadingFile(
    private val size: Long,
    private val stop: () -> Boolean,
    val name: String,
    private val file: () -> File,
    private val has: (Long) -> Boolean,
    private val readableUntil: (Long) -> Long = { size },
) : MediaDataSource() {
    override fun getSize(): Long = size

    override fun readAt(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (position >= size) return -1
        if (!has(position)) {
            while (!has(position)) {
                if (stop()) throw IOException("Stopped")
                Thread.sleep(POLL_MS)
            }
            // libtorrent reports a piece before its blocks leave the write queue: give them time to land.
            Thread.sleep(POLL_MS)
        }
        val toRead = minOf(length.toLong(), readableUntil(position) - position).toInt()
        return RandomAccessFile(file(), "r").use {
            it.seek(position)
            it.read(buffer, offset, toRead)
        }
    }

    override fun close() = Unit
}

/**
 * Each bar's loudness from its summed squared samples and their count: its energy against the loudest bar's.
 * Bars from [known] on are [UNKNOWN_BAR].
 */
internal fun waveformLevels(
    sums: DoubleArray,
    counts: IntArray,
    known: Int = sums.size,
): FloatArray {
    val energy = sums.indices.map { if (counts[it] > 0) sums[it] / counts[it] else 0.0 }
    val loudest = energy.take(known).maxOrNull() ?: 0.0
    return FloatArray(sums.size) {
        when {
            it >= known -> UNKNOWN_BAR
            loudest > 0 -> (energy[it] / loudest).toFloat()
            else -> 0f
        }
    }
}

// Decodes all of [source] with the platform's codecs and sums its loudness by bar, passing the bars so far to
// [onProgress] as each one completes; null when [stop] holds. Throws for a file with no audio or no duration.
// Not private: called from a flow lambda, and lint forbids synthetic accessors.
internal fun decodeWaveform(
    source: MediaDataSource,
    stop: () -> Boolean,
    onProgress: (FloatArray) -> Unit,
): FloatArray? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source)
        val track =
            (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        val format = extractor.getTrackFormat(track)
        val durationUs = format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
        extractor.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            return decodeLoop(extractor, codec, durationUs, stop, onProgress)
        } finally {
            codec.release()
        }
    } finally {
        extractor.release()
    }
}

private fun decodeLoop(
    extractor: MediaExtractor,
    codec: MediaCodec,
    durationUs: Long,
    stop: () -> Boolean,
    onProgress: (FloatArray) -> Unit,
): FloatArray? {
    val sums = DoubleArray(WAVEFORM_BARS)
    val counts = IntArray(WAVEFORM_BARS)
    val info = MediaCodec.BufferInfo()
    var isFloat = false
    var isInputDone = false
    var isOutputDone = false
    var lastBar = 0
    while (!isOutputDone) {
        if (stop()) return null
        if (!isInputDone) isInputDone = feed(extractor, codec)
        val output = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
        if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val pcm = codec.outputFormat
            isFloat =
                pcm.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                pcm.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        } else if (output >= 0) {
            val bar = (info.presentationTimeUs * WAVEFORM_BARS / durationUs).toInt().coerceIn(0, WAVEFORM_BARS - 1)
            if (bar > lastBar) onProgress(waveformLevels(sums, counts, known = bar))
            lastBar = maxOf(lastBar, bar)
            codec.getOutputBuffer(output)?.let { buffer ->
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val (sum, count) = sumSquares(buffer.slice().order(ByteOrder.nativeOrder()), isFloat)
                sums[bar] += sum
                counts[bar] += count
            }
            codec.releaseOutputBuffer(output, false)
            isOutputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        }
    }
    return waveformLevels(sums, counts)
}

// Queues the next sample of [extractor] into [codec]; true once the end of the stream is queued.
private fun feed(
    extractor: MediaExtractor,
    codec: MediaCodec,
): Boolean {
    val input = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
    if (input < 0) return false
    val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
    val isEnd = size < 0
    val flags = if (isEnd) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
    codec.queueInputBuffer(input, 0, size.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0L), flags)
    extractor.advance()
    return isEnd
}

// The sum of the squares of every SAMPLE_STEP-th sample of [pcm] (full scale 1), and how many it summed.
private fun sumSquares(
    pcm: ByteBuffer,
    isFloat: Boolean,
): Pair<Double, Int> {
    var sum = 0.0
    var count = 0
    if (isFloat) {
        val samples = pcm.asFloatBuffer()
        for (i in 0 until samples.remaining() step SAMPLE_STEP) {
            sum += samples[i] * samples[i].toDouble()
            count++
        }
    } else {
        val samples = pcm.asShortBuffer()
        for (i in 0 until samples.remaining() step SAMPLE_STEP) {
            val sample = samples[i] / Short.MAX_VALUE.toDouble()
            sum += sample * sample
            count++
        }
    }
    return sum to count
}
