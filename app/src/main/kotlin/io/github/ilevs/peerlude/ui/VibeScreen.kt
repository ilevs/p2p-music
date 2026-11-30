package io.github.ilevs.peerlude.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.catalog.Activity
import io.github.ilevs.peerlude.catalog.Language
import io.github.ilevs.peerlude.catalog.Mood
import io.github.ilevs.peerlude.catalog.Taste
import io.github.ilevs.peerlude.catalog.VibeController
import io.github.ilevs.peerlude.catalog.VibeSettings
import io.github.ilevs.peerlude.catalog.VibeState

private val PLAY_SIZE = 168.dp
private val ICON_SIZE = 56.dp

// Peerlude's own: sunset coral into a deep violet.
private val VibeColors = listOf(Color(0xFFFF7A59), Color(0xFFE0457B), Color(0xFF6C3CE0))

private val ActivityLabels =
    mapOf(
        Activity.WakingUp to R.string.vibe_waking_up,
        Activity.OnTheRoad to R.string.vibe_on_the_road,
        Activity.Working to R.string.vibe_working,
        Activity.Workout to R.string.vibe_workout,
        Activity.FallingAsleep to R.string.vibe_falling_asleep,
    )
private val TasteLabels =
    mapOf(
        Taste.Favorite to R.string.vibe_favorite,
        Taste.Unfamiliar to R.string.vibe_unfamiliar,
        Taste.Popular to R.string.vibe_popular,
    )
private val MoodLabels =
    mapOf(
        Mood.Energetic to R.string.vibe_energetic,
        Mood.Cheerful to R.string.vibe_cheerful,
        Mood.Calm to R.string.vibe_calm,
        Mood.Sad to R.string.vibe_sad,
    )
private val LanguageLabels =
    mapOf(
        Language.Mine to R.string.vibe_my_language,
        Language.Other to R.string.vibe_other_languages,
        Language.NoWords to R.string.vibe_no_words,
    )

/** "Мой вайб": one button starts an endless stream of tracks; the chips below tune it. */
@Composable
fun VibeScreen(
    vibe: VibeController,
    modifier: Modifier = Modifier,
) {
    val state by vibe.state.collectAsState()
    val settings = state.settings
    val set = vibe::set
    // Back on the tab after the stream stopped: its next track's opening comes in before the tap.
    LaunchedEffect(Unit) { vibe.prepare() }
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.tab_vibe), style = MaterialTheme.typography.headlineSmall)
        PlayButton(state.isOn, onClick = if (state.isOn) ({ vibe.next(skipped = true) }) else vibe::play)
        Text(status(state), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
        if (state.isOn) TextButton(onClick = { vibe.stop() }) { Text(stringResource(R.string.vibe_stop)) }
        Options(R.string.vibe_activity, ActivityLabels, settings.activity) { set(settings.copy(activity = it)) }
        Options(R.string.vibe_taste, TasteLabels, settings.taste) { set(settings.copy(taste = it)) }
        Options(R.string.vibe_mood, MoodLabels, settings.mood) { set(settings.copy(mood = it)) }
        Options(R.string.vibe_language, LanguageLabels, settings.language) { set(settings.copy(language = it)) }
        TextButton(onClick = { set(VibeSettings()) }, enabled = settings != VibeSettings()) {
            Text(stringResource(R.string.clear))
        }
    }
}

@Composable
private fun status(state: VibeState): String =
    when {
        state.isLoading -> stringResource(R.string.vibe_loading)
        state.isOn && state.track != null -> "${state.track.artist} — ${state.track.title}"
        else -> state.message ?: stringResource(R.string.vibe_hint)
    }

@Composable
private fun PlayButton(
    isOn: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(PLAY_SIZE)
                .clip(CircleShape)
                .background(Brush.linearGradient(VibeColors))
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val icon = if (isOn) Icons.AutoMirrored.Filled.ArrowForward else Icons.Filled.PlayArrow
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(ICON_SIZE))
            Text(
                stringResource(if (isOn) R.string.vibe_next else R.string.vibe_play),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/** One setting's chips; a tap on the picked chip unpicks it, which is "any". */
@Composable
private fun <T> Options(
    @StringRes title: Int,
    labels: Map<T, Int>,
    picked: T?,
    onPick: (T?) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            labels.forEach { (option, label) ->
                FilterChip(
                    selected = option == picked,
                    onClick = { onPick(option.takeIf { it != picked }) },
                    label = { Text(stringResource(label)) },
                )
            }
        }
    }
}
