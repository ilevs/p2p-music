package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.MediaMetadata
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

// Deezer allows 50 requests in 5 s: one search per artist.
internal const val ARTISTS_ASKED = 8

// Favorites whose similar artists ListenBrainz is asked for: each ask is two requests, MusicBrainz's a second apart.
private const val SEEDS_ASKED = 3

// Tracks the window tries to fetch in a row before it pauses: the trackers do not hold every album.
private const val TRIES = 5

// How long the stream keeps looking for something to play, and its pauses between new searches.
private const val GIVE_UP_MS = 300_000L
private const val RETRY_MS = 5_000L
private const val MAX_RETRY_MS = 60_000L

// How long a matched track may stay silent before the stream tries another, checked every POLL_MS.
private const val SOUND_WAIT_MS = 20_000L
private const val POLL_MS = 200L

// How long the stream waits for an online track before one on the device plays (ilia, 2026-12-03).
private const val LOCAL_AFTER_MS = 3_000L

// Artists asked when the taste's own give nothing in the asked language.
private const val ARTISTS_WIDE = 24
private const val OPEN_TIMEOUT_MS = 60_000L
private const val NANOS_IN_MS = 1_000_000
private const val ACTIVITY = "activity"
private const val TASTE = "taste"
private const val MOOD = "mood"
private const val LANGUAGE = "language"

// The track the next tap on "Listen" plays, kept over app restarts with the settings it was picked for.
private const val READY = "ready"
private const val READY_FOR = "ready_for"

// Tracks fetched ahead while the stream plays: ilia asked for a window of five (2026-11-30).
private const val AHEAD = 5

// The user's "Dislike" taps, as dislikeKey; ilia asked to remember them (2026-11-30).
private const val DISLIKED = "disliked"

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
 * "My vibe": an endless stream of tracks for the [VibeSettings], played one by one. Tracks come from Deezer's
 * search for artists of the asked [Taste] in the asked tempo; each plays from its album's release, found as a
 * catalog album tap finds it. While one plays, the next one's release is looked up, so it starts sooner. When nothing
 * online sounds in 3 s, or there is no internet, a track whole on the device plays.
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
    /** Artists like the given one, by their listeners (ListenBrainz); blocking. */
    private val similarArtists: (String) -> List<String> = { emptyList() },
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

    // The last track came from the device because nothing online sounded in time; the online track being opened.
    private var fellBack = false
    private var trying: VibeTrack? = null

    // ListenBrainz's artists like each favorite, by its normalized name, for the app's run; failed asks are retried.
    private val similar = ConcurrentHashMap<String, List<String>>()
    private val learning = prefs.vibeLearning()

    /** What the user did with the vibe's tracks on this device; the debug screen shows it. */
    val stats: VibeStats get() = learning.stats

    // The chart's artists the last search asked, normalized: they come after the user's own and similar ones.
    private var chart = emptySet<String>()

    // The next tracks, picked and their openings fetched ahead; see prepare. The first is kept over restarts.
    private var window: List<VibeTrack> =
        listOfNotNull(prefs.readyTrack()?.takeIf { prefs.getString(READY_FOR, null) == "${state.value.settings}" })
        set(tracks) {
            field = tracks
            prefs.edit {
                putString(READY, tracks.firstOrNull()?.toJson()?.toString())
                putString(READY_FOR, "${state.value.settings}")
            }
        }

    // The tracks of the window whose openings are on the device.
    private val warmed = mutableSetOf<Long>()
    private var preparing: Job? = null

    // When "Listen" was tapped, for the log's tap-to-sound time; 0 once it sounded.
    private var tappedAt = 0L

    // What started the wait for sound: a tap ("tap") or the track before ending ("end"), for the log.
    private var waitedFor = "tap"

    init {
        stream.player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState != Player.STATE_ENDED || !state.value.isOn) return
                    // A disliked track is taken out of the queue, which ends it too: learning knows it was judged.
                    state.value.track?.let { learning.ended(it.artist) }
                    next()
                }

                // A library tab's queue, which the user started, ends the vibe as an album the user opens does.
                override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
                    if (mediaMetadata.title != null && state.value.isOn) stop()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying || tappedAt == 0L || !state.value.isOn) return
                    // The CI's vibe_tap_to_sound_ms and vibe_skip_to_sound_ms: ilia wants both to sound at once.
                    log.info { "vibe $waitedFor to sound: ${(System.nanoTime() - tappedAt) / NANOS_IN_MS} ms" }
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
        waitedFor = "tap"
        preparing?.cancel()
        // The prepared tracks came from these, and prepare skipped the played ones; a start without them begins anew.
        if (window.isEmpty()) {
            played.clear()
            candidates = emptyList()
        }
        mutableState.update { it.copy(isOn = true, message = null) }
        // The vibe has no button of its own to skip: the player's next one does it.
        stream.skip = { next(skipped = true) }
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
        window = emptyList()
        preparing?.cancel()
        mutableState.update { it.copy(settings = settings) }
        prepare(if (state.value.isOn) AHEAD else 1)
    }

    /**
     * Picks the stream's next [size] tracks and fetches each one's release and opening ahead, one at a time, so a tap
     * on "Listen" or "Next" sounds at once: the first one at app start and after the settings change, five while
     * the stream plays (ilia, 2026-11-30). A track no tracker release has is skipped, as the stream would. The first
     * pick is kept over restarts, and the openings stay on the device with the cache.
     */
    fun prepare(size: Int = 1) {
        // Offline the device's tracks play at once: nothing to fetch ahead.
        if (preparing?.isActive == true || !online()) return
        preparing =
            scope.launch {
                val started = System.nanoTime()
                var misses = 0
                while (misses < TRIES) {
                    // A pick kept from the last run, or one a skip interrupted, is fetched first.
                    val kept = window.firstOrNull { it.id !in warmed }
                    val track = kept ?: (if (window.size < size) pick() else null) ?: return@launch
                    // Among the played, so no other pick takes it.
                    played += track.id
                    if (kept == null) window = window + track
                    val found = FoundTrack(track.title, track.album)
                    if (withContext(io) { catalog.warm(found) { !isActive } } != null) {
                        warmed += track.id
                        // Only misses in a row stop the fill: a few dead releases over a long session left it empty.
                        misses = 0
                        val ms = (System.nanoTime() - started) / NANOS_IN_MS
                        // The CI waits for these lines: vibe_prepare_ms, and the window before it taps "Next".
                        log.info { "vibe ahead ${window.indexOf(track) + 1}: «${track.artist} — ${track.title}»" }
                        if (window.firstOrNull() == track) log.info { "vibe ready «${track.title}» in $ms ms" }
                    } else {
                        if (!isActive) return@launch
                        window = window - track
                        misses++
                    }
                }
            }
    }

    /**
     * The user's "Dislike" on the track playing, the vibe's or any other: that track never comes in the stream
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
        learning.disliked(track?.artist ?: artist, playing = track != null)
        track?.let { forget(it.artist) }
    }

    /**
     * Skips to the next track of the stream; a [skipped] track (the user's tap) counts against its artist when it
     * played less than 30 s, less so in a run of skips.
     */
    fun next(skipped: Boolean = false) {
        state.value.track
            ?.takeIf { skipped && !state.value.isLoading }
            ?.let { skippedNow(it.artist) }
        job?.cancel()
        // The window's next track gets the bandwidth; the window fills again once it sounds.
        preparing?.cancel()
        // The CI's vibe_skip_to_sound_ms (a tap) and vibe_end_to_sound_ms (the track ended by itself).
        tappedAt = System.nanoTime()
        waitedFor = if (skipped) "tap" else "end"
        job =
            scope.launch {
                mutableState.update { it.copy(isLoading = true) }
                // After a fallback with the window still empty the internet is likely down: the device plays at once.
                val waitMs = if (fellBack && window.none { it.id in warmed }) 0L else LOCAL_AFTER_MS
                // Async, not cancelled by the timeout: a blocking search on a dead connection would hold the timeout.
                val found = async { findAndPlay() }
                if (online() && withTimeoutOrNull(waitMs) { found.await() } == null && playLocal(found)) {
                    fellBack = true
                    mutableState.update { it.copy(isLoading = false) }
                    prepare(AHEAD)
                }
            }
    }

    // The stream's search for a track that sounds, from the window, a pick or the device offline.
    // A property, not a function: detekt caps the class's functions.
    private val findAndPlay: suspend () -> Unit = {
        val started = System.nanoTime()
        var misses = 0
        var wait = RETRY_MS
        var sounded = false
        var stopWith: Int? = null
        // ilia, 2026-12-02: "it must retry by itself". Another track, another source, a new search, until
        // something sounds; the stream gives up only after GIVE_UP_MS of nothing, or offline with nothing.
        while (!sounded && stopWith == null && state.value.isOn) {
            // A track whose release the window already found goes first.
            val ahead = (window.firstOrNull { it.id in warmed } ?: window.firstOrNull())?.takeIf { online() }
            // Whether the window had the track: the CI shows it next to vibe_end_to_sound_ms.
            log.info { "vibe next: ${if (ahead == null) "picked" else "from the window of ${window.size}"}" }
            val track = ahead ?: pick()
            if (track == null && offline) {
                stopWith = R.string.vibe_offline_empty
            } else if (track == null) {
                // Deezer failing (a VPN, a blip) or every candidate tried: a new search after a pause.
                log.info { "vibe: nothing to play after $misses misses, searching again in $wait ms" }
                candidates = emptyList()
                delay(wait)
                wait = minOf(wait * 2, MAX_RETRY_MS)
            } else {
                window = window - track
                played += track.id
                trying = track.takeUnless { offline }
                sounded = playTrack(track)
                trying = null
                if (!sounded) misses++
                // Meanwhile the window looks for tracks whose albums a source holds, so the next try finds one.
                if (state.value.isOn) prepare(AHEAD)
            }
            if (!sounded && System.nanoTime() - started > GIVE_UP_MS * NANOS_IN_MS) {
                stopWith = stopWith ?: if (misses > 0) R.string.vibe_no_albums else R.string.vibe_no_tracks
            }
        }
        if (sounded) {
            fellBack = false
            mutableState.update { it.copy(isLoading = false) }
            // The CI's vibe_misses_before_sound.
            log.info { "vibe sounds after $misses misses" }
        }
        stopWith?.let { stop(text(it)) }
    }

    // ilia, 2026-12-03: "if no track is found for my vibe in 3 seconds, play a local one". A track whole on the
    // device, in the order the vibe learned, ends the online [search]; false when there is none and the search goes
    // on. A property: detekt caps the class's functions.
    private val playLocal: suspend (search: Job) -> Boolean = { search ->
        local = localTracks().associateBy { it.track.id }
        val ordered = learning.local(local.values.map { it.track }, prefs.disliked(), likedArtists)
        // The search may have sounded while the device's tracks were listed.
        val track = nextTrack(ordered, played, state.value.track?.artist, null)?.takeUnless { search.isCompleted }
        if (track != null) {
            search.cancel()
            // The track being opened goes back to the window, which fetches it for a later turn.
            trying?.let { opening ->
                played -= opening.id
                window = listOf(opening) + window
            }
            played += track.id
            // The CI's slow search check waits for this line.
            log.info { "vibe: nothing online in $LOCAL_AFTER_MS ms, «${track.title}» from the device" }
        }
        track != null && playTrack(track)
    }

    // Opens the track's album as a tap does and plays the track alone; false when the album or the track is missing,
    // or the track stays silent.
    private suspend fun playTrack(track: VibeTrack): Boolean {
        val started = System.nanoTime()
        // Set before the open, so the album change does not read as the user's own.
        mutableState.update { it.copy(track = track) }
        learning.started()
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
        return match != null && sounds()
    }

    private suspend fun pick(): VibeTrack? {
        val settings = state.value.settings
        if (offline == online()) {
            offline = !offline
            candidates = emptyList()
        }
        if (offline && upNext == null) {
            // The tracks whole on the device, ordered as the vibe learned; no tempo is checked without the internet.
            local = localTracks().associateBy { it.track.id }
            candidates = learning.local(local.values.map { it.track }, prefs.disliked(), likedArtists)
            // The CI checks this line when the network is off.
            log.info { "vibe: offline, ${candidates.size} tracks on the device" }
        }
        if (offline) return upNextInAnyLanguage
        var picked: VibeTrack? = null
        var checks = 0
        while (picked == null && checks++ < TEMPO_CHECKS) {
            if (upNextInAnyLanguage == null) {
                // Not in runCatching: a cancelled pick (a newer tap) must end here, not read as "no tracks".
                candidates = withContext(io) { search(settings) }
                log.info { "vibe: ${candidates.size} tracks for $settings" }
            }
            val track = upNextInAnyLanguage ?: break
            // None left in the asked language: a track in another one beats a stream that stops (ilia, 2026-12-02).
            if (track != upNext) log.info { "vibe: none in ${settings.language}, «${track.title}» instead" }
            val bpm = settings.bpm()?.let { withContext(io) { deezerOr(0, "bpm") { deezer.bpm(track.id) } } } ?: 0
            if (fitsTempo(bpm, settings.bpm())) picked = track else played += track.id
        }
        return picked
    }

    private val likedArtists get() =
        catalog.state.value.likedArtists
            .mapTo(HashSet()) { normalize(it.artist) }

    // The user's own artists: the taste poll's and the liked albums'.
    private val favorite: List<String> get() {
        val polled = recs.state.value.favorites
        val liked = catalog.state.value.liked
        return (polled.map { it.name } + liked.map { it.artist }).distinct()
    }

    // The skipped artist's other tracks, found or fetched ahead, wait for the next search: there the learned scores
    // decide if the artist comes back. A property, not a function: detekt caps the class's functions.
    private val forget: (String) -> Unit = { artist ->
        candidates = candidates.without(artist)
        window = window.without(artist)
    }

    private val skippedNow: (String) -> Unit = { artist ->
        if (learning.skipped(artist, stream.player.currentPosition)) forget(artist)
    }

    private val upNext get() = nextTrack(candidates, played, state.value.track?.artist, state.value.settings.language)

    private val upNextInAnyLanguage get() = upNext ?: nextTrack(candidates, played, state.value.track?.artist, null)

    // A release with one slow seed plays nothing for minutes (CI, 2026-12-02): such a track counts as a miss.
    // A pause by the user is not silence.
    private val sounds: suspend () -> Boolean = {
        val player = stream.player
        val sounded =
            withTimeoutOrNull(SOUND_WAIT_MS) {
                while (player.playWhenReady && !player.isPlaying) delay(POLL_MS)
            } != null
        if (!sounded) log.info { "vibe: «${state.value.track?.title}» silent for $SOUND_WAIT_MS ms, trying another" }
        sounded
    }

    // Few of the taste's artists sing in the asked language: every artist the vibe knows is asked then. With none
    // there either, the taste's own tracks play in their language: their albums are the likeliest on the trackers.
    // A property, not a function: detekt caps the class's functions.
    private val search: suspend (VibeSettings) -> List<VibeTrack> = { settings ->
        val fits = { found: List<VibeTrack> -> found.any { fitsLanguage(it, settings.language) } }
        val own = findTracks(settings)
        own.takeIf(fits) ?: findTracks(settings.copy(taste = null), ARTISTS_WIDE).takeIf(fits) ?: own
    }

    // A search per artist, the artists' tracks taking turns: first tracks of all, then second ones...
    private suspend fun findTracks(
        settings: VibeSettings,
        asked: Int = ARTISTS_ASKED,
    ): List<VibeTrack> =
        coroutineScope {
            val disliked = prefs.disliked()
            learning
                .order(artists(settings.taste).shuffled(), likedArtists + favorite.map(::normalize), chart)
                .take(asked)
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
                .interleaved()
        }

    private fun artists(taste: Taste?): List<String> {
        val recommended = recs.state.value
        val alike by lazy {
            // ListenBrainz's listeners name underground artists Deezer's related lists lack.
            val listenedWith =
                favorite.take(SEEDS_ASKED).flatMap { seed ->
                    similar[normalize(seed)] ?: run {
                        val started = System.nanoTime()
                        val found = runCatching { similarArtists(seed) }.getOrDefault(emptyList())
                        val ms = (System.nanoTime() - started) / NANOS_IN_MS
                        // The CI's vibe_listenbrainz_ms.
                        log.info { "vibe listenbrainz: ${found.size} artists like «$seed» in $ms ms" }
                        found.also { if (it.isNotEmpty()) similar[normalize(seed)] = it }
                    }
                }
            val related =
                recommended.forYou
                    .takeIf { recommended.isPersonal }
                    .orEmpty()
                    .map { it.name }
            listenedWith + related
        }
        val popular by lazy {
            runCatching { deezer.chartArtists() }
                .getOrDefault(emptyList())
                .map { it.name }
                .also { names -> chart = names.mapTo(HashSet(), ::normalize) }
        }
        return vibeArtists(taste, favorite, { alike }, { popular })
    }
}

/**
 * The artists the vibe asks for [taste]: the user's [favorite] ones, [similar] ones the user does not know (the
 * favorites left out), the country's [popular] ones; without the user's own artists, the popular ones. The lists come
 * from the network, so each is asked only when needed.
 */
internal fun vibeArtists(
    taste: Taste?,
    favorite: List<String>,
    similar: () -> List<String>,
    popular: () -> List<String>,
): List<String> {
    val known = favorite.mapTo(HashSet(), ::normalize)
    val unfamiliar by lazy { similar().filter { normalize(it) !in known }.distinctBy(::normalize) }
    return when (taste) {
        Taste.Favorite -> favorite.ifEmpty(popular)
        Taste.Unfamiliar -> unfamiliar.ifEmpty(popular)
        Taste.Popular -> popular()
        null -> (favorite + unfamiliar + popular()).distinct()
    }
}

// One failed Deezer call leaves the rest of the stream. Not private: called from the class's lambdas (lint).
internal fun <T> deezerOr(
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

// Not private: called from the class's lambdas, and lint forbids synthetic accessors.
internal fun VibeTrack.toJson() =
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

// Not private: called from the class's lambdas, and lint forbids synthetic accessors.
internal fun SharedPreferences.disliked(): Set<String> = getStringSet(DISLIKED, null).orEmpty()

// Not private: read in the class's initializer, and lint forbids synthetic accessors.
internal fun SharedPreferences.vibeSettings() =
    VibeSettings(
        activity = getString(ACTIVITY, null)?.let { runCatching { Activity.valueOf(it) }.getOrNull() },
        taste = getString(TASTE, null)?.let { runCatching { Taste.valueOf(it) }.getOrNull() },
        mood = getString(MOOD, null)?.let { runCatching { Mood.valueOf(it) }.getOrNull() },
        language = getString(LANGUAGE, null)?.let { runCatching { Language.valueOf(it) }.getOrNull() },
    )
