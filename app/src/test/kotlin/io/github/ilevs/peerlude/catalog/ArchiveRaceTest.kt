package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.playback.OpenedAlbum
import io.github.ilevs.peerlude.search.ARCHIVE
import io.github.ilevs.peerlude.search.InternetArchive
import io.github.ilevs.peerlude.search.SearchResult
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** The Internet Archive in the race of an album's sources: when it has the album, when it is slow, when it is down. */
class ArchiveRaceTest {
    private val album = Album("a", "Ghosts I-IV", "Nine Inch Nails", "2008")
    private val state = MutableStateFlow(CatalogState())
    private val server = MockWebServer().apply { start() }
    private val client = OkHttpClient.Builder().callTimeout(2, TimeUnit.SECONDS).build()
    private val archive = InternetArchive({ client }, server.url("/"))

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun anItemWithTheAlbumListsAndSendsItsOpening() {
        server.dispatcher = archiveWith { MockResponse().setResponseCode(206).setBody("opening") }
        val race = SourceRace(album, state) { false }
        race.raceArchive(archive) { emptyList() }

        val first = checkNotNull(race.next(WAIT_MS))
        assertEquals(ARCHIVE, first.pick.source)
        assertEquals(listOf("01 Ghosts I.flac", "02 Ghosts II.flac"), first.opened.files.map { it.name })
        assertTrue(checkNotNull(first.opened.files[0].uri).endsWith("/download/ghosts/01%20Ghosts%20I.flac"))
        assertEquals("ghosts", checkNotNull(race.firstStart(WAIT_MS)).pick.id)
        // The item another album's name is not a source; the album's own is in the picker.
        assertEquals(listOf(AutoSource.id, "ghosts"), state.value.sources.map { it.id })
    }

    @Test
    fun aSlowArchiveDoesNotHoldBackAFasterSource() {
        server.dispatcher =
            archiveWith { MockResponse().setResponseCode(206).setBody("opening").setBodyDelay(1, TimeUnit.SECONDS) }
        val race = SourceRace(album, state) { false }
        val peer = SearchResult("peer", "peer", "", 0, 0, 0, source = "peer")
        race.raceArchive(archive) { emptyList() }
        race.run("peer") { race.started(Lap(peer, OpenedAlbum(null, "peer", emptyList()))) }

        assertEquals(peer, race.firstStart(WAIT_MS)?.pick)
    }

    @Test
    fun aDownArchiveEndsItsRunWithItsReason() {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
            }
        val race = SourceRace(album, state) { false }
        race.raceArchive(archive) { emptyList() }

        assertNull(race.next(WAIT_MS))
        assertTrue(race.failure("Rutor"), race.failure("Rutor").contains("503"))
    }

    @Test
    fun anArchiveThatNeverAnswersTimesOut() {
        // Accepts connections (the system's backlog does) and never answers.
        ServerSocket(0).use { silent ->
            val unanswered = InternetArchive({ client }, "http://127.0.0.1:${silent.localPort}/".toHttpUrl())
            val race = SourceRace(album, state) { false }
            race.raceArchive(unanswered) { emptyList() }

            assertNull(race.next(WAIT_MS))
        }
    }

    @Test
    fun anItemThatIsNotTheAlbumDoesNotPlayForIt() {
        server.dispatcher = archiveWith { MockResponse().setResponseCode(206).setBody("opening") }
        // Its tracks are other songs.
        val other = SourceRace(album, state) { false }
        other.raceArchive(archive) { listOf("Alpha", "Beta", "Gamma", "Delta") }
        assertNull(other.next(WAIT_MS))
        // One song named after the album, the catalog's tracks unknown.
        server.dispatcher = archiveWith(ITEM.replace(Regex(""",\s*\{"name":"01[^}]*}"""), "")) { MockResponse() }
        val song = SourceRace(album, state) { false }
        song.raceArchive(archive) { emptyList() }
        assertNull(song.next(WAIT_MS))
        // Both are still listed, for the user to pick by hand.
        assertEquals(listOf(AutoSource.id, "ghosts"), state.value.sources.map { it.id })
    }

    // Answers the search with two items, one of them another album, the metadata with two FLAC tracks, and the
    // download of a file with [file].
    private fun archiveWith(
        item: String = ITEM,
        file: () -> MockResponse,
    ) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            return when {
                path == "/advancedsearch.php" -> MockResponse().setBody(SEARCH)
                path.startsWith("/metadata/") -> MockResponse().setBody(item)
                path.startsWith("/download/") -> file()
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private companion object {
        const val WAIT_MS = 5_000L

        val SEARCH =
            """
            {"response":{"docs":[
              {"identifier":"slip","title":"The Slip","creator":"Nine Inch Nails"},
              {"identifier":"ghosts","title":"Ghosts I-IV","creator":"Nine Inch Nails"}
            ]}}
            """.trimIndent()

        val ITEM =
            """
            {"files":[
              {"name":"02 Ghosts II.flac","format":"Flac","track":"2","size":"2"},
              {"name":"01 Ghosts I.flac","format":"Flac","track":"1","size":"1"}
            ]}
            """.trimIndent()
    }
}
