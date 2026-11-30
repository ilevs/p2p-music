package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.SoulseekFile
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.search.SearchResult
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class CatalogTest {
    @Test
    fun searchesReleaseGroups() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody(RELEASE_GROUPS))
        val albums = MusicBrainz(OkHttpClient(), server.url("/ws/2/")).searchAlbums("кино группа крови")
        assertEquals(listOf(Album("6a1c", "Группа крови", "Кино & Друзья", "1988")), albums)
        val request = server.takeRequest()
        assertTrue(request.getHeader("User-Agent").orEmpty().startsWith("Peerlude/"))
        assertEquals("/ws/2/release-group", request.requestUrl?.encodedPath)
        server.shutdown()
    }

    @Test
    fun retriesWhenRateLimited() {
        val server = MockWebServer().apply { start() }
        repeat(BUSY_ANSWERS) { server.enqueue(MockResponse().setResponseCode(503)) }
        server.enqueue(MockResponse().setBody(RELEASE_GROUPS))
        val albums = MusicBrainz(OkHttpClient(), server.url("/ws/2/"), retryDelayMs = 0).searchAlbums("кино")
        assertEquals(1, albums.size)
        assertEquals(BUSY_ANSWERS + 1, server.requestCount)
        server.shutdown()
    }

    @Test
    fun retriesWhenThereIsNoAnswer() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setBody(RELEASE_GROUPS))
        val impatient = OkHttpClient.Builder().readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        val albums = MusicBrainz(impatient, server.url("/ws/2/"), retryDelayMs = 0).searchAlbums("кино")
        assertEquals(1, albums.size)
        assertEquals(2, server.requestCount)
        server.shutdown()
    }

    @Test
    fun ranksTheAlbumThenDiscographiesThenTheRestAndSkipsDeadReleases() {
        val album = Album("1", "Группа крови", "Кино", "1988")
        val discography = result("1", "Кино - Дискография (1982-1990) MP3", seeds = 90)
        val albumRelease = result("2", "Кино - Группа крови - 1988 (FLAC)", seeds = 5)
        val dead = result("3", "Кино - Группа крови (remaster)", seeds = 0)
        val other = result("4", "Кинопленка - Группа крови", seeds = 50)
        // The artist's most seeded release is another album: ilia got "Бутер Бродский 2" for
        // "Трудно быть с Богом" on 2026-11-28. It is looked into last, never played as the album.
        val hit = result("5", "Кино - 1989 - Звезда по имени Солнце [FLAC]", seeds = 900)
        assertEquals(
            listOf(albumRelease, discography, hit),
            rankTorrents(album, listOf(hit, discography, albumRelease, dead, other)),
        )
        assertEquals(emptyList<SearchResult>(), rankTorrents(album, listOf(dead, other)))
        val hiRes = result("7", "Кино - Группа крови - 1988 [FLAC 24-192]", seeds = 50)
        assertEquals(listOf(albumRelease, hiRes), rankTorrents(album, listOf(hiRes, albumRelease)))
        // The TV check of PR 66 opened a Wembley 1974 live set and a 24/192 remaster for The Dark Side of the Moon.
        val live = result("8", "Кино - Группа крови (Live at Wembley 1988 - 2023 Master)", seeds = 60)
        val remaster = result("9", "Кино - Группа крови (1988-2023 Remaster)", seeds = 3)
        assertEquals(listOf(remaster, hiRes, live), rankTorrents(album, listOf(live, hiRes, remaster)))
        val surround = result("10", "Кино - Группа крови 5.1 (1988) FLAC", seeds = 50)
        assertEquals(listOf(albumRelease, surround), rankTorrents(album, listOf(surround, albumRelease)))
        // torrents-csv cut the "[24Bit-192Hz]" off a title: the size still tells.
        val cut = SearchResult("11", "Кино - Группа крови (1988) ", "", 1_900_000_000, seeds = 500, leeches = 0)
        assertEquals(listOf(albumRelease, cut), rankTorrents(album, listOf(cut, albumRelease)))
        // Leeches count too, a seed as four of them: 9 seeds and 8 leeches beat 10 seeds alone.
        val leeched = result("12", "Кино - Группа крови (1988) MP3", seeds = 9, leeches = 8)
        val seeded = result("13", "Кино - Группа крови (1988) FLAC", seeds = 10)
        assertEquals(listOf(leeched, seeded), rankTorrents(album, listOf(seeded, leeched)))
        // "ё" and "е" are the same letter to a tracker.
        val yo = Album("2", "Чёрный альбом", "Кино", "1990")
        assertTrue(namesAlbum(yo, result("6", "Кино - Черный альбом (1990)", seeds = 1)))
        assertFalse(namesAlbum(yo, hit))
    }

    @Test
    fun picksSoulseekFoldersWithAFreeSlotThenTheShortestQueueThenTheFastest() {
        val album = Album("1", "Группа крови", "Кино", "1988")

        fun file(
            user: String,
            path: String,
            slots: Int,
            speed: Int,
            queue: Int = 0,
        ) = SoulseekFile(user, path, 1, slots, speed, queue)
        val busy = file("busy", "Музыка\\Кино\\1988 Группа крови\\01 Группа крови.mp3", 0, 9_000_000)
        val slow2 = file("slow", "Кино\\Группа крови\\02 Закрой за мной дверь.mp3", 1, 100)
        val slow1 = file("slow", "Кино\\Группа крови\\01 Группа крови.mp3", 1, 100)
        val fast = file("fast", "Кино - Группа крови (1988)\\01.flac", 1, 5_000)
        val cover = file("fast", "Кино - Группа крови (1988)\\cover.jpg", 1, 5_000)
        val otherAlbum = file("other", "Кино\\Звезда по имени Солнце\\01 Группа крови.mp3", 1, 9_000)
        val otherArtist = file("cover", "Tribute\\Группа крови\\01.mp3", 1, 9_000)
        val queued = file("queued", "Кино\\Группа крови\\01.flac", 1, 50_000, queue = 12)
        assertEquals(
            listOf(listOf(fast), listOf(slow1, slow2), listOf(queued), listOf(busy)),
            soulseekFolders(album, listOf(busy, slow2, queued, slow1, fast, cover, otherAlbum, otherArtist)),
        )
    }

    @Test
    fun keepsOnlyTheAlbumFolderOfADiscography() {
        val first = AudioFile(0, "Кино/1988 - Группа крови/01 Группа крови.mp3", 1)
        val second = AudioFile(1, "Кино/1988 - Группа крови/02 Закрой за мной дверь.mp3", 1)
        val other = AudioFile(2, "Кино/1989 - Звезда по имени Солнце/01 Песня.mp3", 1)
        val all = listOf(first, second, other)
        assertEquals(listOf(first, second), albumFiles("Группа крови", "Кино - Дискография", all))
        // A release named after the album keeps its files whatever its folders are called.
        assertEquals(listOf(other), albumFiles("Чёрный альбом", "Кино - Чёрный альбом (1990)", listOf(other)))
    }

    @Test
    fun playsNothingFromAReleaseWithoutTheAlbum() {
        // ilia tapped "Джон Леннон" (1983) and got the top John Lennon release, another album, on 2026-11-28.
        val imagine = AudioFile(0, "John Lennon - Imagine (2023) FLAC/Disc 1/01. Crippled Inside.flac", 1)
        val release = "John Lennon - Imagine (2023) FLAC"
        assertEquals(emptyList<AudioFile>(), albumFiles("Джон Леннон", release, listOf(imagine)))
        assertEquals("01. Crippled Inside", imagine.title)
    }

    @Test
    fun ranksTheAlbumBeforeAnotherRecordNamedAfterIt() {
        val album = Album("1", "The Wall", "Pink Floyd", "1979")
        val rebuilt = result("1", "Pink Floyd - The Wall Rebuilt [2019] 4cd mp3", seeds = 110)
        val original = result("2", "Pink Floyd - The Wall (1979) [FLAC]", seeds = 12)
        val remaster = result("3", "Pink Floyd - The Wall - Remastered 2011", seeds = 30)
        assertEquals(listOf(remaster, original, rebuilt), rankTorrents(album, listOf(rebuilt, original, remaster)))
    }

    private fun result(
        id: String,
        title: String,
        seeds: Int,
        leeches: Int = 0,
    ) = SearchResult(id, title, "", 0, seeds, leeches)

    private companion object {
        const val TIMEOUT_MS = 200L
        const val BUSY_ANSWERS = 4
        val RELEASE_GROUPS =
            """
            {"release-groups": [{
              "id": "6a1c", "title": "Группа крови", "first-release-date": "1988-01-05",
              "artist-credit": [{"name": "Кино", "joinphrase": " & "}, {"name": "Друзья"}]
            }]}
            """.trimIndent()
    }
}
