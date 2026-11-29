package io.github.ilevs.p2pmusic.search

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentsCsvTest {
    private val server = MockWebServer().apply { start() }
    private val client = trackerHttpClient(proxy = null)
    private val source = TorrentsCsv(client = { client }, apiUrl = server.url("/service/search"))

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun searchesByQueryAndParsesMagnets() {
        server.enqueue(MockResponse().setBody(ANSWER))

        val results = source.search("Daft Punk Discovery")

        val request = server.takeRequest().requestUrl!!
        assertEquals("Daft Punk Discovery", request.queryParameter("q"))
        assertEquals(2, results.size)
        val first = results[0]
        assertEquals("Daft Punk - Discovery (2001) [FLAC] 88", first.title)
        assertEquals(222, first.seeds)
        assertEquals(4, first.leeches)
        assertEquals(472_000_000L, first.sizeBytes)
        assertTrue(first.magnet.startsWith("magnet:?xt=urn:btih:a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2&tr=udp"))
        assertEquals(0, results[1].seeds)
    }

    @Test
    fun answersNothingWithoutTorrents() {
        assertEquals(emptyList<SearchResult>(), parseTorrentsCsvSearch("""{"next": null}"""))
    }

    private companion object {
        // Trimmed from a real answer of 2026-11-29; the second torrent has no seed count.
        val ANSWER =
            """
            {"torrents": [
              {"infohash": "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2", "name": "Daft Punk - Discovery (2001) [FLAC] 88",
               "size_bytes": 472000000, "created_unix": 1252206000, "seeders": 222, "leechers": 4},
              {"infohash": "b1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2", "name": "Daft Punk - Discovery", "size_bytes": 5}
            ], "next": 2}
            """.trimIndent()
    }
}
