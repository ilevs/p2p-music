package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import io.github.ilevs.peerlude.playback.StreamController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.logging.Logger

// Deezer allows 50 requests in 5 s: one search per artist.
private const val ARTISTS_ASKED = 8

// Tracks tried in a row before the vibe gives up: the trackers do not hold every album.
private const val TRIES = 5
private const val OPEN_TIMEOUT_MS = 60_000L
private const val NANOS_IN_MS = 1_000_000

// Shows in logcat under the tag "peerlude", next to the catalog's lines.
private val log = Logger.getLogger("peerlude")

data class VibeState(
    val settings: VibeSettings = VibeSettings(),
    val isOn: Boolean = false,
    /** True while the next track's album is found and opened. */
    val isLoading: Boolean = false,
    val track: VibeTrack? = null,
    /** Why the vibe stopped, for the user. */
    val message: String? = null,
)

/**
 * "Мой вайб": an endless stream of tracks for the [VibeSettings], played one by one. Tracks come from Deezer's
 * search for artists of the asked [Taste] in the asked tempo; each plays from its album's release, found as a
 * catalog album tap finds it. While one plays, the next one's release is looked up, so it starts sooner.
 */
class VibeController(
    private val recs: RecommendController,
    private val catalog: CatalogController,
    private val stream: StreamController,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val mutableState = MutableStateFlow(VibeState(settings = load()))
    val state: StateFlow<VibeState> = mutableState.asStateFlow()

    private val deezer = recs.deezer
    private var candidates = emptyList<VibeTrack>()
    private val played = mutableSetOf<Long>()
    private var job: Job? = null

    init {
        stream.player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && state.value.isOn) next()
                }
            },
        )
        // An album the user opens ends the vibe; the vibe's own albums open with its track set first.
        scope.launch {
            stream.state.collect { opened ->
                val track = state.value.track
                if (state.value.isOn && track != null && opened.albumId != track.album.id) stop()
            }
        }
    }

    /** Starts the stream anew. */
    fun play() {
        played.clear()
        candidates = emptyList()
        mutableState.update { it.copy(isOn = true, message = null) }
        next()
    }

    fun stop() {
        job?.cancel()
        mutableState.update { it.copy(isOn = false, isLoading = false) }
    }

    /** New settings; the track playing goes on, the next one follows them. */
    fun set(settings: VibeSettings) {
        prefs.edit {
            putString(ACTIVITY, settings.activity?.name)
            putString(TASTE, settings.taste?.name)
            putString(MOOD, settings.mood?.name)
            putString(LANGUAGE, settings.language?.name)
        }
        candidates = emptyList()
        mutableState.update { it.copy(settings = settings) }
    }

    /** Skips to the next track of the stream. */
    fun next() {
        job?.cancel()
        job =
            scope.launch {
                mutableState.update { it.copy(isLoading = true) }
                repeat(TRIES) {
                    val track = pick() ?: return@launch stopWith("Не нашлось треков для этого вайба")
                    played += track.id
                    if (playTrack(track)) {
                        mutableState.update { it.copy(isLoading = false) }
                        pickFrom(track.artist)?.let { catalog.prefetch(it.album) }
                        return@launch
                    }
                    if (!state.value.isOn) return@launch
                }
                stopWith("Не удалось включить треки вайба: на трекерах нет их альбомов")
            }
    }

    // Opens the track's album as a tap does and plays the track alone; false when the album or the track is missing.
    private suspend fun playTrack(track: VibeTrack): Boolean {
        val started = System.nanoTime()
        // Set before the open, so the album change does not read as the user's own.
        mutableState.update { it.copy(track = track) }
        catalog.open(track.album)
        val opened =
            withTimeoutOrNull(OPEN_TIMEOUT_MS) {
                stream.state.first { it.albumId != track.album.id || !it.isLoading }
            }?.takeIf { it.albumId == track.album.id }
        val match = opened?.let { matchTrack(track.artist, track.title, it.torrentName.orEmpty(), it.files) }
        log.info { "vibe «${track.artist} — ${track.title}»: ${match?.file?.name} in ${ms(started)} ms" }
        match?.let { stream.play(it.file, alone = true) }
        return match != null
    }

    private suspend fun pick(): VibeTrack? {
        pickFrom(state.value.track?.artist)?.let { return it }
        val settings = state.value.settings
        candidates = withContext(io) { runCatching { findTracks(settings) }.getOrDefault(emptyList()) }
        log.info { "vibe: ${candidates.size} tracks for $settings" }
        return pickFrom(state.value.track?.artist)
    }

    private fun pickFrom(lastArtist: String?) = nextTrack(candidates, played, lastArtist, state.value.settings.language)

    // A search per artist, the artists' tracks taking turns: first tracks of all, then second ones...
    private suspend fun findTracks(settings: VibeSettings): List<VibeTrack> =
        coroutineScope {
            artists(settings.taste)
                .shuffled()
                .take(ARTISTS_ASKED)
                .map { artist -> async { runCatching { deezer.searchTracks(settings.trackQuery(artist)) } } }
                .awaitAll()
                .map { it.getOrDefault(emptyList()) }
                .flatMap { it.withIndex() }
                .sortedBy { it.index }
                .map { it.value }
        }

    private fun artists(taste: Taste?): List<String> {
        val recommended = recs.state.value
        val liked = catalog.state.value.liked
        val favorite = (recommended.favorites.map { it.name } + liked.map { it.artist }).distinct()
        val unfamiliar =
            recommended.forYou
                .takeIf { recommended.isPersonal }
                .orEmpty()
                .map { it.name }
        val popular by lazy { deezer.chartArtists().map { it.name } }
        // Without the user's own artists, the country's chart.
        return when (taste) {
            Taste.Favorite -> favorite.ifEmpty { popular }
            Taste.Unfamiliar -> unfamiliar.ifEmpty { popular }
            Taste.Popular -> popular
            null -> (favorite + unfamiliar + popular).distinct()
        }
    }

    private fun stopWith(message: String) {
        log.info { "vibe stopped: $message" }
        mutableState.update { it.copy(isOn = false, isLoading = false, message = message) }
    }

    private fun load() =
        VibeSettings(
            activity = prefs.getString(ACTIVITY, null)?.let { runCatching { Activity.valueOf(it) }.getOrNull() },
            taste = prefs.getString(TASTE, null)?.let { runCatching { Taste.valueOf(it) }.getOrNull() },
            mood = prefs.getString(MOOD, null)?.let { runCatching { Mood.valueOf(it) }.getOrNull() },
            language = prefs.getString(LANGUAGE, null)?.let { runCatching { Language.valueOf(it) }.getOrNull() },
        )

    private fun ms(since: Long) = (System.nanoTime() - since) / NANOS_IN_MS

    private companion object {
        const val ACTIVITY = "activity"
        const val TASTE = "taste"
        const val MOOD = "mood"
        const val LANGUAGE = "language"
    }
}
