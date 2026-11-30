package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Activity
import io.github.ilevs.peerlude.catalog.Language
import io.github.ilevs.peerlude.catalog.Mood
import io.github.ilevs.peerlude.catalog.Taste
import io.github.ilevs.peerlude.catalog.VibeController
import io.github.ilevs.peerlude.catalog.VibeSettings
import io.github.ilevs.peerlude.catalog.VibeState
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.ui.theme.LogoTeal
import io.github.ilevs.peerlude.ui.theme.LogoViolet
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val PLAY_SIZE = 168.dp
private val ICON_SIZE = 72.dp
private val GLOW_SIZE = 280.dp

private const val MS_PER_SECOND = 1_000f
private const val PLAYING_FRAME_STEP = 2
private const val IDLE_FRAME_STEP = 3
private const val TAU = 2 * PI.toFloat()
private const val RING_POINTS = 96

// The disc's growth on a beat, and its edge: two waves of 3 and 5 lobes running opposite ways, deeper on a beat.
private const val DISC_PULSE = 0.12f
private const val WOBBLE = 0.03f
private const val WOBBLE_PULSE = 0.08f
private const val WAVE_A = 0.6f
private const val WAVE_A_LOBES = 3
private const val WAVE_B = 0.4f
private const val WAVE_B_LOBES = 5
private const val WAVE_B_SPEED = 1.7f

// The lights round it, in the disc's radii: circling both ways and swaying.
private val LogoColors = listOf(LogoViolet, LogoTeal)
private const val LIGHTS = 5
private const val ORBIT_SPEED = 0.18f
private const val ORBIT_RATIO = 1.4f
private const val ORBIT_SWAY = 0.05f
private const val SWAY_SPEED = 0.7f
private const val LIGHT_SIZE = 0.8f
private const val LIGHT_PULSE = 0.4f
private const val LIGHT_SWAY = 0.15f
private const val LIGHT_SWAY_SPEED = 1.3f
private const val LIGHT_ALPHA = 0.5f
private const val LIGHT_MIDDLE = 0.35f

// The peers of the logo's graph round the disc, in its radii: they drift on their places and swell on a beat.
private const val PEERS = 7
private const val PEER_SPEED = 0.35f
private const val PEER_DRIFT = 0.25f
private const val PEER_ORBIT = 1.45f
private const val PEER_ORBIT_SWAY = 0.15f
private const val PEER_PHASE = 1.7f
private const val PEER_ALPHA = 0.55f
private const val PEER_WHITE = 0.3f
private const val PEER_PULSE = 0.6f
private const val LINK_ALPHA = 0.5f
private val PEER_SIZE = 3.dp
private val LINK_WIDTH = 1.2.dp

// A thin lit edge, turning slowly.
private val RIM_WIDTH = 2.5.dp
private const val RIM_ALPHA = 0.9f
private const val SPIN_DEGREES_PER_S = 12f

// The idle breath: a slow swell even with no sound, so the button never looks dead.
private const val BREATH = 0.25f
private const val BREATH_PERIOD_S = 4f

private val ActivityLabels =
    mapOf(
        Activity.WakingUp to R.string.vibe_waking_up,
        Activity.OnTheRoad to R.string.vibe_on_the_road,
        Activity.Working to R.string.vibe_working,
        Activity.Workout to R.string.vibe_workout,
        Activity.FallingAsleep to R.string.vibe_falling_asleep,
    )
private val TasteLabels =
    mapOf(
        Taste.Favorite to R.string.vibe_favorite,
        Taste.Unfamiliar to R.string.vibe_unfamiliar,
        Taste.Popular to R.string.vibe_popular,
    )
private val MoodLabels =
    mapOf(
        Mood.Energetic to R.string.vibe_energetic,
        Mood.Cheerful to R.string.vibe_cheerful,
        Mood.Calm to R.string.vibe_calm,
        Mood.Sad to R.string.vibe_sad,
    )
private val ActivityIcons =
    mapOf(
        Activity.WakingUp to R.string.vibe_icon_waking_up,
        Activity.OnTheRoad to R.string.vibe_icon_on_the_road,
        Activity.Working to R.string.vibe_icon_working,
        Activity.Workout to R.string.vibe_icon_workout,
        Activity.FallingAsleep to R.string.vibe_icon_falling_asleep,
    )
private val TasteIcons =
    mapOf(
        Taste.Favorite to R.string.vibe_icon_favorite,
        Taste.Unfamiliar to R.string.vibe_icon_unfamiliar,
        Taste.Popular to R.string.vibe_icon_popular,
    )
private val LanguageIcons =
    mapOf(
        Language.Mine to R.string.vibe_icon_my_language,
        Language.Other to R.string.vibe_icon_other_languages,
        Language.NoWords to R.string.vibe_icon_no_words,
    )

// Each mood's own warm-to-cold gradient, from energetic orange to sad violet.
private val MoodColors =
    mapOf(
        Mood.Energetic to listOf(Color(color = 0xFFFF9A3C), Color(color = 0xFFE5403A)),
        Mood.Cheerful to listOf(Color(color = 0xFFF5E663), Color(color = 0xFF5BD35B)),
        Mood.Calm to listOf(Color(color = 0xFF2FE0C8), Color(color = 0xFF2A8BE0)),
        Mood.Sad to listOf(Color(color = 0xFF3A7BFF), Color(color = 0xFF6A3DF5)),
    )
private val EMOJI_SIZE = 18.sp
private val DOT_SIZE = 18.dp

private val LanguageLabels =
    mapOf(
        Language.Mine to R.string.vibe_my_language,
        Language.Other to R.string.vibe_other_languages,
        Language.NoWords to R.string.vibe_no_words,
    )

/** "Мой вайб": one button starts an endless stream of tracks; the chips below tune it. */
@Composable
fun VibeScreen(
    vibe: VibeController,
    stream: StreamController,
    modifier: Modifier = Modifier,
) {
    val state by vibe.state.collectAsState()
    val settings = state.settings
    val set = vibe::set
    // Back on the tab after the stream stopped: its next track's opening comes in before the tap.
    LaunchedEffect(Unit) { vibe.prepare() }
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.tab_vibe), style = MaterialTheme.typography.headlineSmall)
        PlayButton(state.isOn, stream, onPlay = vibe::play)
        Text(status(state), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
        if (state.isOn) TextButton(onClick = { vibe.stop() }) { Text(stringResource(R.string.vibe_stop)) }
        Options(R.string.vibe_activity, ActivityLabels, settings.activity, { set(settings.copy(activity = it)) }) {
            Emoji(ActivityIcons.getValue(it))
        }
        Options(R.string.vibe_taste, TasteLabels, settings.taste, { set(settings.copy(taste = it)) }) {
            Emoji(TasteIcons.getValue(it))
        }
        Options(R.string.vibe_mood, MoodLabels, settings.mood, { set(settings.copy(mood = it)) }) {
            MoodDot(MoodColors.getValue(it))
        }
        Options(R.string.vibe_language, LanguageLabels, settings.language, { set(settings.copy(language = it)) }) {
            Emoji(LanguageIcons.getValue(it))
        }
        TextButton(onClick = { set(VibeSettings()) }, enabled = settings != VibeSettings()) {
            Text(stringResource(R.string.clear))
        }
    }
}

@Composable
private fun status(state: VibeState): String =
    when {
        state.isLoading -> stringResource(R.string.vibe_loading)
        state.isOn && state.track != null -> "${state.track.artist} — ${state.track.title}"
        else -> state.message ?: stringResource(R.string.vibe_hint)
    }

/**
 * The play button inside a ring of light in the logo's colours. The ring breathes slowly while nothing plays and
 * swells and wobbles with the loudness of what plays, read from [stream]'s sound itself.
 */
@Composable
private fun PlayButton(
    isOn: Boolean,
    stream: StreamController,
    onPlay: () -> Unit,
) {
    var seconds by remember { mutableFloatStateOf(0f) }
    var pulse by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(stream) {
        val beat = Beat()
        val start = withFrameMillis { it }
        var frame = 0
        while (true) {
            withFrameMillis { ms ->
                val isPlaying = stream.player.isPlaying
                val level = beat.next(if (isPlaying) stream.meter.level(AUDIO_LEAD_MS) else 0f)
                // Redrawn every 2nd frame with music, every 3rd at rest: the aura is soft, the battery is not.
                if (frame++ % (if (isPlaying) PLAYING_FRAME_STEP else IDLE_FRAME_STEP) == 0) {
                    seconds = (ms - start) / MS_PER_SECOND
                    pulse = level
                }
            }
        }
    }
    val path = remember { Path() }
    val background = MaterialTheme.colorScheme.background
    val playback by playbackState(stream)
    val cover by coverColors(playback.coverUrl.takeIf { playback.hasTrack })
    // The playing track's cover colours; the logo's while nothing is on or the cover is still loading.
    val colors = cover.takeIf { it.size > 1 } ?: LogoColors
    // Under the title and the chips: the aura reaches past its box.
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.zIndex(-1f).size(GLOW_SIZE).drawBehind {
                val breath = BREATH * (1 + sin(seconds * TAU / BREATH_PERIOD_S)) / 2
                drawAura(path, (pulse + breath).coerceAtMost(1f), seconds, colors, background)
            },
    ) {
        // No words on it (ilia, 2026-11-30): play starts the vibe or the paused track, pause pauses it.
        val isPlaying = isOn && playback.isPlaying
        val onClick = {
            when {
                !isOn -> onPlay()
                isPlaying -> stream.player.pause()
                else -> stream.player.play()
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(PLAY_SIZE).clip(CircleShape).clickable(onClick = onClick),
        ) {
            if (isPlaying) {
                Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause), Modifier.size(ICON_SIZE))
            } else {
                Icon(Icons.Filled.PlayArrow, stringResource(R.string.vibe_play), Modifier.size(ICON_SIZE))
            }
        }
    }
}

/**
 * The aura round the button: soft lights in [colors] by turns circling it, [swell] (0 to 1) big and bright at
 * [seconds], under a dark disc in [background] with a waving edge.
 */
private fun DrawScope.drawAura(
    path: Path,
    swell: Float,
    seconds: Float,
    colors: List<Color>,
    background: Color,
) {
    val radius = PLAY_SIZE.toPx() / 2 * (1 + DISC_PULSE * swell)
    repeat(LIGHTS) { i ->
        val turn = if (i % 2 == 0) -ORBIT_SPEED else ORBIT_SPEED * ORBIT_RATIO
        val angle = i * TAU / LIGHTS + seconds * turn
        val orbit = radius * (1 + ORBIT_SWAY * sin(seconds * SWAY_SPEED + i))
        val at = Offset(center.x + orbit * cos(angle), center.y + orbit * sin(angle))
        val sway = 1 + LIGHT_SWAY * sin(seconds * LIGHT_SWAY_SPEED + i * 2)
        val size = radius * (LIGHT_SIZE + LIGHT_PULSE * swell) * sway
        val color = colors[i % colors.size]
        val alpha = LIGHT_ALPHA + (1 - LIGHT_ALPHA) * swell
        val light = listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * LIGHT_MIDDLE), Color.Transparent)
        drawCircle(Brush.radialGradient(light, at, size), size, at)
    }
    drawPeers(radius, swell, seconds, colors)
    ringPath(path, center, radius, WOBBLE + WOBBLE_PULSE * swell, seconds)
    drawPath(path, background)
    rotate(seconds * SPIN_DEGREES_PER_S) {
        drawPath(path, Brush.sweepGradient(colors + colors.first(), center), RIM_ALPHA, Stroke(RIM_WIDTH.toPx()))
    }
}

/**
 * The logo's graph in the aura: peers drifting round the disc of [radius], each linked to the next and to the disc,
 * growing and brightening with [swell].
 */
private fun DrawScope.drawPeers(
    radius: Float,
    swell: Float,
    seconds: Float,
    colors: List<Color>,
) {
    val peers =
        List(PEERS) { i ->
            val turn = if (i % 2 == 0) PEER_SPEED else -PEER_SPEED * ORBIT_RATIO
            val angle = i * TAU / PEERS + PEER_DRIFT * sin(seconds * turn + i)
            val orbit = radius * (PEER_ORBIT + PEER_ORBIT_SWAY * sin(seconds * SWAY_SPEED + i * PEER_PHASE))
            Offset(center.x + orbit * cos(angle), center.y + orbit * sin(angle))
        }
    val alpha = PEER_ALPHA + (1 - PEER_ALPHA) * swell
    val width = LINK_WIDTH.toPx()
    peers.forEachIndexed { i, peer ->
        val color = lerp(colors[i % colors.size], Color.White, PEER_WHITE).copy(alpha = alpha)
        val toDisc = center + (peer - center) * (radius / (peer - center).getDistance())
        drawLine(color.copy(alpha = alpha * LINK_ALPHA), peer, peers[(i + 1) % PEERS], width)
        drawLine(color.copy(alpha = alpha * LINK_ALPHA), peer, toDisc, width)
        drawCircle(color, PEER_SIZE.toPx() * (1 + PEER_PULSE * swell), peer)
    }
}

/** A closed ring of [radius] round [centre] into [path], its edge waving by [wobble] of the radius as [seconds] go. */
private fun ringPath(
    path: Path,
    centre: Offset,
    radius: Float,
    wobble: Float,
    seconds: Float,
) {
    path.reset()
    repeat(RING_POINTS) { i ->
        val angle = i * TAU / RING_POINTS
        val wave =
            WAVE_A * sin(WAVE_A_LOBES * angle + seconds) +
                WAVE_B * sin(WAVE_B_LOBES * angle - seconds * WAVE_B_SPEED)
        val r = radius * (1 + wobble * wave)
        val x = centre.x + r * cos(angle)
        val y = centre.y + r * sin(angle)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
}

/** A chip's colour icon: an emoji. */
@Composable
private fun Emoji(
    @StringRes emoji: Int,
) {
    Text(stringResource(emoji), fontSize = EMOJI_SIZE)
}

/** A mood's colour icon: a dot in its gradient. */
@Composable
private fun MoodDot(colors: List<Color>) {
    Box(Modifier.size(DOT_SIZE).clip(CircleShape).background(Brush.linearGradient(colors)))
}

/** One setting's chips, each with its colour [icon]; a tap on the picked chip unpicks it, which is "any". */
@Composable
private fun <T> Options(
    @StringRes title: Int,
    labels: Map<T, Int>,
    picked: T?,
    onPick: (T?) -> Unit,
    icon: @Composable (T) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            labels.forEach { (option, label) ->
                FilterChip(
                    selected = option == picked,
                    onClick = { onPick(option.takeIf { it != picked }) },
                    label = { Text(stringResource(label)) },
                    leadingIcon = { icon(option) },
                )
            }
        }
    }
}
