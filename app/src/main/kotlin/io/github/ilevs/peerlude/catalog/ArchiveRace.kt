package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.search.ARCHIVE
import io.github.ilevs.peerlude.search.InternetArchive
import io.github.ilevs.peerlude.search.OPENING_BYTES
import io.github.ilevs.peerlude.search.SearchResult

// Internet Archive items named after the album whose files are listed; the first that holds the album races.
private const val ARCHIVE_ITEMS_TRIED = 3

// Items listed among the album's sources: a famous album has dozens of uploads, and Soulseek's folders follow.
internal const val ARCHIVE_ITEMS_LISTED = 5

/**
 * Searches the Internet Archive and races the first item that holds the album (see [archiveAlbum]): its first
 * track's opening is fetched over HTTP, and the player streams the rest from archive.org. The items named after
 * the album join its sources. [tracks] are the catalog's track names of the album, empty when unknown.
 */
internal fun SourceRace.raceArchive(
    archive: InternetArchive,
    tracks: () -> List<String>,
) = run(ARCHIVE) {
    val found = archive.search(album.artist, album.title).filter { namesAlbum(album, it) }
    state.showOthers(album, found.take(ARCHIVE_ITEMS_LISTED))
    val lap = archiveAlbum(archive, album, found, tracks) ?: return@run
    listed(lap.pick, lap.opened)
    archive.opening(checkNotNull(lap.opened.files[0].uri), OPENING_BYTES)
    if (!isOver) started(lap)
}

/**
 * The first of [found] whose files hold [album]: at least half of its catalog [tracks], or, when they are unknown,
 * more than one file and a name with nothing after the album's but a year or a format. Items named after an album
 * are often one of its songs or a concert (CI, 2026-12-04: «Mutter» found a single track, «First Love» an
 * instrumental), and the album must not play from another record.
 */
internal fun archiveAlbum(
    archive: InternetArchive,
    album: Album,
    found: List<SearchResult>,
    tracks: () -> List<String>,
): Lap? =
    found.take(ARCHIVE_ITEMS_TRIED).firstNotNullOfOrNull { item ->
        val opened = OpenedAlbum(null, album.title, archive.files(item.id))
        val names = if (opened.files.isEmpty()) emptyList() else tracks()
        val holds =
            when {
                opened.files.isEmpty() -> false
                names.isEmpty() -> opened.files.size > 1 && namesAlbumAlone(album, item)
                else -> withTracks(album, names, opened).files.count { it.track != null } * 2 >= names.size
            }
        if (holds) Lap(item, opened) else null
    }
