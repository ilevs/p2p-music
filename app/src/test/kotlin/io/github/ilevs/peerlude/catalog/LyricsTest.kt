package io.github.ilevs.peerlude.catalog

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsTest {
    @Test
    fun parsesLrc() {
        val lrc = listOf("[ar:Someone]", "[00:12.50]First", "[01:02.03][00:20]Again", "no time", "[00:30.00]")
        val lines = parseLrc(lrc.joinToString("\n"))
        val again = "Again"
        assertEquals(
            listOf(
                LyricLine(12_500, "First"),
                LyricLine(20_000, again),
                LyricLine(30_000, ""),
                LyricLine(62_030, again),
            ),
            lines,
        )
        assertEquals(-1, currentLine(lines, 1_000))
        assertEquals(1, currentLine(lines, 25_000))
        assertEquals(3, currentLine(lines, 99_000))
    }

    @Test
    fun picksTheRecordingOfTheSameLength() {
        val json =
            """
            [{"duration":200.0,"plainLyrics":"a","syncedLyrics":"[00:01.00]long"},
             {"duration":181.0,"plainLyrics":"a","syncedLyrics":"[00:01.00]close"},
             {"duration":180.0,"instrumental":true,"plainLyrics":null,"syncedLyrics":null}]
            """.trimIndent()
        assertEquals(Lyrics(listOf(LyricLine(1_000, "close")), synced = true), pickLyrics(json, 180_500))
    }

    @Test
    fun dropsTheTimesOfAnotherEdition() {
        val json = """[{"duration":200.0,"plainLyrics":null,"syncedLyrics":"[00:01.00]one\n[00:02.00]two"}]"""
        val untimed = Lyrics(listOf(LyricLine(0, "one"), LyricLine(0, "two")), synced = false)
        assertEquals(untimed, pickLyrics(json, 190_000))
        assertNull(pickLyrics("[]", 1))
        // lrclib.net sends records with no length, which must not break the pick.
        val noLength = """[{"duration":null,"plainLyrics":null,"syncedLyrics":"[00:01.00]words"}]"""
        assertEquals(Lyrics(listOf(LyricLine(0, "words")), synced = false), pickLyrics(noLength, 200_000))
    }

    @Test
    fun findsByArtistAndTitleOnce() {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""[{"duration":100,"syncedLyrics":"[00:05.00]hi"}]"""))
        val lrclib = LrcLib(OkHttpClient(), server.url("/"))
        val title = "Звезда по имени Солнце"
        val lyrics = lrclib.find("Кино", title, 100_000)
        assertEquals(Lyrics(listOf(LyricLine(5_000, "hi")), synced = true), lyrics)
        assertEquals(lyrics, lrclib.find("Кино", title, 100_000))
        val url = server.takeRequest().requestUrl
        assertEquals("/api/search", url?.encodedPath)
        assertEquals("Кино", url?.queryParameter("artist_name"))
        assertEquals(1, server.requestCount)
        server.shutdown()
    }

    @Test
    fun takesTheTitleOutOfAFileName() {
        assertEquals("Karma Police", trackTitle("06 - Karma Police", "Radiohead"))
        assertEquals("Karma Police", trackTitle("06. Radiohead - Karma Police", "Radiohead"))
        assertEquals("Paranoid Android", trackTitle("1-02 Paranoid_Android", "Radiohead"))
        assertEquals("1979", trackTitle("1979", "The Smashing Pumpkins"))
        assertEquals("Song - Remix", trackTitle("Song - Remix", "Someone"))
    }
}
