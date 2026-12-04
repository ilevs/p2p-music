package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.search.ARCHIVE
import io.github.ilevs.peerlude.search.InternetArchive
import io.github.ilevs.peerlude.search.OPENING_BYTES

// Internet Archive items named after the album whose files are listed; the first with free audio races.
private const val ARCHIVE_ITEMS_TRIED = 3

/**
 * Searches the Internet Archive and races the first item named after the album that has free audio: its first
 * track's opening is fetched over HTTP, and the player streams the rest from archive.org. The items found join
 * the album's sources.
 */
internal fun SourceRace.raceArchive(archive: InternetArchive) =
    run(ARCHIVE) {
        val found = archive.search(album.artist, album.title).filter { namesAlbum(album, it) }
        state.showOthers(album, found)
        val (pick, files) =
            found
                .take(ARCHIVE_ITEMS_TRIED)
                .firstNotNullOfOrNull { item -> archive.files(item.id).takeIf { it.isNotEmpty() }?.let { item to it } }
                ?: return@run
        val opened = OpenedAlbum(null, album.title, files)
        listed(pick, opened)
        archive.opening(checkNotNull(files[0].uri), OPENING_BYTES)
        if (!isOver) started(Lap(pick, opened))
    }
