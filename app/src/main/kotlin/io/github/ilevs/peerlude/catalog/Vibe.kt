package io.github.ilevs.peerlude.catalog

import java.util.Locale

/** What the user does; each asks for its own tempo. */
enum class Activity(
    val bpm: IntRange,
) {
    WakingUp(90..120),
    OnTheRoad(100..135),
    Working(70..110),
    Workout(125..190),
    FallingAsleep(40..85),
}

/** Whose music: the user's own artists, artists like them the user does not know, or the country's chart. */
enum class Taste { Favorite, Unfamiliar, Popular }

enum class Mood(
    val bpm: IntRange,
) {
    Energetic(120..200),
    Cheerful(100..140),
    Calm(40..100),
    Sad(40..90),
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

/** A Deezer advanced search for [artist]'s tracks in the settings' tempo and language. */
internal fun VibeSettings.trackQuery(artist: String): String =
    listOfNotNull(
        "artist:\"$artist\"",
        bpm()?.let { "bpm_min:${it.first} bpm_max:${it.last}" },
        "instrumental".takeIf { language == Language.NoWords },
    ).joinToString(" ")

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
