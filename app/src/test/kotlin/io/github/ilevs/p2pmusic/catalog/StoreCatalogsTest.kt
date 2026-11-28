package io.github.ilevs.p2pmusic.catalog

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class StoreCatalogsTest {
    @Test
    fun searchesDeezer() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody(DEEZER))
        val albums = Deezer(OkHttpClient(), server.url("/")).searchAlbums("слава кпсс")
        assertEquals(listOf(Album("deezer:42", "Трудно быть с Богом", "Слава КПСС", "", "https://e/250.jpg")), albums)
        assertEquals("/search/album", server.takeRequest().requestUrl?.encodedPath)
        server.shutdown()
    }

    @Test
    fun failsOnADeezerError() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"error":{"type":"Exception","message":"Quota limit exceeded"}}"""))
        val error = assertThrows(IOException::class.java) { Deezer(OkHttpClient(), server.url("/")).searchAlbums("x") }
        assertEquals("Deezer: Quota limit exceeded", error.message)
        server.shutdown()
    }

    @Test
    fun searchesITunes() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody(ITUNES))
        val albums = ITunes(OkHttpClient(), server.url("/")).searchAlbums("pink floyd")
        val dsotm = Album("itunes:7", "The Dark Side of the Moon", "Pink Floyd", "1973", "https://a/250x250bb.jpg")
        assertEquals(listOf(dsotm), albums)
        assertEquals("album", server.takeRequest().requestUrl?.queryParameter("entity"))
        server.shutdown()
    }

    @Test
    fun namesTheAlbumWithoutTheEdition() {
        assertEquals("Discovery", storeTitle("Discovery"))
        assertEquals("OK Computer", storeTitle("OK Computer (Remastered) [Deluxe Edition]"))
        assertEquals("Этажи", storeTitle("Этажи - EP"))
        assertEquals("(What's the Story) Morning Glory?", storeTitle("(What's the Story) Morning Glory?"))
        assertEquals("(Untitled)", storeTitle("(Untitled)"))
    }

    @Test
    fun mergesCatalogsInTurnAndShowsEachAlbumOnce() {
        val mb = listOf(Album("1", "Группа крови", "Кино", "1988"), Album("2", "Tribute", "Разные", ""))
        val itunes = listOf(Album("itunes:3", "Группа Крови", "КИНО", "1988"), Album("itunes:4", "Звезда", "Кино", ""))
        val deezer = listOf(Album("deezer:5", "Чёрный альбом", "Кино", ""))
        assertEquals(listOf("1", "deezer:5", "2", "itunes:4"), mergeAlbums(listOf(mb, itunes, deezer)).map { it.id })
        assertEquals(emptyList<Album>(), mergeAlbums(emptyList()))
        val undated = Album("deezer:6", "The Dark Side of the Moon", "Pink Floyd", "")
        val dated = Album("7", "The Dark Side of the Moon", "Pink Floyd", "1973")
        val reissue = dated.copy(id = "itunes:8", year = "2011")
        val merged = mergeAlbums(listOf(listOf(undated), listOf(reissue), listOf(dated)))
        assertEquals(listOf(undated.copy(year = "1973")), merged)
    }

    @Test
    fun searchesDiscogs() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody(DISCOGS))
        val albums = Discogs(OkHttpClient(), server.url("/")).searchAlbums("burial untrue")
        assertEquals(
            listOf(
                Album("discogs:1234", "Untrue", "Burial", "2007", "https://i.discogs.com/c.jpg"),
                Album("discogs:5", "Live - Paris", "Some Band", ""),
            ),
            albums,
        )
        assertEquals("master", server.takeRequest().requestUrl?.queryParameter("type"))
        server.shutdown()
    }

    @Test
    fun searchesNetEase() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody(NETEASE))
        val albums = NetEase(OkHttpClient(), server.url("/")).searchAlbums("utada hikaru first love")
        assertEquals(
            listOf(
                Album("netease:9", "First Love", "宇多田ヒカル", "1999", "https://p1.music.126.net/a.jpg"),
                Album("netease:10", "Single", "", ""),
            ),
            albums,
        )
        assertEquals("10", server.takeRequest().requestUrl?.queryParameter("type"))
        assertEquals(emptyList<Album>(), parseNetEaseAlbums("""{"result":{},"code":200}"""))
        server.shutdown()
    }

    private companion object {
        val DISCOGS =
            """
            {"pagination":{"page":1},"results":[
            {"id":1234,"title":"Burial (2) - Untrue (Deluxe)","year":"2007",
            "cover_image":"https://i.discogs.com/c.jpg"},
            {"id":5,"title":"Some Band - Live - Paris"}]}
            """.trimIndent()
        val NETEASE =
            """
            {"result":{"albums":[{"id":9,"name":"First Love","artist":{"name":"宇多田ヒカル"},
            "publishTime":921196800000,"picUrl":"http://p1.music.126.net/a.jpg"},{"id":10,"name":"Single"}]},"code":200}
            """.trimIndent()
        val DEEZER =
            """
            {"data":[{"id":42,"title":"Трудно быть с Богом (Deluxe)","cover_medium":"https://e/250.jpg",
            "artist":{"id":1,"name":"Слава КПСС"},"record_type":"album"}],"total":1}
            """.trimIndent()
        val ITUNES =
            """
            {"resultCount":1,"results":[{"wrapperType":"collection","collectionId":7,
            "collectionName":"The Dark Side of the Moon (2011 Remaster)","artistName":"Pink Floyd",
            "releaseDate":"1973-03-01T08:00:00Z","artworkUrl100":"https://a/100x100bb.jpg"}]}
            """.trimIndent()
    }
}
