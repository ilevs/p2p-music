package io.github.ilevs.peerlude.ui

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.cast.CastController
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.LrcLib
import io.github.ilevs.peerlude.playback.StreamController

// The cover's share of its square; the glow shows in the rest.
private const val COVER_PART = 0.82f

/** The player opened from the bar: a big cover, the track, its album's heart, seeking, previous and next, casting. */
@Composable
fun PlayerScreen(
    controller: StreamController,
    catalog: CatalogController,
    cast: CastController,
    lrclib: LrcLib,
    onClose: () -> Unit,
    onAlbum: () -> Unit,
    onArtist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback by playbackState(controller)
    val catalogState by catalog.state.collectAsState()
    val album = catalogState.album(playback.albumId)
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    // Fetched as the player opens, so the lyrics button shows them at once.
    val lyrics by lyricsState(lrclib, album?.artist.orEmpty(), playback)
    val onLyrics = { show: Boolean -> showLyrics = show }
    var fullLyrics by rememberSaveable { mutableStateOf(false) }
    if (fullLyrics) {
        LyricsScreen(controller, catalog, lyrics, onCollapse = { fullLyrics = false }, modifier = modifier)
        return
    }
    val onExpand = { fullLyrics = true }
    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.close_player))
            }
            Text(
                text = stringResource(R.string.player_album, album?.title ?: playback.albumTitle.orEmpty()),
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // A tap opens the album's track list.
                modifier = Modifier.weight(1f).clickable(onClick = onAlbum).padding(vertical = 12.dp),
            )
            // Where it plays: this device or a TV.
            CastButton(cast)
        }
        // Landscape head units are short: the cover goes beside the controls instead of above them.
        if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                modifier = Modifier.weight(1f).padding(top = 8.dp),
            ) {
                if (showLyrics) {
                    LyricsCard(controller, lyrics, onExpand, Modifier.fillMaxHeight().aspectRatio(1f))
                } else {
                    PlayerCover(controller, playback, Modifier.fillMaxHeight())
                }
                PlayerControls(controller, catalog, playback, onArtist, showLyrics, onLyrics, Modifier.weight(1f))
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                modifier = Modifier.weight(1f),
            ) {
                // The cover takes what the controls leave, so a short phone still shows them all.
                Box(modifier = Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                    if (showLyrics) {
                        LyricsCard(controller, lyrics, onExpand, Modifier.aspectRatio(1f))
                    } else {
                        PlayerCover(controller, playback)
                    }
                }
                PlayerControls(controller, catalog, playback, onArtist, showLyrics, onLyrics, Modifier.fillMaxWidth())
            }
        }
    }
}

/** The cover, a little inside its square, over a glow in its colours that pulses with the music. */
@Composable
private fun PlayerCover(
    controller: StreamController,
    playback: Playback,
    modifier: Modifier = Modifier,
) {
    AmbientGlow(playback.coverUrl, controller.meter, playback.isPlaying, modifier.aspectRatio(1f)) {
        playback.coverUrl?.let { Cover(it, Modifier.fillMaxSize(COVER_PART).clip(MaterialTheme.shapes.medium)) }
    }
}

/** The track and its artist with sharing, seeking, the buttons with the album's heart, play modes. */
@Composable
private fun PlayerControls(
    controller: StreamController,
    catalog: CatalogController,
    playback: Playback,
    onArtist: (String) -> Unit,
    showLyrics: Boolean,
    onLyrics: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalogState by catalog.state.collectAsState()
    val album = catalogState.album(playback.albumId)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playback.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = album?.artist.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // The artist's page; for several artists the catalog names the album's main one here.
                    modifier = Modifier.clickable(enabled = album != null) { album?.let { onArtist(it.artist) } },
                )
            }
            ShareButton(controller)
        }
        Seek(controller, playback)
        Transport(controller, playback, album, catalogState.liked.any { it.id == album?.id }, catalog::toggleLike)
        PlayModes(controller.player, showLyrics, onLyrics)
    }
}

@Composable
private fun Seek(
    controller: StreamController,
    playback: Playback,
) {
    var dragFraction by remember { mutableFloatStateOf(-1f) }
    val position = positionText(playback)
    Column {
        Slider(
            value = if (dragFraction >= 0f) dragFraction else playback.fraction,
            onValueChange = { dragFraction = it },
            onValueChangeFinished = {
                controller.seekTo((dragFraction * playback.durationMs).toLong())
                dragFraction = -1f
            },
            enabled = playback.durationMs > 0,
            modifier = Modifier.semantics { contentDescription = position },
        )
        Row {
            val small = MaterialTheme.typography.bodySmall
            if (playback.isBuffering) {
                Text(text = bufferingText(controller), style = small, modifier = Modifier.weight(1f))
            } else {
                Text(text = formatTime(playback.positionMs), style = small, modifier = Modifier.weight(1f))
            }
            Text(text = formatTime(playback.durationMs), style = small)
        }
    }
}

@Composable
private fun Transport(
    controller: StreamController,
    playback: Playback,
    album: Album?,
    isLiked: Boolean,
    onLike: (Album) -> Unit,
) {
    val player = controller.player
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DislikeButton(player)
        IconButton(onClick = player::seekToPreviousMediaItem, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_previous), stringResource(R.string.previous))
        }
        PlayPauseButton(player, playback.isPlaying, Modifier.size(72.dp))
        IconButton(onClick = player::seekToNextMediaItem, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_next), stringResource(R.string.next))
        }
        // The heart's place stays when the track has no catalog album, so the buttons do not shift.
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            album?.let { LikeButton(it, isLiked, onLike) }
        }
    }
}
