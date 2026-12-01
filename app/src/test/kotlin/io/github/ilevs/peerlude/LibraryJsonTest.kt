package io.github.ilevs.peerlude

import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.catalog.withLike
import io.github.ilevs.peerlude.ui.newestArtists
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryJsonTest {
    @Test
    fun savedAlbumsSurviveTheRoundTrip() {
        val albums =
            listOf(
                SavedAlbum(Album("1", "Группа крови", "Кино", "1988"), "a".repeat(HASH_LENGTH)),
                SavedAlbum(Album("2", "Untitled", "", ""), "b".repeat(HASH_LENGTH)),
            )
        assertEquals(albums, parseLibrary(JSONArray(albums.map { it.toJson() }).toString()))
    }

    @Test
    fun exportEntriesKeepExtraFields() {
        val saved = SavedAlbum(Album("deezer:1", "A", "B", "2000", "https://e/c.jpg"), "c".repeat(HASH_LENGTH))
        assertEquals(saved, saved.toJson().put("torrent", "ZDE6YWU=").toSavedAlbum())
    }

    @Test
    fun historyKeepsLikedAlbumsPastItsSize() {
        val history = (0..LIBRARY_LIMIT).map { SavedAlbum(Album("$it", "", "", ""), "$it") }
        assertEquals(history, trimHistory(history, setOf("$LIBRARY_LIMIT")))
        assertEquals(history.dropLast(1), trimHistory(history, emptySet()))
    }

    @Test
    fun aLikedArtistIsKeptOnceNewestFirst() {
        val wall = Album("1", "The Wall", "Pink Floyd", "1979")
        val kino = Album("2", "Группа крови", "Кино", "1988")
        val animals = Album("3", "Animals", "Pink Floyd", "1977")
        val liked = withLike(withLike(emptyList(), wall, true, Album::artist), kino, true, Album::artist)
        assertEquals(listOf(animals, kino), withLike(liked, animals, true, Album::artist))
        assertEquals(listOf(kino), withLike(liked, animals, false, Album::artist))
    }

    @Test
    fun likedTracksSurviveTheRoundTrip() {
        val tracks = listOf(LikedTrack(Album("1", "Группа крови", "Кино", "1988", "https://e/c.jpg"), "Звезда"))
        assertEquals(tracks, parseTracks(JSONArray(tracks.map { it.toJson() }).toString()))
    }

    @Test
    fun artistsAreListedOnceTheLastAddedFirst() {
        val wall = Album("1", "The Wall", "Pink Floyd", "1979")
        val kino = Album("2", "Группа крови", "Кино", "1988")
        val animals = Album("3", "Animals", "Pink Floyd", "1977")
        val queen = Album("4", "Jazz", "Queen", "1978")
        val added = mapOf("Pink Floyd" to 1L, "Кино" to 2L)
        // Kino came in last; an artist with no time (saved before times were kept) stays after, in list order.
        assertEquals(listOf(kino, wall, queen), newestArtists(listOf(wall, kino, animals, queen), added))
    }

    @Test
    fun likedAlbumsSurviveTheRoundTrip() {
        val albums = listOf(Album("1", "Группа крови", "Кино", "1988", "https://e/c.jpg"))
        assertEquals(albums, parseAlbums(JSONArray(albums.map { it.toJson() }).toString()))
    }

    @Test
    fun cacheSettingsTellPlayedTracksFromTheRest() {
        val hash = "d".repeat(HASH_LENGTH)
        val played = setOf("torrent://$hash/1")
        assertNull(UserSettings().keepFile(played))
        val playedOnly = requireNotNull(UserSettings(cacheDownloaded = false).keepFile(played))
        assertTrue(playedOnly(hash, 1))
        assertFalse(playedOnly(hash, 2))
        val downloadedOnly = requireNotNull(UserSettings(cachePlayed = false).keepFile(played))
        assertFalse(downloadedOnly(hash, 1))
        assertTrue(downloadedOnly(hash, 2))
    }

    private companion object {
        const val LIBRARY_LIMIT = 100
        const val HASH_LENGTH = 40
    }
}
