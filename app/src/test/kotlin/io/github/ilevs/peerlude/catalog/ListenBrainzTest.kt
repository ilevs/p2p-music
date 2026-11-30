package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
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
        assertEquals(listOf("Portishead"), parseRadioArtists(json, "seed"))
    }

    @Test
    fun findsArtistsLikeAnArtistLive() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val client = OkHttpClient()
        var similar = emptyList<String>()
        val ms = measureTimeMillis { similar = ListenBrainz(client, MusicBrainz(client)).similarArtists("Radiohead") }
        println("METRIC listenbrainz_similar_ms=$ms")
        println("METRIC listenbrainz_similar_artists=${similar.size}")
        println("ListenBrainz: like Radiohead $similar")
        assertTrue("ListenBrainz named no artists like Radiohead", similar.isNotEmpty())
    }
}
