package io.github.ilevs.p2pmusic.catalog

import io.github.ilevs.p2pmusic.engine.SoulseekFile
import io.github.ilevs.p2pmusic.engine.isAudioFile
import io.github.ilevs.p2pmusic.playback.AudioFile
import io.github.ilevs.p2pmusic.search.SearchResult

/**
 * The tracker releases that may hold [album], the likeliest first: each must name the artist and have seeds;
 * one that names the album comes before discographies and collections, those before the artist's other
 * releases (most of them other albums); inside each group a hi-res release goes after the others, and then more
 * seeds win.
 */
internal fun rankTorrents(
    album: Album,
    results: List<SearchResult>,
): List<SearchResult> {
    val artist = normalize(album.artist)
    return results
        .filter { it.seeds > 0 && artist in normalize(it.title) }
        .sortedWith(
            compareByDescending<SearchResult> { namesAlbum(album, it) }
                .thenByDescending { Collection.containsMatchIn(it.title) }
                .thenBy { HiRes.containsMatchIn(it.title) }
                .thenByDescending { it.seeds },
        )
}

/** Whether the release's title names [album] itself. */
internal fun namesAlbum(
    album: Album,
    result: SearchResult,
): Boolean = normalize(album.title) in normalize(result.title)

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
 * Soulseek folders that hold [album], one per user, tracks in order: those with a free upload slot first,
 * then the fastest, since the first track should start in seconds.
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

/** The audio files of [files] by user and folder, tracks in order; a free upload slot first, then the fastest. */
internal fun audioFolders(files: List<SoulseekFile>): List<List<SoulseekFile>> =
    files
        .filter { isAudioFile(it.name) }
        .groupBy { it.user to it.folder }
        .values
        .map { folder -> folder.sortedBy { it.name } }
        .sortedWith(compareByDescending<List<SoulseekFile>> { it[0].freeSlots > 0 }.thenByDescending { it[0].speed })

/** Enough answers to start racing: that many users with the album and a free slot. */
internal fun enoughToRace(
    album: Album,
    files: List<SoulseekFile>,
    users: Int,
): Boolean = soulseekFolders(album, files).count { it[0].freeSlots > 0 } >= users

private val NonWord = Regex("[^\\p{L}\\p{N}]+")

// "Дискография", "Discography", "Сборник", "Collection", "Антология", "Все альбомы", or a span of years.
private val Collection =
    Regex(
        "дискограф|discograph|сборник|collection|антолог|antholog|альбомы|albums|\\d{4}\\s*[-–]\\s*\\d{4}",
        RegexOption.IGNORE_CASE,
    )

// 24-bit and multichannel files take 3-6 times the bytes per second: on 2026-11-28 CI a 24-bit FLAC release
// streamed at 0.5 MB/s stopped to load after 11 s, and a 5.1 one stalled the next steps, where the 16-bit stereo
// release of the same album played on.
private val HiRes =
    Regex("24[ -]?bit|hi-?res|24/\\d{2,3}|\\bdsd|sacd|\\b5\\.1\\b|surround|quadro", RegexOption.IGNORE_CASE)

// Trackers and the catalog spell "ё" both ways.
internal fun normalize(text: String): String {
    val words = text.lowercase().replace('ё', 'е').replace(NonWord, " ")
    return " " + words.trim() + " "
}
