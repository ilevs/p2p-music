package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.coverUrl

/** Each artist of [albums] once, by the cover of the first album of theirs, round; a heart likes them. */
internal fun LazyListScope.artistItems(
    albums: List<Album>,
    liked: Set<String>,
    onArtist: (String) -> Unit,
    onLike: (Album) -> Unit,
) {
    items(albums.distinctBy { it.artist }, key = { "artist/${it.artist}" }) { album ->
        TwoLineRow(
            title = album.artist,
            details = stringResource(R.string.artist),
            onClick = { onArtist(album.artist) },
            coverUrl = album.coverUrl,
            coverShape = CircleShape,
        ) {
            ArtistLikeButton(album, album.artist in liked, onLike)
        }
        HorizontalDivider()
    }
}

internal fun LazyListScope.albumItems(
    albums: List<Album>,
    liked: Set<String>,
    onAlbum: (Album) -> Unit,
    onLike: (Album) -> Unit,
) {
    items(albums, key = { it.id }) { album ->
        TwoLineRow(
            title = album.title,
            details = listOf(album.artist, album.year).filter(String::isNotEmpty).joinToString(" · "),
            onClick = { onAlbum(album) },
            coverUrl = album.coverUrl,
        ) {
            LikeButton(album, album.id in liked, onLike)
        }
        HorizontalDivider()
    }
}

@Composable
internal fun Header(
    @StringRes text: Int,
) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
internal fun TwoLineRow(
    title: String,
    details: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverUrl: String? = null,
    coverShape: Shape = RectangleShape,
    content: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        coverUrl?.let { Cover(url = it, modifier = Modifier.size(56.dp).clip(coverShape)) }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        content()
    }
}
