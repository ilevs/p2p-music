package io.github.ilevs.peerlude.search

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InternetArchiveTest {
    private val server = MockWebServer().apply { start() }
    private val client = OkHttpClient()
    private val archive = InternetArchive({ client }, server.url("/"))

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun searchesAudioByCreatorAndTitleWithoutBreakingTheQuery() {
        server.enqueue(MockResponse().setBody(SEARCH))

        val found = archive.search("AC/DC", "Live: 1991")

        val url = server.takeRequest().requestUrl!!
        assertEquals("/advancedsearch.php", url.encodedPath)
        assertEquals(
            "mediatype:audio AND creator:(AC DC) AND title:(Live  1991) AND -access-restricted-item:true",
            url.queryParameter("q"),
        )
        assertEquals(listOf("ghosts", "slip"), found.map { it.id })
        assertEquals("Nine Inch Nails, Trent Reznor - Ghosts I-IV", found[0].title)
        // A title that names its creator already is not prefixed again.
        assertEquals("Nine Inch Nails - The Slip", found[1].title)
        assertEquals(ARCHIVE, found[0].source)
        assertEquals(1_000L, found[0].sizeBytes)
    }

    @Test
    fun listsLosslessTracksInOrderWithoutPrivateFiles() {
        server.enqueue(MockResponse().setBody(ITEM))

        val files = archive.files("ghosts")

        assertEquals("/metadata/ghosts", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals(
            listOf("CD1/01 Ghosts I.flac", "CD1/02 Ghosts II.flac", "10 Ghosts #10.flac"),
            files.map { it.name },
        )
        assertEquals(listOf(0, 1, 2), files.map { it.index })
        assertEquals(server.url("/download/ghosts/CD1/01%20Ghosts%20I.flac").toString(), files[0].uri)
        assertEquals(server.url("/download/ghosts/10%20Ghosts%20%2310.flac").toString(), files[2].uri)
        assertEquals(30_000_000L, files[0].size)
    }

    @Test
    fun fallsBackToMp3AndSkipsRestrictedItems() {
        server.enqueue(MockResponse().setBody(ITEM.replace("\"Flac\"", "\"WAVE\"")))
        server.enqueue(MockResponse().setBody("""{"metadata":{"access-restricted-item":"true"},"files":[]}"""))
        server.enqueue(MockResponse().setBody("{}"))

        assertEquals(listOf("01 Ghosts I.mp3"), archive.files("ghosts").map { it.name })
        assertTrue(archive.files("lending").isEmpty())
        assertTrue(archive.files("gone").isEmpty())
    }

    @Test
    fun fetchesOnlyTheOpening() {
        server.enqueue(MockResponse().setResponseCode(206).setBody("x".repeat(16)))

        archive.opening(server.url("/download/ghosts/01.flac").toString(), 16)

        assertEquals("bytes=0-15", server.takeRequest().getHeader("Range"))
    }

    private companion object {
        val SEARCH =
            """
            {"response":{"numFound":2,"docs":[
              {"identifier":"ghosts","title":"Ghosts I-IV","creator":["Nine Inch Nails","Trent Reznor"],
               "item_size":1000},
              {"identifier":"slip","title":"Nine Inch Nails - The Slip","creator":"Nine Inch Nails"}
            ]}}
            """.trimIndent()

        val ITEM =
            """
            {"metadata":{"identifier":"ghosts"},"files":[
              {"name":"10 Ghosts #10.flac","format":"Flac","size":"20000000"},
              {"name":"CD1/02 Ghosts II.flac","format":"Flac","track":"2/36","size":"25000000"},
              {"name":"CD1/01 Ghosts I.flac","format":"Flac","track":"01","size":"30000000"},
              {"name":"secret.flac","format":"Flac","track":"3","private":"true"},
              {"name":"01 Ghosts I.mp3","format":"VBR MP3","track":"01","source":"derivative"},
              {"name":"ghosts.jpg","format":"JPEG"}
            ]}
            """.trimIndent()
    }
}
