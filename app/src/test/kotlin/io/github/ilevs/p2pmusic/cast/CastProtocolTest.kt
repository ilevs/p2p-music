package io.github.ilevs.p2pmusic.cast

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastProtocolTest {
    private val media = CastMedia("http://10.0.0.2:1234/a.flac", "audio/flac", "flac", "Time & <Money>", "Album", null)

    @Test
    fun castMessagesRoundTrip() {
        val message = CastMessage("sender-0", "receiver-0", "urn:x-cast:com.google.cast.media", "{\"type\":\"PING\"}")
        assertEquals(message, decodeCastMessage(encodeCastMessage(message)))
        val long = message.copy(payload = "x".repeat(1_000))
        assertEquals(long, decodeCastMessage(encodeCastMessage(long)))
    }

    @Test
    fun readsSsdpAnswers() {
        val answer =
            "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation: http://192.168.1.5:9197/dmr\r\n" +
                "ST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n"
        assertEquals("urn:schemas-upnp-org:service:AVTransport:1" to "http://192.168.1.5:9197/dmr", parseSsdp(answer))
        assertNull(parseSsdp("NOTIFY * HTTP/1.1\r\nNT: upnp:rootdevice\r\n\r\n"))
    }

    @Test
    fun convertsDlnaTimes() {
        assertEquals("1:02:03", formatHms(3_723_000))
        assertEquals(3_723_000L, parseHms("1:02:03"))
        assertEquals(3_000L, parseHms("0:00:03.500"))
        assertNull(parseHms("NOT_IMPLEMENTED"))
    }

    @Test
    fun escapesTheTitleInDlnaMetadata() {
        val metadata = didl(media)
        assertTrue(metadata, metadata.contains("<dc:title>Time &amp; &lt;Money&gt;</dc:title>"))
        assertTrue(metadata, metadata.contains("protocolInfo=\"http-get:*:audio/flac:"))
    }

    @Test
    fun drivesADlnaTvBySoap() {
        MockWebServer().use { tv ->
            repeat(4) { tv.enqueue(MockResponse()) }
            tv.enqueue(MockResponse().setBody("<s:Envelope><RelTime>0:01:05</RelTime></s:Envelope>"))
            val renderer = DlnaRenderer("TV", "127.0.0.1", tv.url("/control").toString(), OkHttpClient())
            renderer.load(media, 60_000)
            val actions = List(4) { requireNotNull(tv.takeRequest().getHeader("SOAPACTION")).substringAfter('#') }
            assertEquals(listOf("Stop\"", "SetAVTransportURI\"", "Play\"", "Seek\""), actions)
            assertEquals(65_000L, renderer.positionMs())
        }
    }

    @Test
    fun knowsTheFormatsTvsPlay() {
        assertEquals("audio/flac", mime("flac"))
        assertEquals("audio/mpeg", mime("mp3"))
        assertEquals("audio/mpeg", mime(""))
    }
}
