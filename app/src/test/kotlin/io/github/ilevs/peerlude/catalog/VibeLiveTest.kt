package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val TEMPOS_ASKED = 5

/** The vibe's Deezer calls against deezer.com: an artist's tracks, and their tempos. */
class VibeLiveTest {
    @Test
    fun findsAnArtistsTracksAndTheirTempos() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val deezer = DeezerArtists(OkHttpClient())
        val tracks = deezer.searchTracks(VibeSettings().trackQuery("Pink Floyd")).filter { it.artist == "Pink Floyd" }
        val bpms = tracks.take(TEMPOS_ASKED).map { deezer.bpm(it.id) }
        println("METRIC vibe_artist_tracks=${tracks.size}")
        println("METRIC vibe_tracks_with_bpm=${bpms.count { it > 0 }}/${bpms.size}")
        println("Vibe: ${tracks.take(TEMPOS_ASKED).map { it.title }.zip(bpms)}")
        assertTrue("No tracks by the artist", tracks.isNotEmpty())
    }
}
