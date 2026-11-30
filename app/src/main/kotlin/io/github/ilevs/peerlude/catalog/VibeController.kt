package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.text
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
import org.json.JSONException
import java.io.IOException
import java.util.logging.Logger

// Deezer allows 50 requests in 5 s: one search per artist.
private const val ARTISTS_ASKED = 8

// Tracks tried in a row before the vibe gives up: the trackers do not hold every album.
private const val TRIES = 5
private const val OPEN_TIMEOUT_MS = 60_000L
private const val NANOS_IN_MS = 1_000_000
private const val ACTIVITY = "activity"
private const val TASTE = "taste"
private const val MOOD = "mood"
private const val LANGUAGE = "language"

// Tracks of a known tempo out of the asked one skipped before a pick gives up.
private const val TEMPO_CHECKS = 10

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
    private val mutableState = MutableStateFlow(VibeState(settings = prefs.vibeSettings()))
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
        // The vibe has no button of its own to skip: the player's next one does it.
        stream.skip = ::next
        next()
    }

    /** Ends the stream; [message] tells the user why, when the vibe stopped by itself. */
    fun stop(message: String? = null) {
        job?.cancel()
        stream.skip = null
        message?.let { log.info { "vibe stopped: $it" } }
        mutableState.update { it.copy(isOn = false, isLoading = false, message = message) }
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
                    val track = pick() ?: return@launch stop(text(R.string.vibe_no_tracks))
                    played += track.id
                    if (playTrack(track)) {
                        mutableState.update { it.copy(isLoading = false) }
                        upNext()?.let { catalog.prefetch(it.album) }
                        return@launch
                    }
                    if (!state.value.isOn) return@launch
                }
                stop(text(R.string.vibe_no_albums))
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
        val ms = (System.nanoTime() - started) / NANOS_IN_MS
        log.info { "vibe «${track.artist} — ${track.title}»: ${match?.file?.name} in $ms ms" }
        match?.let { stream.play(it.file, alone = true) }
        return match != null
    }

    private suspend fun pick(): VibeTrack? {
        val settings = state.value.settings
        var picked: VibeTrack? = null
        var checks = 0
        while (picked == null && checks++ < TEMPO_CHECKS) {
            if (upNext() == null) {
                // Not in runCatching: a cancelled pick (a newer tap) must end here, not read as "no tracks".
                candidates = withContext(io) { findTracks(settings) }
                log.info { "vibe: ${candidates.size} tracks for $settings" }
            }
            val track = upNext() ?: break
            val bpm = settings.bpm()?.let { withContext(io) { deezerOr(0, "bpm") { deezer.bpm(track.id) } } } ?: 0
            if (fitsTempo(bpm, settings.bpm())) picked = track else played += track.id
        }
        return picked
    }

    private fun upNext() = nextTrack(candidates, played, state.value.track?.artist, state.value.settings.language)

    // A search per artist, the artists' tracks taking turns: first tracks of all, then second ones...
    private suspend fun findTracks(settings: VibeSettings): List<VibeTrack> =
        coroutineScope {
            artists(settings.taste)
                .shuffled()
                .take(ARTISTS_ASKED)
                .map { artist ->
                    async {
                        // Plain words find other artists' tracks too.
                        deezerOr(emptyList(), artist) {
                            deezer.searchTracks(settings.trackQuery(artist)).filter {
                                normalize(it.artist) == normalize(artist)
                            }
                        }
                    }
                }.awaitAll()
                .flatMap { it.withIndex() }
                .sortedBy { it.index }
                .map { it.value }
        }

    // One failed Deezer call leaves the rest of the stream.
    private fun <T> deezerOr(
        fallback: T,
        what: String,
        call: () -> T,
    ): T =
        try {
            call()
        } catch (e: IOException) {
            log.warning("vibe «$what»: ${e.message}")
            fallback
        } catch (e: JSONException) {
            log.warning("vibe «$what»: ${e.message}")
            fallback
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
        val popular by lazy { runCatching { deezer.chartArtists() }.getOrDefault(emptyList()).map { it.name } }
        // Without the user's own artists, the country's chart.
        return when (taste) {
            Taste.Favorite -> favorite.ifEmpty { popular }
            Taste.Unfamiliar -> unfamiliar.ifEmpty { popular }
            Taste.Popular -> popular
            null -> (favorite + unfamiliar + popular).distinct()
        }
    }
}

// Not private: read in the class's initializer, and lint forbids synthetic accessors.
internal fun SharedPreferences.vibeSettings() =
    VibeSettings(
        activity = getString(ACTIVITY, null)?.let { runCatching { Activity.valueOf(it) }.getOrNull() },
        taste = getString(TASTE, null)?.let { runCatching { Taste.valueOf(it) }.getOrNull() },
        mood = getString(MOOD, null)?.let { runCatching { Mood.valueOf(it) }.getOrNull() },
        language = getString(LANGUAGE, null)?.let { runCatching { Language.valueOf(it) }.getOrNull() },
    )
