package io.github.ilevs.peerlude.ui

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import kotlinx.coroutines.delay

private const val HINT_MS = 3_500
private const val GLOW_DIM = 0.25f

/**
 * A rounded text field with a magnifier, a reset once it has text, and an arrow when [onSearch] is given; the
 * keyboard's search key does the same. With [hints], they take turns in place of [hint] under a soft glow. With
 * [onVoice], an empty field shows a microphone, which the remote reaches by right from the field.
 */
@Composable
internal fun PillField(
    query: String,
    onQuery: (String) -> Unit,
    @StringRes name: Int,
    @StringRes hint: Int,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    @ArrayRes hints: Int? = null,
    onVoice: (() -> Unit)? = null,
) {
    // Named apart from the hint, which goes once the field has text: the remote, a screen reader and the checks
    // find the field by it.
    val label = stringResource(name)
    val keyboard = LocalSoftwareKeyboardController.current
    val glow = hints?.let { glowBrush() }
    val mic = remember { FocusRequester() }
    val hasMic = onVoice != null && query.isBlank()
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = {
            val texts = hints?.let { stringArrayResource(it).toList() } ?: listOf(stringResource(hint))
            Hints(texts)
        },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotBlank()) {
                Row {
                    IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Clear, stringResource(R.string.clear)) }
                    onSearch?.let {
                        IconButton(onClick = it) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.search))
                        }
                    }
                }
            } else if (onVoice != null) {
                IconButton(onClick = onVoice, modifier = Modifier.focusRequester(mic)) {
                    Icon(painterResource(R.drawable.ic_voice_search), stringResource(R.string.voice_search))
                }
            }
        },
        singleLine = true,
        shape = CircleShape,
        colors =
            TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() ?: keyboard?.hide() }),
        modifier =
            modifier
                .then(glow?.let { Modifier.border(1.dp, it, CircleShape) } ?: Modifier)
                .semantics { contentDescription = label }
                // Focus search does not look inside the field, where the microphone is.
                .onPreviewKeyEvent {
                    val toMic = hasMic && it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight
                    if (toMic) mic.requestFocus()
                    toMic
                }.remoteKeys(
                    LocalFocusManager.current,
                    keyboard,
                    LocalInputModeManager.current,
                ),
    )
}

/** The [texts] one after another, crossfading, the first one first. */
@Composable
private fun Hints(texts: List<String>) {
    var index by remember { mutableIntStateOf(0) }
    if (texts.size > 1) {
        LaunchedEffect(texts) {
            while (true) {
                delay(HINT_MS.toLong())
                index = (index + 1) % texts.size
            }
        }
    }
    Crossfade(texts[index % texts.size], label = "hint") {
        Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A thin border in the theme's accent that breathes with the hints, so the field reads as the place to start. */
@Composable
private fun glowBrush(): Brush {
    val accent = MaterialTheme.colorScheme.primary
    val breath by rememberInfiniteTransition(label = "glow").animateFloat(
        initialValue = GLOW_DIM,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(HINT_MS), RepeatMode.Reverse),
        label = "glow",
    )
    return Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = breath), Color.Transparent))
}
