package io.github.ilevs.peerlude.catalog

import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

// Tempos in beats per minute, checked against the bpm Deezer gives each track.
private val WAKING_UP_BPM = 90..120
private val ON_THE_ROAD_BPM = 100..135
private val WORKING_BPM = 70..110
private val WORKOUT_BPM = 125..190
private val FALLING_ASLEEP_BPM = 40..85
private val ENERGETIC_BPM = 120..200
private val CHEERFUL_BPM = 100..140
private val CALM_BPM = 40..100
private val SAD_BPM = 40..90

/** What the user does; each asks for its own tempo. */
enum class Activity(
    val bpm: IntRange,
) {
    WakingUp(WAKING_UP_BPM),
    OnTheRoad(ON_THE_ROAD_BPM),
    Working(WORKING_BPM),
    Workout(WORKOUT_BPM),
    FallingAsleep(FALLING_ASLEEP_BPM),
}

/** Whose music: the user's own artists, artists like them the user does not know, or the country's chart. */
enum class Taste { Favorite, Unfamiliar, Popular }

enum class Mood(
    val bpm: IntRange,
) {
    Energetic(ENERGETIC_BPM),
    Cheerful(CHEERFUL_BPM),
    Calm(CALM_BPM),
    Sad(SAD_BPM),
}

/** In the language of the phone, in other languages, or without words. */
enum class Language { Mine, Other, NoWords }

/** The vibe's settings; null is "any". */
data class VibeSettings(
    val activity: Activity? = null,
    val taste: Taste? = null,
    val mood: Mood? = null,
    val language: Language? = null,
)

/** The tempo the settings ask for: the activity's and the mood's together, the mood's when they do not meet. */
internal fun VibeSettings.bpm(): IntRange? {
    val a = activity?.bpm
    val m = mood?.bpm
    if (a == null || m == null) return a ?: m
    val both = maxOf(a.first, m.first)..minOf(a.last, m.last)
    return if (both.isEmpty()) m else both
}

/**
 * A Deezer search for [artist]'s tracks. Plain words: in CI the advanced `artist:"..." bpm_min:...` search found
 * nothing at all, so the tempo is checked per track instead.
 */
internal fun VibeSettings.trackQuery(artist: String): String =
    listOfNotNull(artist, "instrumental".takeIf { language == Language.NoWords }).joinToString(" ")

/** Whether a track of [bpm] fits the asked [tempo]; Deezer's 0 is an unknown tempo, which fits any. */
internal fun fitsTempo(
    bpm: Int,
    tempo: IntRange?,
) = bpm == 0 || tempo == null || bpm in tempo

private val Wordless = Regex("""instrumental|\binst\.?\)|без слов""", RegexOption.IGNORE_CASE)

/**
 * Whether [track] fits the settings' language. shortcut: judged by the alphabet of the artist and title against
 * the phone language's (Cyrillic, Latin, Han...), so English and Spanish look the same, and "without words" by
 * "instrumental" in the title; upgrade when a public catalog gives the lyrics' language.
 */
internal fun fitsLanguage(
    track: VibeTrack,
    language: Language?,
    locale: Locale = Locale.getDefault(),
): Boolean =
    when (language) {
        null -> true
        Language.NoWords -> Wordless.containsMatchIn(track.title)
        Language.Mine -> !Wordless.containsMatchIn(track.title) && sameScript(track, locale)
        Language.Other -> !Wordless.containsMatchIn(track.title) && !sameScript(track, locale)
    }

private fun sameScript(
    track: VibeTrack,
    locale: Locale,
) = script("${track.artist} ${track.title}") == script(locale.getDisplayLanguage(locale))

/** The alphabet most letters of [text] are in. */
internal fun script(text: String): Character.UnicodeScript? =
    text
        .filter(Char::isLetter)
        .groupingBy { Character.UnicodeScript.of(it.code) }
        .eachCount()
        .maxByOrNull { it.value }
        ?.key

/**
 * The next track of the stream from [candidates]: one not [played] yet that fits the language, artists taking
 * turns so one artist's top tracks do not fill the stream.
 */
internal fun nextTrack(
    candidates: List<VibeTrack>,
    played: Set<Long>,
    lastArtist: String?,
    language: Language?,
    locale: Locale = Locale.getDefault(),
): VibeTrack? {
    val fresh = candidates.filter { it.id !in played && fitsLanguage(it, language, locale) }
    return fresh.firstOrNull { it.artist != lastArtist } ?: fresh.firstOrNull()
}

/** A disliked track, kept as its artist and title: the stream never plays it again, under any id or release. */
internal fun dislikeKey(
    artist: String,
    title: String,
) = normalize(artist) + "|" + titleKey(title)

// A skip later than this says nothing against the track: the user heard enough to judge it.
internal const val EARLY_SKIP_MS = 30_000L

// A disliked track counts as this many early skips against its artist.
internal const val DISLIKE_WEIGHT = 3.0

// A liked artist starts as if this many of their tracks were heard to the end.
private const val LIKED_PRIOR = 3.0

// From this many skips in a row the user browses: each skip says less (Meggetto et al., CIKM 2021).
private const val BROWSING_RUN = 3
private const val BROWSING_WEIGHT = 0.3

/** What the user's listening says of an artist: tracks heard to the end ([plus]), skipped early or disliked ([minus]). */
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
        val x = sqrt(-2 * ln(1 - random.nextDouble())) * cos(2 * PI * random.nextDouble())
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
        .flatMap { byArtist.getValue(it).shuffled(random).withIndex() }
        .sortedBy { it.index }
        .map { it.value }
}
