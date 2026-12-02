package io.github.ilevs.peerlude.library

import androidx.media3.common.MediaItem
import io.github.ilevs.peerlude.LikedTrack
import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.catalog.albumFiles
import io.github.ilevs.peerlude.catalog.coverUrl
import io.github.ilevs.peerlude.catalog.matchTrack
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.isAudioFile
import io.github.ilevs.peerlude.engine.toUri
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.queueItem
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.util.logging.Logger

// Shows in logcat under the tag "peerlude".
private val log = Logger.getLogger("peerlude")

/** The track as the queue of «На устройстве» holds it. */
fun CachedTrack.toQueueItem(): MediaItem =
    queueItem(
        file.ref.toUri(),
        title,
        file.name,
        album?.artist,
        album?.title ?: file.torrent,
        album?.coverUrl,
        album?.id,
    )

/**
 * The liked [tracks] as queue items, each from the release its album played from ([saved], the history), read from
 * the .torrent on the device; null for a track whose release is not there (Soulseek, or one the history forgot),
 * which then plays by its album as before. Blocking.
 */
fun TorrentEngine.likedItems(
    tracks: List<LikedTrack>,
    saved: List<SavedAlbum>,
): List<MediaItem?> {
    val releases = HashMap<String, Pair<String, List<AudioFile>>?>()
    val items =
        tracks.map { track ->
            val hash = saved.firstOrNull { it.album.id == track.album.id }?.hash ?: return@map null
            if (hash !in releases) {
                releases[hash] = runCatching { releaseAudio(File(torrentsDir, "$hash.torrent")) }.getOrNull()
            }
            val (name, files) = releases[hash] ?: return@map null
            val file = likedFile(track, name, files) ?: return@map null
            val album = track.album
            val uri = TorrentRef(hash, file.index).toUri()
            queueItem(uri, track.title, file.name, album.artist, album.title, album.coverUrl, album.id)
        }
    // Liked tracks whose release is not on the device play by their album, out of the queue: the log counts them.
    log.info { "liked queue: ${items.count { it != null }} of ${tracks.size} on the device" }
    return items
}

/** The file of [track] in a release [name]d so: by the title the player showed, else as the vibe matches tracks. */
internal fun likedFile(
    track: LikedTrack,
    name: String,
    files: List<AudioFile>,
): AudioFile? {
    val ofAlbum = albumFiles(track.album.title, name, files).ifEmpty { files }
    return ofAlbum.firstOrNull { it.title == track.title }
        ?: matchTrack(track.album.artist, track.title, name, ofAlbum)?.file
}

// The release's name and audio files, as listAudio lists an opened torrent's.
private fun releaseAudio(torrent: File): Pair<String, List<AudioFile>> {
    val info = TorrentInfo(torrent)
    val storage = info.files()
    val files =
        (0 until storage.numFiles())
            .filter { isAudioFile(storage.fileName(it)) }
            .map { AudioFile(it, storage.filePath(it), storage.fileSize(it)) }
            .sortedBy { it.name }
    return info.name() to files
}
