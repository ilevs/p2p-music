package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.logging.Logger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

// What the vibe learned of each artist, as JSON {normalized artist: [plus, minus]}.
private const val SCORES = "scores"
private const val MS_IN_S = 1000

private val log = Logger.getLogger("peerlude")

/**
 * What the vibe learns from the user's listening, kept by [save] over restarts: for each artist, tracks heard to
 * the end, skipped in the first 30 s and disliked. The artists are then ordered by [byTaste].
 */
internal class VibeLearning(
    private val scores: MutableMap<String, ArtistScore> = mutableMapOf(),
    /** Keeps the scores, as JSON. */
    private val save: (String) -> Unit = {},
) {
    // Whether the track playing was skipped or disliked, so its end does not count as heard; skips in a row.
    private var judged = false
    private var skipsInRow = 0

    // The session's counts, for the log and the CI's vibe_early_skip_rate.
    private var heard = 0
    private var earlySkips = 0

    /** A new track plays. */
    fun started() {
        judged = false
    }

    /** The track playing ended by itself: heard to the end, unless it was skipped or disliked. */
    fun ended(artist: String) {
        if (judged) return
        skipsInRow = 0
        heard++
        learn(artist, plus = 1.0)
    }

    /** The user skipped the track playing at [positionMs]: one in the first 30 s counts against its artist. */
    fun skipped(
        artist: String,
        positionMs: Long,
    ) {
        if (judged) return
        judged = true
        val weight = skipWeight(positionMs, ++skipsInRow)
        if (positionMs < EARLY_SKIP_MS) earlySkips++
        log.info { "vibe skip «$artist» at ${positionMs / MS_IN_S} s, weight $weight" }
        if (weight > 0) learn(artist, minus = weight)
    }

    /** The user disliked a track of [artist], the vibe's one [playing] or another. */
    fun disliked(
        artist: String,
        playing: Boolean,
    ) {
        if (playing) judged = true
        learn(artist, minus = DISLIKE_WEIGHT)
    }

    /** [artists] in the order the vibe asks them: see [byTaste]. */
    fun order(
        artists: List<String>,
        liked: Set<String>,
        random: Random = Random.Default,
    ) = byTaste(artists, scores, liked, random)

    /** The offline stream of [tracks]: see [localStream]. */
    fun local(
        tracks: List<VibeTrack>,
        disliked: Set<String>,
        liked: Set<String>,
    ) = localStream(tracks, disliked, scores, liked)

    private fun learn(
        artist: String,
        plus: Double = 0.0,
        minus: Double = 0.0,
    ) {
        val key = normalize(artist)
        val score = scores[key] ?: ArtistScore()
        scores[key] = ArtistScore(score.plus + plus, score.minus + minus)
        save(scores.toJson())
        val judgedTracks = heard + earlySkips
        // The CI reads the last line: vibe_early_skip_rate.
        log.info { "vibe learned «$key» ${scores[key]}; early skips $earlySkips of $judgedTracks" }
    }
}

/** The vibe's learning kept in these prefs. */
internal fun SharedPreferences.vibeLearning() = VibeLearning(scores().toMutableMap()) { edit { putString(SCORES, it) } }

// Broken or older data is no data: the vibe learns anew.
private fun SharedPreferences.scores(): Map<String, ArtistScore> =
    runCatching {
        val json = JSONObject(getString(SCORES, null) ?: "{}")
        json.keys().asSequence().associateWith {
            val pair = json.getJSONArray(it)
            ArtistScore(pair.getDouble(0), pair.getDouble(1))
        }
    }.getOrDefault(emptyMap())

internal fun Map<String, ArtistScore>.toJson() =
    JSONObject(mapValues { JSONArray(listOf(it.value.plus, it.value.minus)) }).toString()

// A skip later than this says nothing against the track: the user heard enough to judge it.
internal const val EARLY_SKIP_MS = 30_000L

// A disliked track counts as this many early skips against its artist.
internal const val DISLIKE_WEIGHT = 3.0

// A liked artist starts as if this many of their tracks were heard to the end.
private const val LIKED_PRIOR = 3.0

// From this many skips in a row the user browses: each skip says less (Meggetto et al., CIKM 2021).
private const val BROWSING_RUN = 3
private const val BROWSING_WEIGHT = 0.3

/** What listening says of an artist: tracks heard to the end ([plus]), skipped early or disliked ([minus]). */
internal data class ArtistScore(
    val plus: Double = 0.0,
    val minus: Double = 0.0,
)

/** How much a skip at [positionMs] counts against the track, the [skipsInRow]th skip in a row; 0 after 30 s. */
internal fun skipWeight(
    positionMs: Long,
    skipsInRow: Int,
): Double =
    when {
        positionMs >= EARLY_SKIP_MS -> 0.0
        skipsInRow >= BROWSING_RUN -> BROWSING_WEIGHT
        else -> 1.0
    }

/**
 * [artists] ordered by a draw from each one's Beta(1 + plus, 1 + minus) (Thompson sampling): an artist the user
 * skips comes later, but not never, and an artist never heard gets a fair chance. [liked] artists start ahead.
 */
internal fun byTaste(
    artists: List<String>,
    scores: Map<String, ArtistScore>,
    liked: Set<String>,
    random: Random = Random.Default,
): List<String> =
    artists
        .map { artist ->
            val key = normalize(artist)
            val score = scores[key] ?: ArtistScore()
            val prior = if (key in liked) LIKED_PRIOR else 0.0
            artist to beta(1 + score.plus + prior, 1 + score.minus, random)
        }.sortedByDescending { it.second }
        .map { it.first }

/** A draw from Beta([a], [b]), both at least 1, as the ratio of two Gamma draws. */
internal fun beta(
    a: Double,
    b: Double,
    random: Random,
): Double {
    val x = gamma(a, random)
    return x / (x + gamma(b, random))
}

private const val THIRD = 1.0 / 3
private const val NINE = 9.0
private const val CUBE = 3

// Marsaglia and Tsang's method, for a shape of at least 1.
private fun gamma(
    shape: Double,
    random: Random,
): Double {
    val d = shape - THIRD
    val c = 1 / sqrt(NINE * d)
    while (true) {
        val x = sqrt(2 * -ln(1 - random.nextDouble())) * cos(2 * PI * random.nextDouble())
        val v = (1 + c * x).pow(CUBE)
        if (v > 0 && ln(1 - random.nextDouble()) < x * x / 2 + d - d * v + d * ln(v)) return d * v
    }
}

/** A track whole on the device, for the vibe without the internet: [open] opens its album in the player. */
class LocalTrack(
    val track: VibeTrack,
    val fileIndex: Int,
    val open: () -> Unit,
)

/**
 * The vibe's offline stream from [tracks]: not [disliked], artists in [byTaste] order and taking turns, each
 * artist's tracks shuffled.
 */
internal fun localStream(
    tracks: List<VibeTrack>,
    disliked: Set<String>,
    scores: Map<String, ArtistScore>,
    liked: Set<String>,
    random: Random = Random.Default,
): List<VibeTrack> {
    val byArtist = tracks.filter { dislikeKey(it.artist, it.title) !in disliked }.groupBy { it.artist }
    return byTaste(byArtist.keys.toList(), scores, liked, random)
        .map { byArtist.getValue(it).shuffled(random) }
        .interleaved()
}
