package io.github.ilevs.peerlude.catalog

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val RAW_CHARS = 400

/** The vibe's Deezer searches against deezer.com: an artist's tracks, and the same in a tempo. */
class VibeLiveTest {
    @Test
    fun findsAnArtistsTracksInATempo() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val client = OkHttpClient()
        // Raw answers of the query forms, to see which of them Deezer still serves.
        listOf(
            "search" to "artist:\"Pink Floyd\"",
            "search/track" to "artist:\"Pink Floyd\"",
            "search" to "Pink Floyd",
            "search" to "artist:\"Pink Floyd\" bpm_min:40 bpm_max:100",
        ).forEach { (path, q) ->
            val url =
                "https://api.deezer.com/"
                    .toHttpUrl()
                    .newBuilder()
                    .addPathSegments(path)
                    .addQueryParameter("q", q)
                    .addQueryParameter("limit", "2")
                    .build()
            println("Deezer $url: ${getText(client, url, "Deezer").take(RAW_CHARS)}")
        }
        val deezer = DeezerArtists(client)
        val any = deezer.searchTracks(VibeSettings().trackQuery("Pink Floyd"))
        val calm = deezer.searchTracks(VibeSettings(mood = Mood.Calm).trackQuery("Pink Floyd"))
        println("METRIC vibe_artist_tracks=${any.size}")
        println("METRIC vibe_artist_calm_tracks=${calm.size}")
        println("Vibe: ${any.take(3).map { "${it.artist} — ${it.title}" }}, calm ${calm.take(3).map { it.title }}")
        assertTrue("No tracks by the artist", any.any { it.artist == "Pink Floyd" })
        assertTrue("No tracks by the artist in a calm tempo", calm.isNotEmpty())
    }
}
