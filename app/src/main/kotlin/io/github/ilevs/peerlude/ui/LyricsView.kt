package io.github.ilevs.peerlude.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.LrcLib
import io.github.ilevs.peerlude.catalog.Lyrics
import io.github.ilevs.peerlude.catalog.currentLine
import io.github.ilevs.peerlude.catalog.trackTitle
import io.github.ilevs.peerlude.playback.StreamController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.logging.Logger

// Finer than the player's tick: a sung line lasts a second or two.
private const val LYRICS_TICK_MS = 100L
private const val LINES_ABOVE = 2

// Shows in logcat under the tag "peerlude"; the emulator check times the lyrics by it.
private val log = Logger.getLogger("peerlude")

/** The playing track's lyrics: loading, found, or missing (none, or no network). */
internal sealed interface LyricsLoad {
    data object Loading : LyricsLoad

    data object Missing : LyricsLoad

    data class Found(
        val lyrics: Lyrics,
    ) : LyricsLoad
}

/** The lyrics of the track playing, fetched once its length is known; [artist] is the catalog album's. */
@Composable
internal fun lyricsState(
    lrclib: LrcLib,
    artist: String,
    playback: Playback,
): State<LyricsLoad> {
    val title = trackTitle(playback.title, artist)
    return produceState<LyricsLoad>(LyricsLoad.Loading, artist, title, playback.durationMs) {
        value = LyricsLoad.Loading
        if (artist.isBlank() || title.isBlank() || playback.durationMs <= 0) return@produceState
        val start = SystemClock.elapsedRealtime()
        val found = runCatching { withContext(Dispatchers.IO) { lrclib.find(artist, title, playback.durationMs) } }
        val ms = SystemClock.elapsedRealtime() - start
        log.info { "lyrics «$artist - $title»: ${found.getOrNull()?.lines?.size ?: found.exceptionOrNull()} in $ms ms" }
        value = found.getOrNull()?.let(LyricsLoad::Found) ?: LyricsLoad.Missing
    }
}

/** The lyrics, the line being sung lit and kept in view; a tap on a line plays from it. */
@Composable
internal fun LyricsView(
    controller: StreamController,
    load: LyricsLoad,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        when (load) {
            LyricsLoad.Loading -> Text(stringResource(R.string.lyrics_loading))
            LyricsLoad.Missing -> Text(stringResource(R.string.lyrics_missing))
            is LyricsLoad.Found -> Lines(controller, load.lyrics)
        }
    }
}

@Composable
private fun Lines(
    controller: StreamController,
    lyrics: Lyrics,
) {
    val position by positionState(controller.player)
    val current = if (lyrics.synced) currentLine(lyrics.lines, position) else -1
    val list = rememberLazyListState()
    LaunchedEffect(current) { if (current >= 0) list.animateScrollToItem((current - LINES_ABOVE).coerceAtLeast(0)) }
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth()) {
        if (!lyrics.synced) {
            item { Text(stringResource(R.string.lyrics_unsynced), style = MaterialTheme.typography.bodySmall) }
        }
        itemsIndexed(lyrics.lines) { index, line ->
            val lit = index == current
            Text(
                text = line.text.ifEmpty { "♪" },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = if (lit) FontWeight.Bold else FontWeight.Normal,
                color =
                    if (lit || !lyrics.synced) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = lyrics.synced) { controller.seekTo(line.timeMs) }
                        .padding(vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun positionState(player: Player): State<Long> =
    produceState(player.currentPosition, player) {
        while (true) {
            value = player.currentPosition
            delay(LYRICS_TICK_MS)
        }
    }
