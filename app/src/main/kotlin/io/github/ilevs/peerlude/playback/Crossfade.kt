package io.github.ilevs.peerlude.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.logging.Logger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val TICK_MS = 100L
private const val FADE_STEP_MS = 50L
private const val START_WAIT_MS = 2_000L
private const val START_POLL_MS = 10L

// The fader is prepared this long before the fade, so it starts at once from the disk.
private const val PREPARE_AHEAD_MS = 5_000L

// The next track must have this much decoded ahead, or the fade would fade into silence.
private const val NEXT_BUFFERED_MS = 3_000L
private const val MS_PER_SECOND = 1_000L

// A fade that starts late, once the next track has come in, still needs this much of the old track left.
private const val MIN_FADE_MS = 1_500L

// A late fade seeks the fader this far ahead of the old track, and starts it when the track gets there.
private const val SEEK_LEAD_MS = 400L

// How far the old track may run ahead of the fader that takes it over: more would sound as an echo.
private const val MAX_LAG_MS = 500L

private val log = Logger.getLogger("peerlude")

/** The volumes of the incoming and the outgoing track at [t] of a fade, from 0 to 1: equal power, no dip midway. */
internal fun fadeVolumes(t: Float): Pair<Float, Float> = sin(t * PI / 2).toFloat() to cos(t * PI / 2).toFloat()

/**
 * Crossfades the [main] player's automatic track changes over [seconds] (0 is off): [fader] plays on the tail of
 * the track that ends while [main] moves on to the next one, so the queue, the notification and the car stay on
 * [main]. A change that the next track is not loaded for plays as before, without a fade. Logs the silence at
 * every automatic track change ("track gap"), the metric of a seamless join.
 */
class Crossfader(
    private val main: ExoPlayer,
    private val fader: ExoPlayer,
    private val seconds: () -> Int,
    private val scope: CoroutineScope,
) {
    private var fade: Job? = null
    private var prepared: MediaItem? = null

    // The track whose fade was tried or reported as not ready, so neither repeats every tick.
    private var tried: MediaItem? = null
    private var waited: MediaItem? = null

    // When the outgoing track's sound ends, and when the incoming track was switched to; 0 when not waiting.
    private var oldEnd = 0L
    private var changed = 0L
    private var isSwitching = false

    init {
        main.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) = onTransition(reason)

                override fun onIsPlayingChanged(isPlaying: Boolean) = onPlaying(isPlaying)
            },
        )
        scope.launch {
            while (isActive) {
                tick()
                delay(TICK_MS)
            }
        }
    }

    // Not private: called from the listener object, and lint forbids synthetic accessors.
    internal fun onTransition(reason: Int) {
        log.info { "track change to «${main.mediaMetadata.title}», reason $reason" }
        tried = null
        waited = null
        if (isSwitching || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            changed = SystemClock.elapsedRealtime()
            if (main.isPlaying) onPlaying(true)
        } else {
            // The user picked another track: the old one stops at once, as without a fade.
            stopFade()
            changed = 0L
        }
    }

    internal fun onPlaying(isPlaying: Boolean) {
        if (isPlaying && changed > 0) {
            val gap = (SystemClock.elapsedRealtime() - oldEnd).coerceAtLeast(0L)
            log.info { "track gap $gap ms, crossfade ${seconds()} s" }
            changed = 0L
        }
        // A pause in the middle of a fade pauses all of it.
        if (!isPlaying && !isSwitching && main.playbackState == Player.STATE_READY) stopFade()
    }

    private fun tick() {
        if (!main.isPlaying || fade?.isActive == true || main.duration == C.TIME_UNSET) return
        val remaining = main.duration - main.currentPosition
        oldEnd = SystemClock.elapsedRealtime() + remaining
        val fadeMs = seconds() * MS_PER_SECOND
        val current = main.currentMediaItem?.takeIf { fadeMs > 0 && main.hasNextMediaItem() } ?: return
        when {
            remaining > fadeMs + PREPARE_AHEAD_MS || tried == current -> Unit
            prepared != current -> prepare(current, main.duration - fadeMs)
            remaining > fadeMs + TICK_MS -> Unit
            isReady(remaining) -> startFade(current)
            waited != current -> reportWait(current, remaining)
        }
    }

    private fun startFade(current: MediaItem) {
        tried = current
        fade = scope.launch { crossfade() }
    }

    private fun reportWait(
        current: MediaItem,
        remaining: Long,
    ) {
        waited = current
        val next = main.totalBufferedDuration - remaining
        log.info { "crossfade waits: next track buffered $next ms, fader state ${fader.playbackState}" }
    }

    // A fade starts once the next track has come in and the fader can take the old one over, even late.
    private fun isReady(remaining: Long) =
        remaining >= MIN_FADE_MS &&
            main.totalBufferedDuration - remaining >= NEXT_BUFFERED_MS &&
            fader.playbackState == Player.STATE_READY

    private fun prepare(
        item: MediaItem,
        startMs: Long,
    ) {
        prepared = item
        fader.volume = 1f
        fader.setMediaItem(item, startMs.coerceAtLeast(0L))
        fader.playWhenReady = false
        fader.prepare()
    }

    private suspend fun crossfade() {
        // Late: the fader moves past the old track's spot, or it would replay seconds of it.
        val start = maxOf(fader.currentPosition, main.currentPosition + SEEK_LEAD_MS)
        if (start > fader.currentPosition) {
            fader.seekTo(start)
            withTimeoutOrNull(START_WAIT_MS) { while (fader.playbackState != Player.STATE_READY) delay(START_POLL_MS) }
        }
        delay((start - main.currentPosition).coerceAtLeast(0L))
        fader.play()
        // The switch waits for the fader's sound, so the join has no hole; the old track sounds twice for a moment.
        val sounds = withTimeoutOrNull(START_WAIT_MS) { while (fader.currentPosition <= start) delay(START_POLL_MS) }
        if (sounds == null || !main.isPlaying || main.currentPosition - start > MAX_LAG_MS) {
            log.info { "crossfade skipped: the fader did not start" }
            stopFade()
            return
        }
        val fadeMs = (fader.duration - fader.currentPosition).coerceAtLeast(FADE_STEP_MS)
        log.info { "crossfade from «${main.mediaMetadata.title}» over $fadeMs ms" }
        isSwitching = true
        oldEnd = SystemClock.elapsedRealtime() + (fader.duration - fader.currentPosition)
        main.volume = 0f
        main.seekToNextMediaItem()
        isSwitching = false
        val began = SystemClock.elapsedRealtime()
        try {
            while (true) {
                val t = ((SystemClock.elapsedRealtime() - began).toFloat() / fadeMs).coerceAtMost(1f)
                val (incoming, outgoing) = fadeVolumes(t)
                main.volume = incoming
                fader.volume = outgoing
                if (t >= 1f) break
                delay(FADE_STEP_MS)
            }
        } finally {
            fader.stop()
            main.volume = 1f
            prepared = null
        }
    }

    private fun stopFade() {
        fade?.cancel()
        fade = null
        fader.stop()
        main.volume = 1f
        prepared = null
    }
}
