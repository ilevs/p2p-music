package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.playback.OpenedAlbum
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The track names of a catalog album, in order: from the catalog it came from, else from Deezer's album of the
 * same artist and name, else, for a MusicBrainz release group, from its first release. Empty when none answers.
 * Each album's list is fetched once per run, and asked again only when no catalog answered.
 */
class Tracklists(
    private val musicBrainz: MusicBrainz,
    private val itunes: ITunes,
    private val deezer: Deezer,
    private val discogs: Discogs,
) {
    private val known = ConcurrentHashMap<String, CompletableFuture<List<String>>>()

    /** [album]'s track names; blocking, at most [waitMs] when another caller is already fetching them. */
    fun of(
        album: Album,
        waitMs: Long,
    ): List<String> {
        val mine = CompletableFuture<List<String>>()
        val fetching = known.putIfAbsent(album.id, mine)
        if (fetching == null) {
            val tracks = fetch(album)
            if (tracks.isEmpty()) known.remove(album.id)
            mine.complete(tracks)
        }
        return runCatching { (fetching ?: mine).get(waitMs, TimeUnit.MILLISECONDS) }.getOrDefault(emptyList())
    }

    private fun fetch(album: Album): List<String> {
        val id = album.id.substringAfter(':')
        val own =
            when (album.id.substringBefore(':', "")) {
                "deezer" -> deezer::tracks
                "itunes" -> itunes::tracks
                "discogs" -> discogs::tracks
                else -> null
            }
        // MusicBrainz allows a request a second and its first release may be any edition: Deezer is asked before it.
        return tracks { own?.invoke(id) }
            .ifEmpty { tracks { deezerTwin(album)?.let { deezer.tracks(it.id.substringAfter(':')) } } }
            .ifEmpty { tracks { if (own == null) musicBrainz.tracks(album.id) else null } }
    }

    // The album, not its single: "Wish You Were Here" listed the single's 3 tracks on 2026-11-29 (CI, API 36).
    private fun deezerTwin(album: Album): Album? =
        deezer.searchAlbums("${album.artist} ${album.title}", albumsFirst = true).firstOrNull {
            normalize(it.artist) == normalize(album.artist) && normalize(it.title) == normalize(album.title)
        }

    // One catalog failing only means the next one is asked.
    private fun tracks(fetch: () -> List<String>?): List<String> = runCatching(fetch).getOrNull().orEmpty()
}

/**
 * [opened]'s files as the catalog's [tracks] of [album]: in the catalog's order, each named after its track, then
 * the files no track matched under their own names, so a bonus track or a file the matcher missed still plays.
 */
internal fun withTracks(
    album: Album,
    tracks: List<String>,
    opened: OpenedAlbum,
): OpenedAlbum {
    // The release was picked for naming the artist (rankTorrents, soulseekFolders), though its name may not.
    val release = "${album.artist} ${opened.name}"
    val matched =
        tracks
            .mapNotNull { track ->
                val match = matchTrack(album.artist, track, release, opened.files)
                match?.let { it.file.copy(track = track, label = it.label) }
            }.distinctBy { it.index }
    val rest = opened.files.filter { file -> matched.none { it.index == file.index } }
    return opened.copy(files = matched + rest)
}
