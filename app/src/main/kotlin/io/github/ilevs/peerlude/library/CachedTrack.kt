package io.github.ilevs.peerlude.library

import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.SettingsStore
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.VibeTrack
import io.github.ilevs.peerlude.catalog.albumFiles
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.WholeFile
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.engine.wholeAudio
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.torrentAlbum
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A track whole on disk, and the catalog album it was opened as, if the history still has it. */
data class CachedTrack(
    val file: WholeFile,
    val album: Album?,
) {
    val title: String get() = AudioFile(file.ref.fileIndex, file.name, 0).title
}

/** [files] with the albums their torrents were opened as in [saved], by artist, album and track. */
fun cachedTracks(
    files: List<WholeFile>,
    saved: List<SavedAlbum>,
): List<CachedTrack> =
    files
        .map { file ->
            val audio = listOf(AudioFile(file.ref.fileIndex, file.name, 0))
            // A discography is opened as several albums: each track goes to the one it holds.
            val album =
                saved.firstOrNull { it.hash == file.ref.hash && albumFiles(it.album.title, file.torrent, audio).any() }
            CachedTrack(file, album?.album)
        }.sortedWith(
            compareBy({ it.album?.artist.orEmpty() }, { it.album?.title ?: it.file.torrent }, { it.file.name }),
        )

/** The tracks whole on the device, and forgets the finished ones deleted since. Main thread: it writes [done]. */
suspend fun SettingsStore.cachedTracks(engine: TorrentEngine): List<CachedTrack> {
    val before = done
    val files = withContext(Dispatchers.IO) { engine.wholeAudio(before) }
    // Tracks that finished while the list was made stay.
    done = files.mapTo(HashSet()) { it.ref.toUri() } + (done - before)
    return cachedTracks(files, library())
}

/** Whether the track's title, artist, album or release holds [query], as typed. */
fun CachedTrack.matches(query: String): Boolean =
    listOfNotNull(title, album?.artist, album?.title, file.torrent).any { it.contains(query.trim(), ignoreCase = true) }

/** The track as the vibe plays it offline: by its catalog album, else by its release's name with no artist. */
fun CachedTrack.toVibeTrack(): VibeTrack {
    val album = album ?: Album("local:${file.ref.hash}", file.torrent, "", "")
    val id =
        file.ref
            .toUri()
            .hashCode()
            .toLong()
    return VibeTrack(id, title, album.artist, album)
}

/** Plays [track] from the device, in the queue of its album; with [play] false only opens the album as [albumId]. */
fun StreamController.playCached(
    track: CachedTrack,
    albumId: String? = track.album?.id,
    play: Boolean = true,
) {
    val album = track.album
    val index = track.file.ref.fileIndex
    val file: (AudioFile) -> Boolean = { it.index == index }
    openAlbum(
        album?.coverUrl,
        albumId,
        album?.let { "${it.artist} — ${it.title}" },
        playFile = file.takeIf { play },
    ) {
        val handle = engine.handle(track.file.ref.hash)
        // The whole release when the album's own files, as the album screen finds them, leave the track out.
        val own = runCatching { torrentAlbum(handle, album?.title) }.getOrNull()
        own?.takeIf { opened -> opened.files.any { it.index == index } } ?: torrentAlbum(handle, null)
    }
}
