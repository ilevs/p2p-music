package io.github.ilevs.peerlude.catalog

import java.util.Locale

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

/** The lists' items taking turns: the first of each, then the second of each... */
internal fun <T> List<List<T>>.interleaved(): List<T> =
    flatMap { it.withIndex() }.sortedBy { it.index }.map { it.value }

/** The tracks without [artist]'s: an artist skipped early waits for the stream's next search (Thompson draw). */
internal fun List<VibeTrack>.without(artist: String) = filterNot { normalize(it.artist) == normalize(artist) }
