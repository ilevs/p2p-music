package io.github.ilevs.peerlude.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The shape the MDX-Net model (UVR_MDXNET_KARA_2) was trained on: 44.1 kHz stereo, a 4096-point STFT.
private const val N_FFT = 4096
private const val HOP = 1024

/** Frequency bins the model sees, of the STFT's N_FFT / 2 + 1. */
internal const val DIM_F = 2048

/** STFT frames in one model call. */
internal const val DIM_T = 256

/** Samples per channel in one model call. */
internal const val CHUNK = HOP * (DIM_T - 1)

/** Samples at each end of a chunk the model gets as context only, its output there is dropped. */
internal const val TRIM = N_FFT / 2

/** Samples per channel each model call adds to the instrumental. */
internal const val GEN = CHUNK - 2 * TRIM

/** Floats in the model's input and output: [1, 4, DIM_F, DIM_T], channels left re, left im, right re, right im. */
internal const val SPECTRUM_SIZE = 4 * DIM_F * DIM_T

private val window = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2 * PI * it / N_FFT)).toFloat() }

// The sum of squared windows the overlap-add divides by, the same for every chunk.
private val windowSum =
    FloatArray(CHUNK + N_FFT).also { sum ->
        for (t in 0 until DIM_T) for (n in 0 until N_FFT) sum[t * HOP + n] += window[n] * window[n]
    }

/**
 * The instrumental of one stereo chunk ([CHUNK] samples per channel): STFT, [model] (a spectrum of [SPECTRUM_SIZE]
 * floats in, the instrumental's spectrum out), inverse STFT. Only the middle [GEN] samples after [TRIM] are good.
 */
internal fun instrumental(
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
