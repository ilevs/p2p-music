package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.scale
import io.github.ilevs.peerlude.playback.LoudnessMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SAMPLE_SIDE = 24
private const val CLUSTERS = 4
private const val RGB = 3
private const val ROUNDS = 8
private const val GLOWS = 3
private const val CHANNEL = 0xFF
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val OPAQUE = 0xFF000000.toInt()

// The sink plays this long after it processes, roughly its AudioTrack buffer.
// shortcut: a fixed guess, read the sink's real latency if the pulse looks early or late on some phones.
internal const val AUDIO_LEAD_MS = 250L

// The envelope: a beat rises at once and falls over a few frames; the average follows the song's loudness.
private const val ATTACK = 0.6f
private const val RELEASE = 0.12f
private const val AVERAGE = 0.02f
private const val QUIET = 0.02f

private const val BASE_RADIUS = 0.62f
private const val PULSE_RADIUS = 0.18f
private const val BASE_ALPHA = 0.45f
private const val PULSE_ALPHA = 0.4f

// Where the glows sit around the cover, as fractions of the box: upper left, right, below.
private val GlowCenters = listOf(Offset(0.25f, 0.3f), Offset(0.78f, 0.4f), Offset(0.45f, 0.8f))

/**
 * The [count] main colours of [pixels] (ARGB), most covered first: k-means, each pixel going to its nearest
 * centre in RGB.
 */
internal fun dominantColors(
    pixels: IntArray,
    count: Int = CLUSTERS,
): List<Int> {
    if (pixels.isEmpty()) return emptyList()
    val rgb = pixels.map { intArrayOf(it shr RED_SHIFT and CHANNEL, it shr GREEN_SHIFT and CHANNEL, it and CHANNEL) }
    // Each next centre starts at the pixel farthest from those so far, so a small bright patch gets its own.
    var centres = listOf(rgb[0].map(Int::toDouble).toDoubleArray())
    while (centres.size < count) {
        val far = rgb.maxBy { p -> centres.minOf { distance(p, it) } }
        centres = centres + far.map(Int::toDouble).toDoubleArray()
    }
    var nearest = IntArray(rgb.size)
    repeat(ROUNDS) {
        nearest = IntArray(rgb.size) { p -> centres.indices.minBy { distance(rgb[p], centres[it]) } }
        centres =
            centres.indices.map { c ->
                val members = rgb.indices.filter { nearest[it] == c }
                if (members.isEmpty()) centres[c] else DoubleArray(RGB) { ch -> members.map { rgb[it][ch] }.average() }
            }
    }
    return centres.indices
        .sortedByDescending { c -> nearest.count { it == c } }
        .map { c ->
            centres[c].let {
                OPAQUE or (it[0].toInt() shl RED_SHIFT) or (it[1].toInt() shl GREEN_SHIFT) or
                    it[2].toInt()
            }
        }
}

private fun distance(
    pixel: IntArray,
    centre: DoubleArray,
): Double = pixel.indices.sumOf { (pixel[it] - centre[it]).let { d -> d * d } }

/** The music's pulse, fed one loudness (0 to 1) a frame: how far (0 to 1) the sound now swells over the song's own. */
internal class Beat {
    private var average = 0f
    private var pulse = 0f

    fun next(level: Float): Float {
        average += (level - average) * AVERAGE
        // A beat is the sound over the song's own loudness, so quiet and loud songs both pulse.
        val beat = ((level - average) / (average + QUIET)).coerceIn(0f, 1f)
        pulse += (beat - pulse) * if (beat > pulse) ATTACK else RELEASE
        return pulse
    }
}

/** The main colours of the cover at [url], most covered first; none until it loads. */
@Composable
internal fun coverColors(url: String?): State<List<Color>> {
    val image by coverImage(url)
    return produceState(emptyList(), image) {
        val bitmap = image?.asAndroidBitmap() ?: return@produceState
        value =
            withContext(Dispatchers.Default) {
                val small = bitmap.scale(SAMPLE_SIDE, SAMPLE_SIDE)
                val pixels = IntArray(SAMPLE_SIDE * SAMPLE_SIDE)
                small.getPixels(pixels, 0, SAMPLE_SIDE, 0, 0, SAMPLE_SIDE, SAMPLE_SIDE)
                dominantColors(pixels).take(GLOWS).map(::Color)
            }
    }
}

/**
 * [content] (the cover) over a glow in the main colours of the cover at [url], which swells with the loudness of
 * what plays. The glow is redrawn every frame only while [isPlaying].
 */
@Composable
internal fun AmbientGlow(
    url: String?,
    meter: LoudnessMeter,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors by coverColors(url)
    var pulse by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        val beat = Beat()
        while (isPlaying) {
            withFrameMillis { pulse = beat.next(meter.level(AUDIO_LEAD_MS)) }
        }
        pulse = 0f
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier.drawBehind {
                colors.forEachIndexed { i, color ->
                    val centre = Offset(GlowCenters[i].x * size.width, GlowCenters[i].y * size.height)
                    val radius = size.minDimension * (BASE_RADIUS + PULSE_RADIUS * pulse)
                    val glow = color.copy(alpha = BASE_ALPHA + PULSE_ALPHA * pulse)
                    drawCircle(Brush.radialGradient(listOf(glow, Color.Transparent), centre, radius), radius, centre)
                }
            },
        content = content,
    )
}
