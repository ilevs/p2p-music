package io.github.ilevs.peerlude.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// The shape the MDX-Net model (UVR_MDXNET_KARA_2) was trained on: 44.1 kHz stereo, a 4096-point STFT.
private const val N_FFT = 4096
private const val HOP = 1024

/** Frequency bins the model sees, of the STFT's N_FFT / 2 + 1. */
internal const val DIM_F = 2048

/** STFT frames in one model call. */
internal const val DIM_T = 256

/** Samples per channel in one model call. */
private const val CHUNK = HOP * (DIM_T - 1)

/** Samples at each end of a chunk the model gets as context only, its output there is dropped. */
private const val TRIM = N_FFT / 2

/** Floats in the model's input and output: [1, 4, DIM_F, DIM_T], channels left re, left im, right re, right im. */
internal const val SPECTRUM_SIZE = 4 * DIM_F * DIM_T

private val window = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2 * PI * it / N_FFT)).toFloat() }

// The sum of squared windows the overlap-add divides by, the same for every chunk.
private val windowSum =
    FloatArray(CHUNK + N_FFT).also { sum ->
        for (t in 0 until DIM_T) for (n in 0 until N_FFT) sum[t * HOP + n] += window[n] * window[n]
    }

/** MDX-Net: [model] maps a spectrum of [SPECTRUM_SIZE] floats to the instrumental's. */
fun mdxSeparator(model: (FloatArray) -> FloatArray) = Separator(CHUNK, TRIM) { l, r -> instrumental(l, r, model) }

// The instrumental of one stereo chunk: STFT, the model, inverse STFT.
private fun instrumental(
    left: FloatArray,
    right: FloatArray,
    model: (FloatArray) -> FloatArray,
): Pair<FloatArray, FloatArray> {
    val spectrum = FloatArray(SPECTRUM_SIZE)
    stft(left, spectrum, 0)
    stft(right, spectrum, 2)
    val out = model(spectrum)
    return istft(out, 0) to istft(out, 2)
}

private val Int.plane get() = this * DIM_F * DIM_T

// Centered STFT with reflected ends, as torch.stft(center=True) that the model was trained with.
private fun stft(
    samples: FloatArray,
    into: FloatArray,
    channel: Int,
) {
    val re = FloatArray(N_FFT)
    val im = FloatArray(N_FFT)
    for (t in 0 until DIM_T) {
        for (n in 0 until N_FFT) {
            var i = t * HOP + n - N_FFT / 2
            if (i < 0) i = -i
            if (i >= CHUNK) i = 2 * (CHUNK - 1) - i
            re[n] = samples[i] * window[n]
            im[n] = 0f
        }
        fft(re, im, inverse = false)
        for (f in 0 until DIM_F) {
            into[channel.plane + f * DIM_T + t] = re[f]
            into[(channel + 1).plane + f * DIM_T + t] = im[f]
        }
    }
}

// The bins above DIM_F stay zero, as the model does not see them.
private fun istft(
    spectrum: FloatArray,
    channel: Int,
): FloatArray {
    val sum = FloatArray(CHUNK + N_FFT)
    val re = FloatArray(N_FFT)
    val im = FloatArray(N_FFT)
    for (t in 0 until DIM_T) {
        re.fill(0f)
        im.fill(0f)
        for (f in 0 until DIM_F) {
            re[f] = spectrum[channel.plane + f * DIM_T + t]
            im[f] = spectrum[(channel + 1).plane + f * DIM_T + t]
            if (f > 0) {
                re[N_FFT - f] = re[f]
                im[N_FFT - f] = -im[f]
            }
        }
        fft(re, im, inverse = true)
        for (n in 0 until N_FFT) sum[t * HOP + n] += re[n] / N_FFT * window[n]
    }
    return FloatArray(CHUNK) { sum[it + N_FFT / 2] / windowSum[it + N_FFT / 2] }
}

// Spleeter 2stems: magnitudes of a plain (not centered) STFT, 512 frames by 1024 bins (up to 11 kHz).
private const val SPLEETER_T = 512
private const val SPLEETER_F = 1024

/** Floats in Spleeter's input and in each of its outputs: [2, 1, 512, 1024], channel, split, frame, bin. */
internal const val SPLEETER_SIZE = 2 * SPLEETER_T * SPLEETER_F
private const val SPLEETER_CHUNK = HOP * (SPLEETER_T - 1) + N_FFT
private const val EPSILON = 1e-10f

private val spleeterWindowSum =
    FloatArray(SPLEETER_CHUNK).also { sum ->
        for (t in 0 until SPLEETER_T) for (n in 0 until N_FFT) sum[t * HOP + n] += window[n] * window[n]
    }

/**
 * Spleeter: [vocals] and [accompaniment] map the mix's magnitudes ([SPLEETER_SIZE] floats) to their own. The vocals
 * get a ratio mask of the two, and the instrumental is the mix minus them, so it keeps the bins over 11 kHz.
 */
fun spleeterSeparator(
    vocals: (FloatArray) -> FloatArray,
    accompaniment: (FloatArray) -> FloatArray,
) = Separator(SPLEETER_CHUNK, N_FFT) { left, right ->
    val channels = listOf(left, right)
    val re = Array(2) { FloatArray(SPLEETER_T * N_FFT) }
    val im = Array(2) { FloatArray(SPLEETER_T * N_FFT) }
    val magnitudes = FloatArray(SPLEETER_SIZE)
    val frameRe = FloatArray(N_FFT)
    val frameIm = FloatArray(N_FFT)
    for (c in 0..1) {
        for (t in 0 until SPLEETER_T) {
            for (n in 0 until N_FFT) {
                frameRe[n] = channels[c][t * HOP + n] * window[n]
                frameIm[n] = 0f
            }
            fft(frameRe, frameIm, inverse = false)
            frameRe.copyInto(re[c], t * N_FFT)
            frameIm.copyInto(im[c], t * N_FFT)
            for (f in 0 until SPLEETER_F) {
                magnitudes[(c * SPLEETER_T + t) * SPLEETER_F + f] = hypot(frameRe[f], frameIm[f])
            }
        }
    }
    val v = vocals(magnitudes)
    val a = accompaniment(magnitudes)
    val mask = FloatArray(SPLEETER_SIZE) { (v[it] * v[it] + EPSILON / 2) / (v[it] * v[it] + a[it] * a[it] + EPSILON) }
    val out = channels.indices.map { c -> spleeterInstrumental(channels[c], re[c], im[c], c, mask) }
    out[0] to out[1]
}

// The mix minus the masked vocals, by the inverse STFT of one channel's spectrum [re], [im] (frame by frame).
private fun spleeterInstrumental(
    mix: FloatArray,
    re: FloatArray,
    im: FloatArray,
    channel: Int,
    vocalMask: FloatArray,
): FloatArray {
    val sum = FloatArray(SPLEETER_CHUNK)
    val frameRe = FloatArray(N_FFT)
    val frameIm = FloatArray(N_FFT)
    for (t in 0 until SPLEETER_T) {
        frameRe.fill(0f)
        frameIm.fill(0f)
        for (f in 0 until SPLEETER_F) {
            val mask = vocalMask[(channel * SPLEETER_T + t) * SPLEETER_F + f]
            frameRe[f] = re[t * N_FFT + f] * mask
            frameIm[f] = im[t * N_FFT + f] * mask
            if (f > 0) {
                frameRe[N_FFT - f] = frameRe[f]
                frameIm[N_FFT - f] = -frameIm[f]
            }
        }
        fft(frameRe, frameIm, inverse = true)
        for (n in 0 until N_FFT) sum[t * HOP + n] += frameRe[n] / N_FFT * window[n]
    }
    return FloatArray(SPLEETER_CHUNK) { mix[it] - sum[it] / maxOf(spleeterWindowSum[it], EPSILON) }
}

private val bitReversed =
    IntArray(N_FFT) { i ->
        var r = 0
        var x = i
        repeat(Integer.numberOfTrailingZeros(N_FFT)) {
            r = (r shl 1) or (x and 1)
            x = x shr 1
        }
        r
    }
private val cosines = FloatArray(N_FFT / 2) { cos(2 * PI * it / N_FFT).toFloat() }
private val sines = FloatArray(N_FFT / 2) { sin(2 * PI * it / N_FFT).toFloat() }

// In-place radix-2 FFT of N_FFT points; the inverse is unscaled.
private fun fft(
    re: FloatArray,
    im: FloatArray,
    inverse: Boolean,
) {
    for (i in 0 until N_FFT) {
        val j = bitReversed[i]
        if (j > i) {
            re[i] = re[j].also { re[j] = re[i] }
            im[i] = im[j].also { im[j] = im[i] }
        }
    }
    val sign = if (inverse) 1f else -1f
    var size = 2
    while (size <= N_FFT) {
        val half = size / 2
        val step = N_FFT / size
        for (start in 0 until N_FFT step size) {
            for (k in 0 until half) {
                val wr = cosines[k * step]
                val wi = sign * sines[k * step]
                val a = start + k
                val b = a + half
                val xr = re[b] * wr - im[b] * wi
                val xi = re[b] * wi + im[b] * wr
                re[b] = re[a] - xr
                im[b] = im[a] - xi
                re[a] += xr
                im[a] += xi
            }
        }
        size *= 2
    }
}
