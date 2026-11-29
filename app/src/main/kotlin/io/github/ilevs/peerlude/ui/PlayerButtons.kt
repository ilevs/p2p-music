package io.github.ilevs.peerlude.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.shareLink
import io.github.ilevs.peerlude.playback.shareTarget
import java.util.logging.Logger

private val MODE_WIDTH = 80.dp
private val MODE_HEIGHT = 48.dp

// Shows in logcat under the tag "peerlude"; the emulator check reads what was shared.
private val log = Logger.getLogger("peerlude")

/**
 * Shares the track playing: its title, the link that opens it in Peerlude (see playback/ShareLink.kt), and the
 * magnet or `slsk://` link itself for other clients. [name] is "track — artist".
 */
@Composable
internal fun ShareButton(
    controller: StreamController,
    name: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val title = stringResource(R.string.share)
    IconButton(
        onClick = {
            val target = controller.shareTarget()
            log.info { "share: $target" }
            if (target == null) return@IconButton
            val text = "$name\n${shareLink(target)}\n\n$target"
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, title))
        },
        modifier = modifier,
    ) {
        Icon(Icons.Filled.Share, title)
    }
}

/** The "⋮" menu of the player: the album's track list, and copying the magnet or `slsk://` link. */
@Composable
internal fun PlayerMenu(
    controller: StreamController,
    onAlbum: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.copy_link)
    Box(modifier = modifier) {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Filled.MoreVert, stringResource(R.string.more))
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.to_album)) },
                onClick = {
                    isOpen = false
                    onAlbum()
                },
            )
            DropdownMenuItem(
                text = { Text(copyLabel) },
                onClick = {
                    isOpen = false
                    controller.shareTarget()?.let {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(copyLabel, it))
                    }
                },
            )
        }
    }
}

/** Takes the track playing out of the queue; the next one plays. */
@Composable
internal fun DislikeButton(
    player: Player,
    modifier: Modifier = Modifier,
) {
    // shortcut: forgotten once the album is opened again, remember dislikes when recommendations need them.
    IconButton(onClick = { player.removeMediaItem(player.currentMediaItemIndex) }, modifier = modifier) {
        Icon(painterResource(R.drawable.ic_dislike), stringResource(R.string.dislike))
    }
}

/** Repeat (off, the queue, the track) and shuffle, under the transport buttons. */
@Composable
internal fun PlayModes(
    player: Player,
    showLyrics: Boolean,
    onLyrics: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Only these buttons change the modes, so the player's value is read once.
    var repeat by remember { mutableIntStateOf(player.repeatMode) }
    var shuffle by remember { mutableStateOf(player.shuffleModeEnabled) }
    Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = modifier.fillMaxWidth()) {
        FilledTonalIconToggleButton(
            checked = repeat != Player.REPEAT_MODE_OFF,
            onCheckedChange = {
                repeat =
                    when (repeat) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                player.repeatMode = repeat
            },
            modifier = Modifier.size(MODE_WIDTH, MODE_HEIGHT),
        ) {
            val (icon, label) =
                when (repeat) {
                    Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one to R.string.repeat_one
                    Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat to R.string.repeat_all
                    else -> R.drawable.ic_repeat to R.string.repeat_off
                }
            Icon(painterResource(icon), stringResource(label))
        }
        LyricsToggle(showLyrics, onLyrics)
        FilledTonalIconToggleButton(
            checked = shuffle,
            onCheckedChange = {
                shuffle = it
                player.shuffleModeEnabled = it
            },
            modifier = Modifier.size(MODE_WIDTH, MODE_HEIGHT),
        ) {
            val label = if (shuffle) R.string.shuffle_on else R.string.shuffle_off
            Icon(painterResource(R.drawable.ic_shuffle), stringResource(label))
        }
    }
}

/** Swaps the cover for the playing track's lyrics: outlined while they show; the label says what a tap shows. */
@Composable
private fun LyricsToggle(
    showLyrics: Boolean,
    onLyrics: (Boolean) -> Unit,
) {
    FilledTonalIconToggleButton(
        checked = showLyrics,
        onCheckedChange = onLyrics,
        colors =
            IconButtonDefaults.filledTonalIconToggleButtonColors(
                checkedContainerColor = Color.Transparent,
                checkedContentColor = MaterialTheme.colorScheme.onSurface,
            ),
        modifier =
            Modifier
                .size(MODE_WIDTH, MODE_HEIGHT)
                .then(
                    if (showLyrics) {
                        Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    } else {
                        Modifier
                    },
                ),
    ) {
        val label = if (showLyrics) R.string.show_cover else R.string.show_lyrics
        Icon(painterResource(R.drawable.ic_lyrics), stringResource(label))
    }
}
