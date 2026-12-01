package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.isAudioFile
import io.github.ilevs.peerlude.playback.AudioFile
import java.text.Normalizer

/** A release file that holds a catalog track; [label] names the version ("live", "remaster") when not the original. */
data class TrackMatch(
    val file: AudioFile,
    val label: String? = null,
)

/**
 * The file of [title] by [artist] among the [files] of a release named [release], which may be a single, an album
 * or a whole discography: the file's own title must equal the track's once numbers, the artist, brackets, "feat."
 * and the alphabet are put aside, and the artist must be named in the file's path or the release's name, so
 * another artist's song of the same name does not play. The original wins; a live or remastered take is offered
 * with its label when there is no original; remixes, instrumentals and other versions only when asked for.
 */
fun matchTrack(
    artist: String,
    title: String,
    release: String,
    files: List<AudioFile>,
): TrackMatch? {
    val wanted = titleKey(title)
    // "Breathe (In the Air)" in the catalog is "Breathe In The Air" in a release (CI, 2026-11-30).
    val whole = looseKey(title).trim()
    val named = versions(title)
    // A remaster is the same recording: a store's "(2011 Remaster)" is served by the original file too.
    val asked = named - Version.Remaster
    val by = looseKey(artist)
    if (wanted.isBlank()) return null
    return files
        .asSequence()
        .filter { isAudioFile(it.name) && (by in looseKey(it.name) || by in looseKey(release)) }
        .mapNotNull { file ->
            val own = fileTitle(file.name, artist)
            if (titleKey(own) != wanted && looseKey(own).trim() != whole) return@mapNotNull null
            val extra = versions(own) - named
            when {
                !versions(own).containsAll(asked) -> null
                extra.isEmpty() -> TrackMatch(file)
                extra.all { it.offered } -> TrackMatch(file, extra.joinToString(", ") { it.label })
                else -> null
            }
        }.minByOrNull { if (it.label == null) 0 else 1 }
}

/** The track's own title in a file path: no folders, extension, track or disc number, or leading "Artist - ". */
internal fun fileTitle(
    path: String,
    artist: String,
): String {
    val name = path.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
    val parts = name.replace(TrackNumber, "").split(Dash)
    val by = titleKey(artist)
    val first = titleKey(parts[0])
    val namesArtist = by in first || first in by
    return if (parts.size > 1 && first.isNotBlank() && namesArtist) {
        parts.drop(1).joinToString(" - ")
    } else {
        parts.joinToString(" - ")
    }
}

/**
 * A title as a key: no brackets or "feat.", lower case, no accents, Cyrillic spelled in Latin letters, so
 * "Ты же не знаешь (Remix)" and "Ty Zhe Ne Znaesh" give one key.
 */
internal fun titleKey(title: String): String = looseKey(title.replace(Brackets, " ").replace(Featuring, " ")).trim()

// The words of [text] in Latin letters, padded with spaces so that " word " finds whole words only.
private fun looseKey(text: String): String {
    val plain = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD).replace(Marks, "")
    return normalize(plain.map { Latin[it] ?: it.toString() }.joinToString(""))
}

// The versions a title names; "Single Version", "Radio Edit" and the like are the same recording.
private fun versions(title: String): Set<Version> = Version.entries.filter { it.words.containsMatchIn(title) }.toSet()

private enum class Version(
    val words: Regex,
    val label: String,
    // Played when the original is missing, with the label: ilia's choice of 2026-11-29.
    val offered: Boolean = false,
) {
    Remix(Regex("remix|rmx|ремикс", RegexOption.IGNORE_CASE), "remix"),
    Live(Regex("""\blive\b|концерт|\bживь[её]м""", RegexOption.IGNORE_CASE), "live", offered = true),
    Remaster(Regex("remaster|ремастер", RegexOption.IGNORE_CASE), "remaster", offered = true),
    Instrumental(
        Regex("instrumental|инструментал|минус|karaoke|караоке", RegexOption.IGNORE_CASE),
        "instrumental",
    ),
    Acoustic(Regex("acoustic|акустич|unplugged|гитарн", RegexOption.IGNORE_CASE), "acoustic"),
    Demo(Regex("""\bdemo\b|\bдемо\b""", RegexOption.IGNORE_CASE), "demo"),
}

private val Brackets = Regex("""\s*(\([^()]*\)|\[[^\[\]]*])""")
private val Featuring = Regex("""\s(feat|ft|featuring|prod)\.?\s.*$""", RegexOption.IGNORE_CASE)

// "01", "01.", "1-03", "CD2 - 05", "13.-": the number before a track's title.
private val TrackNumber =
    Regex("""^\s*((cd|disc)\s*\d+\s*[-_. ]+)?(\d{1,2}[-.])?\d{1,3}(?!\d)\s*[-_.)\]]*\s*""", RegexOption.IGNORE_CASE)
private val Dash = Regex("""\s+[-–—]\s+""")
private val Marks = Regex("""\p{Mn}+""")

// Plain Latin spelling; "й" and "и" both give "i", which is how releases spell them.
private val Latin =
    """
    а-a б-b в-v г-g д-d е-e ж-zh з-z и-i й-i к-k л-l м-m н-n о-o п-p р-r с-s т-t у-u ф-f х-h ц-c ч-ch
    ш-sh щ-sch ъ- ы-y ь- э-e ю-yu я-ya і-i ї-i є-e
    """.trim().split(Regex("\\s+")).associate {
        it[0] to it.substring(2)
    }
