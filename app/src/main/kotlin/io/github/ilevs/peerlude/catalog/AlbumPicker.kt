package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.engine.isAudioFile
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.search.SearchResult

/**
 * The tracker releases that may hold [album], the likeliest first: each must name the artist and have seeds;
 * one that names the album comes before discographies and collections, those before the artist's other
 * releases (most of them other albums). A live recording of a studio album and a hi-res release go after the rest
 * of their group, and inside each the most peers win, a seed counting as four leeches.
 */
internal fun rankTorrents(
    album: Album,
    results: List<SearchResult>,
): List<SearchResult> {
    val artist = normalize(album.artist)
    val studio = !Live.containsMatchIn(album.title)
    return results
        .filter { it.seeds > 0 && artist in normalize(it.title) }
        .sortedWith(
            compareByDescending<SearchResult> { namesAlbum(album, it) }
                // CI's track tap opened "The Wall Rebuilt [2019] 4cd", seeded best, for The Wall (2026-11-30).
                .thenByDescending { namesAlbumAlone(album, it) }
                // A remaster's "1973-2023" reads as a collection: the bonus is only for releases not naming the album.
                .thenByDescending { !namesAlbum(album, it) && Collection.containsMatchIn(it.title) }
                .thenBy { studio && Live.containsMatchIn(it.title) }
                .thenBy { HiRes.containsMatchIn(it.title) || namesAlbum(album, it) && it.sizeBytes > HI_RES_BYTES }
                // Leeches also hand out the pieces they have, the first tracks most of all, but less than seeds:
                // shortcut: the 4:1 weight is a guess, calibrate it from logged races (source-ranking-metric.md).
                .thenByDescending { it.seeds * SEEDS_PER_LEECH + it.leeches },
        )
}

/** Whether the release's title names [album] itself. */
internal fun namesAlbum(
    album: Album,
    result: SearchResult,
): Boolean = normalize(album.title) in normalize(result.title)

/**
 * Whether the release names [album] with nothing after its name that makes it another record, as "Rebuilt" or
 * "Redux" do: only a year, a format or an edition word may follow.
 */
internal fun namesAlbumAlone(
    album: Album,
    result: SearchResult,
): Boolean {
    val title = normalize(album.title)
    val name = normalize(result.title)
    val at = name.indexOf(title)
    if (at < 0) return false
    val next = name.substring(at + title.length).substringBefore(' ')
    return next.isEmpty() || next.first().isDigit() || EditionWord.matches(next)
}

/**
 * The files of [album] inside the torrent named [torrent], which may be a whole discography. When no folder
 * names the album, all files if the torrent itself does, else none: another album must not play in its place.
 */
internal fun albumFiles(
    album: String,
    torrent: String,
    files: List<AudioFile>,
): List<AudioFile> {
    val title = normalize(album)
    return files.filter { title in normalize(it.name) }.ifEmpty {
        if (title in normalize(torrent)) files else emptyList()
    }
}

/**
 * Soulseek folders that hold [album], one per user, tracks in order, ranked as [audioFolders]: the first track
 * should start in seconds.
 */
internal fun soulseekFolders(
    album: Album,
    files: List<SoulseekFile>,
): List<List<SoulseekFile>> {
    val artist = normalize(album.artist)
    val title = normalize(album.title)
    return audioFolders(files.filter { artist in normalize(it.path) && title in normalize(it.folder) })
        .distinctBy { it[0].user }
}

/**
 * The audio files of [files] by user and folder, tracks in order: a free upload slot first, then the shortest
 * queue (a free slot on paper still often means a queue), then the fastest.
 */
internal fun audioFolders(files: List<SoulseekFile>): List<List<SoulseekFile>> =
    files
        .filter { isAudioFile(it.name) }
        .groupBy { it.user to it.folder }
        .values
        .map { folder -> folder.sortedBy { it.name } }
        .sortedWith(
            compareByDescending<List<SoulseekFile>> { it[0].freeSlots > 0 }
                .thenBy { it[0].queue }
                .thenByDescending { it[0].speed },
        )

/** Enough answers to start racing: that many users with the album and a free slot. */
internal fun enoughToRace(
    album: Album,
    files: List<SoulseekFile>,
    users: Int,
): Boolean = soulseekFolders(album, files).count { it[0].freeSlots > 0 } >= users

// One album in 16-bit FLAC is under 0.6 GB. torrents-csv cut "[24Bit-192Hz]" off a title on 2026-11-29, and the
// 1.9 GB release was opened first.
private const val HI_RES_BYTES = 1_000_000_000L
private const val SEEDS_PER_LEECH = 4

private val NonWord = Regex("[^\\p{L}\\p{N}]+")

// Words after an album's name in a release of that same album: formats, editions, discs.
private val EditionWord =
    Regex(
        "remaster\\w*|deluxe|edition|expanded|anniversary|reissue|mono|stereo|bonus|limited|special|original|" +
            "flac|mp3|ape|wv|wavpack|alac|aac|ogg|opus|m4a|lossless|web|rip|vbr|cbr|kbps|cd|cds|disc|disk|lp|vinyl|" +
            "hd|hi|res|sacd|dsd|japan\\w*|live|album|ep|single|ремастер\\w*|издание|переиздание|винил|альбом|сингл",
    )

private val Live = Regex("\\blive\\b|концерт", RegexOption.IGNORE_CASE)

// "Дискография", "Discography", "Сборник", "Collection", "Антология", "Все альбомы", or a span of years.
private val Collection =
    Regex(
        "дискограф|discograph|сборник|collection|антолог|antholog|альбомы|albums|\\d{4}\\s*[-–]\\s*\\d{4}",
        RegexOption.IGNORE_CASE,
    )

// 24-bit and multichannel files take 3-6 times the bytes per second: on 2026-11-28 CI a 24-bit FLAC release
// streamed at 0.5 MB/s stopped to load after 11 s, and a 5.1 one stalled the next steps, where the 16-bit stereo
// release of the same album played on.
// 24-bit FLAC needs about 5 Mbit/s: a swarm that starts it fast still stalls it (TV check of PR 66, 24/192).
private val HiRes =
    Regex(
        "24[ -]?(bit|бит)|24[/-](44|48|88|96|176|192)|hi-?res|\\bdsd|sacd|\\b5\\.1\\b|surround|quadro",
        RegexOption.IGNORE_CASE,
    )

// Trackers and the catalog spell "ё" both ways.
internal fun normalize(text: String): String {
    val words = text.lowercase().replace('ё', 'е').replace(NonWord, " ")
    return " " + words.trim() + " "
}
