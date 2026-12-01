package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.ilevs.peerlude.LikedTrack
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.CatalogState
import io.github.ilevs.peerlude.playback.ALBUM_ID
import io.github.ilevs.peerlude.playback.StreamController
import kotlinx.coroutines.delay

private const val TICK_MS = 500L
private const val ICON_PART = 0.6f
private const val MS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60
private const val BYTES_PER_MB = 1_048_576f

/** What the player shows about the current track. */
internal data class Playback(
    val title: String = "",
    // The playing track's, which can be another album than the one opened in the track list.
    val coverUrl: String? = null,
    val albumTitle: String? = null,
    val artist: String = "",
    val albumId: String? = null,
    val mediaId: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val hasTrack: Boolean = false,
    val isBuffering: Boolean = false,
) {
    val fraction: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    /** The artist of the track playing: its catalog [album]'s, else the one in the track's metadata. */
    fun artistOf(album: Album?) = album?.artist ?: artist
}

/** The [controller]'s track and position, polled: the position has no listener. */
@Composable
internal fun playbackState(controller: StreamController): State<Playback> =
    produceState(Playback(), controller) {
        val player = controller.player
        while (true) {
            val metadata = player.mediaMetadata
            value =
                Playback(
                    title = metadata.title?.toString().orEmpty(),
                    coverUrl = metadata.artworkUri?.toString(),
                    albumTitle = metadata.albumTitle?.toString(),
                    artist = metadata.artist?.toString().orEmpty(),
                    albumId =
                        player.currentMediaItem
                            ?.mediaMetadata
                            ?.extras
                            ?.getString(ALBUM_ID),
                    mediaId = player.currentMediaItem?.mediaId,
                    positionMs = player.currentPosition,
                    durationMs = player.duration.coerceAtLeast(0L),
                    isPlaying = player.isPlaying,
                    hasTrack = player.currentMediaItem != null,
                    isBuffering = player.playbackState == Player.STATE_BUFFERING,
                )
            delay(TICK_MS)
        }
    }

/** The media id of the [player]'s current track, live: it follows next, previous, the autoplay and the crossfade. */
@Composable
internal fun playingMediaId(player: Player): String? {
    var id by remember(player) { mutableStateOf(player.currentMediaItem?.mediaId) }
    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onEvents(
                    player: Player,
                    events: Player.Events,
                ) {
                    id = player.currentMediaItem?.mediaId
                }
            }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    return id
}

/** The catalog album [id] among the liked, played and found ones. */
internal fun CatalogState.album(id: String?): Album? =
    id?.let { (liked + library + albums + opened).firstOrNull { album -> album.id == it } }

/** "Played / length", which the screen reader, and the install check, read off the progress bar. */
@Composable
internal fun positionText(playback: Playback): String =
    stringResource(R.string.position, formatTime(playback.positionMs), formatTime(playback.durationMs))

/**
 * The bar over the tabs while a track is loaded: what plays, its heart, pause, and a tap opens the
 * player. While the track waits for data it says so instead of the artist.
 */
@Composable
fun MiniPlayer(
    controller: StreamController,
    catalog: CatalogController,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback by playbackState(controller)
    if (!playback.hasTrack) return
    val catalogState by catalog.state.collectAsState()
    val album = catalogState.album(playback.albumId)
    val position = positionText(playback)
    val openLabel = stringResource(R.string.open_player)
    val played = MaterialTheme.colorScheme.surfaceVariant
    Surface(
        tonalElevation = 3.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Box {
            // The played part fills the bar from the left, as ilia asked (2026-11-29), instead of a thin line.
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .drawBehind { drawRect(played, size = size.copy(width = size.width * playback.fraction)) }
                        .semantics { contentDescription = position },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 8.dp),
            ) {
                // The heart and pause stay outside the part that opens the player: a remote, a screen reader and
                // the install check reach each on its own. Named, to tell it from the track's row in a list.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { contentDescription = openLabel }
                            .clickable(onClick = onOpen)
                            .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    playback.coverUrl?.let { Cover(it, Modifier.size(40.dp)) }
                    Column(modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text(text = playback.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = if (playback.isBuffering) bufferingText(controller) else playback.artistOf(album),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                album?.let { TrackLikeButton(LikedTrack(it, playback.title), catalog) }
                PlayPauseButton(controller.player, playback.isPlaying)
            }
        }
    }
}

/** Why there is no sound yet: no peers, or they are slow. */
@Composable
internal fun bufferingText(controller: StreamController): String {
    val state by controller.state.collectAsState()
    return stringResource(
        R.string.buffering,
        state.peers,
        stringResource(
            R.string.speed,
            state.downloadRate / BYTES_PER_MB,
        ),
    )
}

/** The heart that puts [album] in "Мои альбомы" or takes it out. */
@Composable
internal fun LikeButton(
    album: Album,
    isLiked: Boolean,
    onLike: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = "${album.artist} — ${album.title}"
    Heart(isLiked, stringResource(if (isLiked) R.string.unlike else R.string.like, name), { onLike(album) }, modifier)
}

/**
 * The heart that puts the track playing in the library's «Треки» or takes it out. Its album has a heart of its own on
 * the album screen: in the player the heart is the track's, as in other music apps.
 */
@Composable
internal fun TrackLikeButton(
    track: LikedTrack,
    catalog: CatalogController,
    modifier: Modifier = Modifier,
) {
    val state by catalog.state.collectAsState()
    val isLiked = state.likedTracks.any { it.key == track.key }
    val name = "${track.album.artist} — ${track.title}"
    val description = stringResource(if (isLiked) R.string.unlike_track else R.string.like_track, name)
    Heart(isLiked, description, { catalog.toggleLike(track) }, modifier)
}

@Composable
internal fun Heart(
    isLiked: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, description)
    }
}

@Composable
internal fun PlayPauseButton(
    player: Player,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    FilledIconButton(
        onClick = {
            if (player.isPlaying) {
                player.pause()
            } else {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
        },
        modifier = modifier,
    ) {
        val icon = Modifier.fillMaxSize(ICON_PART)
        if (isPlaying) {
            Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause), icon)
        } else {
            Icon(Icons.Filled.PlayArrow, stringResource(R.string.play), icon)
        }
    }
}

internal fun formatTime(ms: Long): String {
    val seconds = ms / MS_PER_SECOND
    return "%d:%02d".format(seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
}
