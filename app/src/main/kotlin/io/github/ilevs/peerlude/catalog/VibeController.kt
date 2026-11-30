package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.Player
import io.github.ilevs.peerlude.R
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.text
import io.github.ilevs.peerlude.toAlbum
import io.github.ilevs.peerlude.toJson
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.logging.Logger

// Deezer allows 50 requests in 5 s: one search per artist.
private const val ARTISTS_ASKED = 8

// Tracks tried in a row before the vibe gives up: the trackers do not hold every album.
private const val TRIES = 5
private const val OPEN_TIMEOUT_MS = 60_000L
private const val NANOS_IN_MS = 1_000_000
private const val MS_IN_S = 1000
private const val ACTIVITY = "activity"
private const val TASTE = "taste"
private const val MOOD = "mood"
private const val LANGUAGE = "language"

// The track the next tap on "Слушать" plays, kept over app restarts with the settings it was picked for.
private const val READY = "ready"
private const val READY_FOR = "ready_for"

// The user's "Не нравится" taps, as dislikeKey; ilia asked to remember them (2026-11-30).
private const val DISLIKED = "disliked"

// What the vibe learned of each artist, as JSON {normalized artist: [plus, minus]}.
private const val SCORES = "scores"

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
    /** The tracks whole on the device, played when there is no internet; main thread. */
    private val localTracks: suspend () -> List<LocalTrack> = { emptyList() },
    /** Whether the phone has a network with the internet. */
    private val online: () -> Boolean = { true },
) {
    private val mutableState = MutableStateFlow(VibeState(settings = prefs.vibeSettings()))
    val state: StateFlow<VibeState> = mutableState.asStateFlow()

    private val deezer = recs.deezer
    private var candidates = emptyList<VibeTrack>()
    private val played = mutableSetOf<Long>()
    private var job: Job? = null

    // The stream's tracks come from the device: no internet when it was picked.
    private var offline = false
    private var local = emptyMap<Long, LocalTrack>()
    private val scores = prefs.scores().toMutableMap()

    // Whether the track playing was skipped or disliked, so its end does not count as heard; skips in a row.
    private var judged = false
    private var skipsInRow = 0

    // The session's counts, for the log and the CI's vibe_early_skip_rate.
    private var heard = 0
    private var earlySkips = 0

    // The first track, picked and its opening fetched before the tap; see prepare.
    private var ready: VibeTrack? =
        prefs.readyTrack()?.takeIf { prefs.getString(READY_FOR, null) == "${state.value.settings}" }
        set(track) {
            field = track
            prefs.edit {
                putString(READY, track?.toJson()?.toString())
                putString(READY_FOR, "${state.value.settings}")
            }
        }
    private var warmed: Long? = null
    private var preparing: Job? = null

    // When "Слушать" was tapped, for the log's tap-to-sound time; 0 once it sounded.
    private var tappedAt = 0L

    init {
        stream.player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState != Player.STATE_ENDED || !state.value.isOn) return
                    // A disliked track is taken out of the queue, which ends it too.
                    state.value.track?.takeUnless { judged }?.let {
                        skipsInRow = 0
                        heard++
                        learn(it.artist, plus = 1.0)
                    }
                    next()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying || tappedAt == 0L || !state.value.isOn) return
                    // The CI's vibe_tap_to_sound_ms: ilia wants the first tap to sound at once.
                    log.info { "vibe tap to sound: ${(System.nanoTime() - tappedAt) / NANOS_IN_MS} ms" }
                    tappedAt = 0L
                }
            },
        )
        prepare()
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
        tappedAt = System.nanoTime()
        preparing?.cancel()
        // The prepared track came from these, and prepare skipped the played ones; a start without one begins anew.
        if (ready == null) {
            played.clear()
            candidates = emptyList()
        }
        mutableState.update { it.copy(isOn = true, message = null) }
        next()
    }

    /**
     * The user's skip of the track playing: one in the first 30 s counts against its artist, less in a run of skips.
     * The next track plays.
     */
    fun skip() {
        val track = state.value.track
        if (track != null && !judged && !state.value.isLoading) {
            judged = true
            val position = stream.player.currentPosition
            val weight = skipWeight(position, ++skipsInRow)
            if (position < EARLY_SKIP_MS) earlySkips++
            log.info { "vibe skip «${track.artist}» at ${position / MS_IN_S} s, weight $weight" }
            if (weight > 0) learn(track.artist, minus = weight)
        }
        next()
    }

    // Adds to what the vibe knows of the artist, kept over restarts.
    private fun learn(
        artist: String,
        plus: Double = 0.0,
        minus: Double = 0.0,
    ) {
        val key = normalize(artist)
        val score = scores[key] ?: ArtistScore()
        scores[key] = ArtistScore(score.plus + plus, score.minus + minus)
        prefs.edit { putString(SCORES, scores.toJson()) }
        val judgedTracks = heard + earlySkips
        // The CI reads the last line: vibe_early_skip_rate.
        log.info { "vibe learned «$key» ${scores[key]}; early skips $earlySkips of $judgedTracks" }
    }

    /** Ends the stream; [message] tells the user why, when the vibe stopped by itself. */
    fun stop(message: String? = null) {
        job?.cancel()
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
        ready = null
        preparing?.cancel()
        mutableState.update { it.copy(settings = settings) }
        prepare()
    }

    /**
     * Picks the stream's first track and fetches its release and opening ahead, so a tap on "Слушать" sounds at once:
     * at app start, and after the settings change. A track no tracker release has is skipped, as the stream would.
     * The pick is kept over restarts, and the opening stays on the device with the cache.
     */
    fun prepare() {
        // Offline the device's tracks play at once: nothing to fetch ahead.
        if (state.value.isOn || preparing?.isActive == true || !online()) return
        preparing =
            scope.launch {
                val started = System.nanoTime()
                repeat(TRIES) {
                    val track = ready?.takeIf { it.id !in played } ?: pick() ?: return@launch
                    if (warmed == track.id) return@launch
                    ready = track
                    val found = FoundTrack(track.title, track.album)
                    if (withContext(io) { catalog.warm(found) { !isActive } } != null) {
                        warmed = track.id
                        val ms = (System.nanoTime() - started) / NANOS_IN_MS
                        // The CI waits for this line before it taps "Слушать": vibe_prepare_ms.
                        log.info { "vibe ready «${track.artist} — ${track.title}» in $ms ms" }
                        return@launch
                    }
                    if (!isActive) return@launch
                    played += track.id
                    ready = null
                }
            }
    }

    /**
     * The user's "Не нравится" on the track playing, the vibe's or any other: that track never comes in the stream
     * again, and an artist with more disliked tracks comes after the others. The player then skips the track.
     */
    fun dislike(
        artist: String,
        title: String,
    ) {
        // The file's title can differ from the catalog's one the stream knows the track by.
        val track = state.value.track?.takeIf { state.value.isOn }
        val key = dislikeKey(track?.artist ?: artist, track?.title ?: title)
        log.info { "vibe dislike $key" }
        prefs.edit { putStringSet(DISLIKED, prefs.disliked() + key) }
        if (track != null) judged = true
        learn(track?.artist ?: artist, minus = DISLIKE_WEIGHT)
    }

    /** Skips to the next track of the stream. */
    fun next() {
        job?.cancel()
        job =
            scope.launch {
                mutableState.update { it.copy(isLoading = true) }
                repeat(TRIES) {
                    val track =
                        ready?.takeIf { it.id !in played && online() }
                            ?: pick()
                            ?: return@launch stop(
                                text(if (offline) R.string.vibe_offline_empty else R.string.vibe_no_tracks),
                            )
                    ready = null
                    played += track.id
                    if (playTrack(track)) {
                        mutableState.update { it.copy(isLoading = false) }
                        // Kept for the next start too, even after a restart: prepare fetches its opening then.
                        upNext?.let {
                            warmed = null
                            ready = it
                            catalog.prefetch(it.album)
                        }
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
        judged = false
        val onDevice = local[track.id]
        onDevice?.open?.invoke() ?: catalog.open(track.album)
        val opened =
            withTimeoutOrNull(OPEN_TIMEOUT_MS) {
                stream.state.first { it.albumId != track.album.id || !it.isLoading }
            }?.takeIf { it.albumId == track.album.id }
        val match =
            opened?.let {
                onDevice?.let { found ->
                    it.files.firstOrNull { file -> file.index == found.fileIndex }?.let(::TrackMatch)
                }
                    ?: matchTrack(track.artist, track.title, it.torrentName.orEmpty(), it.files)
            }
        val ms = (System.nanoTime() - started) / NANOS_IN_MS
        // The CI checks the player names this album and its artist.
        val album = "${track.album.artist} — ${track.album.title}"
        log.info { "vibe «${track.artist} — ${track.title}» of «$album»: ${match?.file?.name} in $ms ms" }
        match?.let { stream.play(it.file, alone = true) }
        return match != null
    }

    private suspend fun pick(): VibeTrack? {
        val settings = state.value.settings
        if (offline == online()) {
            offline = !offline
            candidates = emptyList()
        }
        if (offline) {
            if (upNext == null) candidates = onDevice()
            return upNext
        }
        var picked: VibeTrack? = null
        var checks = 0
        while (picked == null && checks++ < TEMPO_CHECKS) {
            if (upNext == null) {
                // Not in runCatching: a cancelled pick (a newer tap) must end here, not read as "no tracks".
                candidates = withContext(io) { findTracks(settings) }
                log.info { "vibe: ${candidates.size} tracks for $settings" }
            }
            val track = upNext ?: break
            val bpm = settings.bpm()?.let { withContext(io) { deezerOr(0, "bpm") { deezer.bpm(track.id) } } } ?: 0
            if (fitsTempo(bpm, settings.bpm())) picked = track else played += track.id
        }
        return picked
    }

    // The tracks whole on the device, ordered as the vibe learned; without the internet, so no tempo is checked.
    private suspend fun onDevice(): List<VibeTrack> {
        local = localTracks().associateBy { it.track.id }
        val tracks = localStream(local.values.map { it.track }, prefs.disliked(), scores, likedArtists())
        // The CI checks this line when the network is off.
        log.info { "vibe: offline, ${tracks.size} tracks on the device" }
        return tracks
    }

    private fun likedArtists() =
        catalog.state.value.likedArtists
            .mapTo(HashSet()) { normalize(it.artist) }

    private val upNext get() = nextTrack(candidates, played, state.value.track?.artist, state.value.settings.language)

    // A search per artist, the artists' tracks taking turns: first tracks of all, then second ones...
    private suspend fun findTracks(settings: VibeSettings): List<VibeTrack> =
        coroutineScope {
            val disliked = prefs.disliked()
            byTaste(artists(settings.taste).shuffled(), scores, likedArtists())
                .take(ARTISTS_ASKED)
                .map { artist ->
                    async {
                        // Plain words find other artists' tracks too.
                        deezerOr(emptyList(), artist) {
                            deezer
                                .searchTracks(settings.trackQuery(artist))
                                .filter { normalize(it.artist) == normalize(artist) }
                                .filterNot { dislikeKey(it.artist, it.title) in disliked }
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

private fun VibeTrack.toJson() =
    JSONObject()
        .put("id", id)
        .put("title", title)
        .put("artist", artist)
        .put("album", album.toJson())

// A pick saved by an older version, or broken, is no pick.
internal fun SharedPreferences.readyTrack(): VibeTrack? =
    getString(READY, null)?.let {
        runCatching {
            val json = JSONObject(it)
            val album = json.getJSONObject("album").toAlbum()
            VibeTrack(json.getLong("id"), json.getString("title"), json.getString("artist"), album)
        }.getOrNull()
    }

private fun SharedPreferences.disliked(): Set<String> = getStringSet(DISLIKED, null).orEmpty()

// Broken or older data is no data: the vibe learns anew. Not private: read in the class's initializer.
internal fun SharedPreferences.scores(): Map<String, ArtistScore> =
    runCatching {
        val json = JSONObject(getString(SCORES, null) ?: "{}")
        json.keys().asSequence().associateWith {
            val pair = json.getJSONArray(it)
            ArtistScore(pair.getDouble(0), pair.getDouble(1))
        }
    }.getOrDefault(emptyMap())

private fun Map<String, ArtistScore>.toJson() =
    JSONObject(mapValues { JSONArray(listOf(it.value.plus, it.value.minus)) }).toString()

// Not private: read in the class's initializer, and lint forbids synthetic accessors.
internal fun SharedPreferences.vibeSettings() =
    VibeSettings(
        activity = getString(ACTIVITY, null)?.let { runCatching { Activity.valueOf(it) }.getOrNull() },
        taste = getString(TASTE, null)?.let { runCatching { Taste.valueOf(it) }.getOrNull() },
        mood = getString(MOOD, null)?.let { runCatching { Mood.valueOf(it) }.getOrNull() },
        language = getString(LANGUAGE, null)?.let { runCatching { Language.valueOf(it) }.getOrNull() },
    )
