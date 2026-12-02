package io.github.ilevs.peerlude.ui

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

// Covers per row on a TV: about 150 dp each on its 960 dp wide screen, seen from the sofa.
private const val TV_ALBUM_COLUMNS = 5
private const val FOCUS_ZOOM = 1.1f

/** Whether the app runs on a TV, driven by a remote from a few metres away. */
@Composable
internal fun isTv(): Boolean =
    LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

/** Albums per row of a list: a grid of covers on a TV, one row with its heart per album elsewhere. */
@Composable
internal fun albumColumns(): Int = if (isTv()) TV_ALBUM_COLUMNS else 1

/** A tile of [content] that [onClick] opens; it grows while the remote's focus is on it, so it is seen from afar. */
@Composable
internal fun ZoomTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val isFocused by source.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (isFocused) FOCUS_ZOOM else 1f)
    Column(
        modifier =
            modifier
                // Over its neighbours, which it now overlaps.
                .zIndex(if (isFocused) 1f else 0f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.clickable(source, ripple(), onClick = onClick)
                .padding(4.dp),
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}
