package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class RecommendationsTest {
    private val kino = Artist(1, "Кино")
    private val aquarium = Artist(2, "Аквариум")
    private val nautilus = Artist(3, "Наутилус Помпилиус")
    private val alisa = Artist(4, "Алиса")
    private val ddt = Artist(5, "ДДТ")

    @Test
    fun findsTheArtistByItsExactName() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody(ARTISTS))
        val found = DeezerArtists(OkHttpClient(), server.url("/")).find("кино")
        assertEquals(Artist(1, "Кино", "https://e-cdns/kino.jpg"), found)
        val url = server.takeRequest().requestUrl
        assertEquals("/search/artist", url?.encodedPath)
        assertEquals("кино", url?.queryParameter("q"))
        server.shutdown()
    }

    @Test(expected = IOException::class)
    fun failsOnDeezersErrorAnswer() {
        parseArtists("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""")
    }

    @Test
    fun keepsArtistsThroughJson() {
        val artists = listOf(Artist(1, "Кино", "https://e-cdns/kino.jpg"))
        assertEquals(artists, parseArtistList(artistsJson(artists)))
    }

    @Test
    fun ranksByTheSeedsAndTheirListsAndLeavesTheSeedsOut() {
        val related =
            mapOf(
                kino.id to listOf(alisa, aquarium, nautilus),
                aquarium.id to listOf(ddt, nautilus, kino),
            )
        // Алиса stands first for the newest seed; Наутилус gains from both seeds and passes ДДТ.
        assertEquals(listOf(alisa, nautilus, ddt), recommend(listOf(kino, aquarium), related))
    }

    @Test
    fun recommendsNothingWithoutSimilarArtists() {
        assertEquals(emptyList<Artist>(), recommend(listOf(kino), emptyMap()))
    }

    @Test
    fun putsSimilarArtistsRightAfterThePickedOne() {
        val poll = listOf(kino, aquarium)
        assertEquals(listOf(kino, alisa, ddt, aquarium), expandAfter(poll, kino, listOf(alisa, aquarium, ddt)))
        assertEquals(listOf(kino, aquarium, nautilus), expandAfter(poll, nautilus, listOf(nautilus)))
    }

    private companion object {
        val ARTISTS =
            """
            {"data":[
              {"id":7,"name":"Кино и Немцы","picture_medium":"https://e-cdns/other.jpg"},
              {"id":1,"name":"Кино","picture_medium":"https://e-cdns/kino.jpg"}
            ],"total":2}
            """.trimIndent()
    }
}
