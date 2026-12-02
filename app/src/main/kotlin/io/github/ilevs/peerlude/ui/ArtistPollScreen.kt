package io.github.ilevs.peerlude.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Artist
import io.github.ilevs.peerlude.catalog.RecommendController
import kotlinx.coroutines.delay

private const val TYPING_PAUSE_MS = 400L
private const val NAME_LINES = 2

/**
 * The taste poll: popular artists and a search, a picked artist brings its similar ones in after it.
 * The first launch shows it with a skip button; the settings open it to change the picks.
 */
@Composable
fun ArtistPollScreen(
    recs: RecommendController,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by recs.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { recs.startPoll() }
    // Searches as the user types, once the typing pauses.
    LaunchedEffect(query) {
        delay(TYPING_PAUSE_MS)
        recs.searchPoll(query.trim())
    }
    val picked = state.favorites.map { it.id }.toSet()
    // Down from the field goes to the buttons at its right end, not to the nearer artists under it (a TV remote).
    val buttons = remember { FocusRequester() }
    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.poll_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.poll_hint), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.poll_search)) },
            singleLine = true,
            modifier =
                Modifier.fillMaxWidth().focusProperties { down = buttons }.remoteKeys(
                    LocalFocusManager.current,
                    LocalSoftwareKeyboardController.current,
                    LocalInputModeManager.current,
                ),
        )
        // Above the artists, so a TV remote reaches them without passing the whole grid.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            val first = Modifier.focusRequester(buttons)
            if (state.needsPoll) {
                TextButton(onClick = onFinish, modifier = first) { Text(stringResource(R.string.poll_skip)) }
            }
            Button(onClick = onFinish, modifier = if (state.needsPoll) Modifier else first) {
                Text(stringResource(R.string.poll_done, picked.size))
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(if (query.isBlank()) state.pollArtists else state.found, key = { it.id }) { artist ->
                ArtistTile(artist, isPicked = artist.id in picked, onClick = { recs.toggle(artist) })
            }
        }
    }
}

/** An artist's round photo and name; [isPicked] rings it and marks it. */
@Composable
internal fun ArtistTile(
    artist: Artist,
    isPicked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ZoomTile(onClick, modifier, Alignment.CenterHorizontally) {
        Box {
            val ring = if (isPicked) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier
            Cover(
                url = artist.picture,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(CircleShape)
                        .then(ring),
            )
            if (isPicked) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = stringResource(R.string.poll_picked),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
        Text(
            text = artist.name,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = NAME_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
