package io.github.ilevs.peerlude.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaServerTest {
    private val track = ByteArray(100_000) { it.toByte() }
    private val server =
        MediaServer { uri, position ->
            require(uri == "torrent://hash/1")
            MediaStream(track.size - position, track.inputStream(position.toInt(), track.size - position.toInt()))
        }
    private val url = server.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
    private val http = OkHttpClient()

    @Test
    fun servesTheWholeTrackWithDlnaHeaders() {
        val started = System.nanoTime()
        http.newCall(Request.Builder().url(url).build()).execute().use {
            val body = requireNotNull(it.body).byteStream()
            body.read()
            // The server's share of the TV's time to sound, for a track that is already on disk.
            println("METRIC cast_server_first_byte_ms=${(System.nanoTime() - started) / 1_000_000}")
            assertEquals(200, it.code)
            assertEquals("audio/flac", it.header("Content-Type"))
            assertEquals("Streaming", it.header("transferMode.dlna.org"))
            assertEquals(track.size - 1, body.readBytes().size)
        }
    }

    @Test
    fun servesARange() {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Range", "bytes=1000-1999")
                .build()
        http.newCall(request).execute().use {
            assertEquals(206, it.code)
            assertEquals("bytes 1000-1999/100000", it.header("Content-Range"))
            assertArrayEquals(track.copyOfRange(1000, 2000), requireNotNull(it.body).bytes())
        }
    }

    @Test
    fun servesAnOpenRangeToTheEnd() {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Range", "bytes=99000-")
                .build()
        http.newCall(request).execute().use {
            assertEquals("bytes 99000-99999/100000", it.header("Content-Range"))
            assertEquals(1000, requireNotNull(it.body).bytes().size)
        }
    }

    @Test
    fun refusesUnpublishedPaths() {
        val other = url.substringBeforeLast('/') + "/guess.flac"
        http.newCall(Request.Builder().url(other).build()).execute().use { assertEquals(404, it.code) }
    }

    @Test
    fun parsesRanges() {
        assertEquals(100L to null, parseRange("Range: bytes=100-"))
        assertEquals(100L to 199L, parseRange("Range: bytes=100-199"))
        assertEquals(null, parseRange("Range: bytes=-500"))
    }
}
