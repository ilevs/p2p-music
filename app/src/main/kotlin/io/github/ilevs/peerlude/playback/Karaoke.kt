package io.github.ilevs.peerlude.playback

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.logging.Logger

// UVR_MDXNET_KARA_2 from Ultimate Vocal Remover (MIT), as ONNX in sherpa-onnx's model release; checked by its hash.
private const val MODEL_URL =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/UVR_MDXNET_KARA_2.onnx"
private const val MODEL_SHA256 = "c05b3b7a3ab73362c85511dd0386ad173f28570e23ce1d8d3f87391396a85c08"
private const val MODEL_BYTES = 52_787_030L
private const val PERCENT = 100
private const val COPY_BUFFER = 64 * 1024

// The model was trained at 44.1 kHz. shortcut: 48 kHz runs through it as is, its bins land 9 % higher; resample
// if the karaoke of 48 kHz releases sounds worse.
private val SAMPLE_RATES = setOf(44_100, 48_000)
private val SHAPE = longArrayOf(1, 4, DIM_F.toLong(), DIM_T.toLong())

// Shows in logcat under the tag "peerlude"; the emulator check reads the karaoke metrics from it.
private val log = Logger.getLogger("peerlude")

sealed interface KaraokeState {
    data object Off : KaraokeState

    data class Downloading(
        val percent: Int,
    ) : KaraokeState

    /** On, the model separates the first chunk. */
    data object Preparing : KaraokeState

    data object On : KaraokeState

    data class Failed(
        val reason: String,
    ) : KaraokeState
}

/**
 * Karaoke: the vocals of what the player plays removed on the device by an MDX-Net model, downloaded once on the first
 * use. [voice] keeps that much of the vocals (0 to 1). [restart] makes the player flush its audio (a seek to where it
 * is), the moment a [KaraokeProcessor] picks the change up.
 */
class Karaoke(
    private val dir: File,
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val restart: () -> Unit,
) {
    private val mutableState = MutableStateFlow<KaraokeState>(KaraokeState.Off)
    val state: StateFlow<KaraokeState> = mutableState.asStateFlow()

    /** ONNX Runtime ships for the 64-bit ABIs only; 32-bit head units would not keep up anyway. */
    val isSupported: Boolean = Process.is64Bit()

    @Volatile
    var voice = 0f

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var isOn = false

    @Volatile
    private var switchedAt = 0L

    /** The processor to put into the player's audio path. */
    val processor = KaraokeProcessor(::split)

    fun setOn(on: Boolean) {
        if (on == isOn) return
        isOn = on
        if (!on) {
            mutableState.value = KaraokeState.Off
            restart()
            return
        }
        scope.launch {
            val failure =
                withContext(io) {
                    try {
                        load()
                        null
                    } catch (e: IOException) {
                        e
                    } catch (e: OrtException) {
                        e
                    }
                }
            when {
                !isOn -> {
                    return@launch
                }

                failure != null -> {
                    log.warning { "karaoke model: $failure" }
                    isOn = false
                    mutableState.value = KaraokeState.Failed(failure.message ?: failure.toString())
                }

                else -> {
                    mutableState.value = KaraokeState.Preparing
                    switchedAt = SystemClock.elapsedRealtime()
                    restart()
                }
            }
        }
    }

    // Downloads the model if it is not there yet, and opens it. Blocking.
    private fun load() {
        if (session != null) return
        val file = File(dir, "UVR_MDXNET_KARA_2.onnx")
        if (!file.exists()) download(file)
        val started = SystemClock.elapsedRealtime()
        session = OrtEnvironment.getEnvironment().createSession(file.path, OrtSession.SessionOptions())
        log.info { "karaoke model: loaded in ${SystemClock.elapsedRealtime() - started} ms" }
    }

    private fun download(file: File) {
        val started = SystemClock.elapsedRealtime()
        mutableState.value = KaraokeState.Downloading(0)
        dir.mkdirs()
        val part = File(dir, "${file.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { response ->
            val body = response.body?.takeIf { response.isSuccessful }
            ensure(body != null) { "модель не скачалась: HTTP ${response.code}" }
            part.outputStream().use { out -> body?.byteStream()?.use { copy(it, out, digest) } }
        }
        ensure(isOn) { "караоке выключено" }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != MODEL_SHA256) part.delete()
        ensure(hash == MODEL_SHA256) { "модель скачалась с ошибкой, попробуйте ещё раз" }
        ensure(part.renameTo(file)) { "модель не сохранилась" }
        log.info { "karaoke model: downloaded in ${SystemClock.elapsedRealtime() - started} ms" }
    }

    // Copies until the end or until karaoke is switched off, with the progress in [state].
    private fun copy(
        input: InputStream,
        out: OutputStream,
        digest: MessageDigest,
    ) {
        val buffer = ByteArray(COPY_BUFFER)
        var total = 0L
        while (isOn) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            total += n
            mutableState.value = KaraokeState.Downloading((total * PERCENT / MODEL_BYTES).toInt())
        }
    }

    private fun ensure(
        condition: Boolean,
        message: () -> String,
    ) {
        if (!condition) throw IOException(message())
    }

    // Called by the processor at each flush, on the playback thread.
    private fun split(sampleRate: Int): Split? {
        val session = session
        return when {
            !isOn || session == null -> {
                null
            }

            sampleRate !in SAMPLE_RATES -> {
                mutableState.value = KaraokeState.Failed("караоке не работает с частотой $sampleRate Гц")
                null
            }

            else -> {
                if (state.value == KaraokeState.On) mutableState.value = KaraokeState.Preparing
                Split(sampleRate, { run(session, it) }, { voice }, Events())
            }
        }
    }

    private fun run(
        session: OrtSession,
        spectrum: FloatArray,
    ): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(spectrum), SHAPE).use { input ->
                session.run(mapOf(session.inputNames.first() to input)).use { result ->
                    val out = FloatArray(SPECTRUM_SIZE)
                    (result[0] as OnnxTensor).floatBuffer.get(out)
                    return out
                }
            }
        } catch (e: OrtException) {
            throw IllegalStateException(e)
        }
    }

    private inner class Events : SplitEvents {
        private val flushedAt = SystemClock.elapsedRealtime()

        override fun onChunk(
            computeMs: Long,
            audioMs: Long,
        ) {
            log.info {
                "karaoke chunk: $computeMs ms for $audioMs ms, rtf ${"%.3f".format(
                    computeMs.toFloat() / audioMs,
                )}"
            }
        }

        override fun onFirstSound() {
            // The switch counts once, from the model ready to the sound; a later seek counts from itself.
            val switched = switchedAt
            switchedAt = 0
            val (since, after) = if (switched > 0) switched to "switch" else flushedAt to "seek"
            log.info { "karaoke: sound ${SystemClock.elapsedRealtime() - since} ms after the $after" }
            if (isOn) mutableState.value = KaraokeState.On
        }

        override fun onModelFailed(error: Exception) {
            log.warning { "karaoke model failed: $error" }
            mutableState.value = KaraokeState.Failed(error.message ?: error.toString())
        }
    }
}
