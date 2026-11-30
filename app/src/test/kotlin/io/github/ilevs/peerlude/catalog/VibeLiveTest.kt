package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The vibe's Deezer searches against deezer.com: an artist's tracks, and the same in a tempo. */
class VibeLiveTest {
    @Test
    fun findsAnArtistsTracksInATempo() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val deezer = DeezerArtists(OkHttpClient())
        val any = deezer.searchTracks(VibeSettings().trackQuery("Pink Floyd"))
        val calm = deezer.searchTracks(VibeSettings(mood = Mood.Calm).trackQuery("Pink Floyd"))
        println("METRIC vibe_artist_tracks=${any.size}")
        println("METRIC vibe_artist_calm_tracks=${calm.size}")
        println("Vibe: ${any.take(3).map { "${it.artist} — ${it.title}" }}, calm ${calm.take(3).map { it.title }}")
        assertTrue("No tracks by the artist", any.any { it.artist == "Pink Floyd" })
        assertTrue("No tracks by the artist in a calm tempo", calm.isNotEmpty())
    }
}
