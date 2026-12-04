package io.github.ilevs.peerlude.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.cast.CastController
import io.github.ilevs.peerlude.cast.isSame

/** Opens the list of TVs to play on; highlighted while a TV plays. */
@Composable
fun CastButton(
    cast: CastController,
    modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    val active by cast.active.collectAsState()
    val error by cast.error.collectAsState()
    // A dialog, not a toast: a toast cuts the reason to two lines, and the reason is what tells what to fix.
    error?.let {
        AlertDialog(
            onDismissRequest = cast::errorShown,
            confirmButton = { TextButton(onClick = cast::errorShown) { Text(stringResource(R.string.cast_close)) } },
            text = { Text(stringResource(R.string.cast_failed, it)) },
        )
    }
    IconButton(
        onClick = {
            isOpen = true
            cast.search()
        },
        modifier = modifier,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_cast),
            contentDescription = stringResource(R.string.cast),
            tint = if (active != null) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
    }
    if (isOpen) CastDialog(cast, onDismiss = { isOpen = false })
}

@Composable
private fun CastDialog(
    cast: CastController,
    onDismiss: () -> Unit,
) {
    val devices by cast.devices.collectAsState()
    val isSearching by cast.isSearching.collectAsState()
    val active by cast.active.collectAsState()
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cast_close)) } },
        title = { Text(stringResource(R.string.cast_title)) },
        text = {
            Column {
                if (isSearching) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Choice(stringResource(R.string.cast_phone), playingHere(active == null)) {
                    cast.disconnect()
                    onDismiss()
                }
                devices.forEach { device ->
                    Choice(device.name, playingHere(isSame(active, device)) ?: device.kind) {
                        cast.connect(device)
                        onDismiss()
                    }
                }
                if (!isSearching && devices.isEmpty()) Text(stringResource(R.string.cast_none))
                Choice(stringResource(R.string.cast_mirror), stringResource(R.string.cast_mirror_hint)) {
                    openScreenMirroring(context)
                    onDismiss()
                }
            }
        },
    )
}

@Composable
private fun playingHere(isActive: Boolean): String? = if (isActive) stringResource(R.string.cast_playing) else null

@Composable
private fun Choice(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    )
}

// Screen mirroring (Miracast, Smart View, Google Cast of the whole screen) belongs to the system, not the app.
private fun openScreenMirroring(context: Context) {
    // Some phones hide the cast screen; the settings then, where mirroring has its own entry.
    if (runCatching { context.startActivity(Intent(Settings.ACTION_CAST_SETTINGS)) }.isFailure) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
