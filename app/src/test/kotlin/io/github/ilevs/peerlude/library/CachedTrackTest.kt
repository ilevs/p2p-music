package io.github.ilevs.peerlude.library

import io.github.ilevs.peerlude.SavedAlbum
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.engine.TorrentRef
import io.github.ilevs.peerlude.engine.WholeFile
import org.junit.Assert.assertEquals
import org.junit.Test

class CachedTrackTest {
    private val hash = "a".repeat(HASH_LENGTH)
    private val first = Album("1", "Первый альбом", "Исполнитель", "2001")
    private val second = Album("2", "Second Album", "Исполнитель", "2003")

    private fun file(
        index: Int,
        name: String,
        modified: Long = 0L,
    ) = WholeFile(TorrentRef(hash, index), name, "Исполнитель - Дискография", modified)

    // A discography opened as two albums: each track shows under the album it belongs to, the rest under the release;
    // the newest downloaded first.
    @Test
    fun givesEachTrackTheAlbumItWasOpenedAsNewestFirst() {
        val files =
            listOf(
                file(0, "2003 - Second Album/01 Song.flac", modified = 2),
                file(1, "2001 - Первый альбом/01 Песня.mp3", modified = 3),
                file(2, "Live/01 Bootleg.mp3", modified = 1),
            )
        val tracks = cachedTracks(files, listOf(SavedAlbum(first, hash), SavedAlbum(second, hash)))
        assertEquals(listOf(first, second, null), tracks.map { it.album })
        assertEquals(listOf("01 Песня", "01 Song", "01 Bootleg"), tracks.map { it.title })
    }

    @Test
    fun matchesTitleArtistAlbumOrReleaseAsTyped() {
        val track = CachedTrack(file(1, "2001 - Первый альбом/01 Песня.mp3"), first)
        listOf("песня", "исполн", "ПЕРВЫЙ", "дискография ", "").forEach { assertEquals(it, true, track.matches(it)) }
        assertEquals(false, track.matches("Second"))
    }

    companion object {
        const val HASH_LENGTH = 40
    }
}
