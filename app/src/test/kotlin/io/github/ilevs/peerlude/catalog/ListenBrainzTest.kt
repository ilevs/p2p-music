package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.system.measureTimeMillis

class ListenBrainzTest {
    @Test
    fun takesTheArtistNamedAsAskedNotANamesake() {
        val json =
            """
            {"artists":[{"id":"a1","name":"Radiohead Tribute"},{"id":"a2","name":"Radiohead"}]}
            """.trimIndent()
        assertEquals("a2", parseArtistId(json, "radiohead"))
        assertNull(parseArtistId("""{"artists":[]}""", "Radiohead"))
    }

    @Test
    fun readsTheRadiosArtistsWithoutTheSeed() {
        val json =
            """
            {"seed":[{"recording_mbid":"r0","similar_artist_mbid":"seed","similar_artist_name":"Radiohead"}],
             "b":[{"recording_mbid":"r1","similar_artist_mbid":"b","similar_artist_name":"Portishead",
                   "total_listen_count":10}],
             "c":[]}
            """.trimIndent()
        assertEquals(mapOf("b" to "Portishead"), parseRadioArtists(json, "seed"))
    }

    @Test
    fun readsListenersLeavingOutUnknownCounts() {
        val json =
            """
            [{"artist_mbid":"a","total_listen_count":5,"total_user_count":2},
             {"artist_mbid":"b","total_listen_count":null,"total_user_count":null}]
            """.trimIndent()
        assertEquals(mapOf("a" to 2L), parseListeners(json))
    }

    @Test
    fun findsArtistsLikeAnArtistLive() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        // LB Radio took over OkHttp's default 10 s to answer in CI (2026-12-03).
        val client = OkHttpClient.Builder().readTimeout(1, TimeUnit.MINUTES).build()
        val musicBrainz = MusicBrainz(client)
        val listenBrainz = ListenBrainz(client, musicBrainz)
        var similar = emptyList<String>()
        val ms = measureTimeMillis { similar = listenBrainz.similarArtists("Radiohead") }
        println("METRIC listenbrainz_similar_ms=$ms")
        println("METRIC listenbrainz_similar_artists=${similar.size}")
        println("ListenBrainz: like Radiohead $similar")
        assertTrue("ListenBrainz named no artists like Radiohead", similar.isNotEmpty())
        // How famous the kept artists are; the 10 most similar ones, kept before, had a median of 166423 users over
        // these seeds (measured in PR 116).
        val users =
            listOf("Radiohead", "Кино", "Portishead", "Burial", "Daft Punk").flatMap { seed ->
                val radio = listenBrainz.radio(checkNotNull(musicBrainz.artistId(seed)))
                val kept = listenBrainz.similarArtists(seed)
                listenBrainz.listeners(radio.filterValues { it in kept }.keys).values
            }
        println("METRIC listenbrainz_similar_median_users=${users.sorted().getOrNull(users.size / 2)}")
        println("METRIC listenbrainz_similar_under_1k_users=${users.count { it < UNDERGROUND_USERS }}")
    }
}

// Listeners under which an artist counts as underground on ListenBrainz.
private const val UNDERGROUND_USERS = 1000
