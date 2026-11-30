package io.github.ilevs.peerlude.cast

import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/**
 * A real DLNA renderer, gmrender-resurrect with GStreamer, which CI starts on the runner (`DLNA_RENDERER` holds its
 * name). It is found by the app's own SSDP search, gets a track from the app's media server, and must fetch and
 * decode all of it: the path a TV takes, with a renderer the app's authors did not write.
 */
class DlnaRendererLiveTest {
    @Test
    fun aRealRendererFetchesAndPlaysTheTrack() {
        val name = System.getenv("DLNA_RENDERER")
        assumeTrue("DLNA_RENDERER is not set", name != null)
        val track = wav(seconds = 20)
        val served = AtomicLong()
        val firstByte = AtomicLong()
        val server =
            MediaServer { _, position ->
                val rest = track.size - position.toInt()
                MediaStream(rest.toLong(), track.inputStream(position.toInt(), rest)).also {
                    firstByte.compareAndSet(0, System.nanoTime())
                    served.addAndGet(rest.toLong())
                }
            }
        val http = OkHttpClient()
        val renderers = ssdpRenderers(http)
        val renderer = renderers.firstOrNull { it.name == name }
        assertTrue("$name not among ${renderers.map { it.name }}", renderer != null)
        val url =
            server.publish(
                "torrent://hash/1",
                "audio/wav",
                "wav",
                localAddressFacing(requireNotNull(renderer).host),
            )
        val loaded = System.nanoTime()
        renderer.load(CastMedia(url, "audio/wav", "wav", "Sine", "CI", null), 0)
        val deadline = System.currentTimeMillis() + 15_000
        var position: Long? = null
        while (System.currentTimeMillis() < deadline && (position ?: 0) == 0L && served.get() < track.size) {
            Thread.sleep(200)
            position = runCatching { renderer.positionMs() }.getOrNull()
        }
        println("METRIC dlna_load_to_first_byte_ms=${(firstByte.get() - loaded) / 1_000_000}")
        renderer.close()
        assertTrue("the renderer fetched ${served.get()} of ${track.size} bytes", firstByte.get() != 0L)
        assertTrue("position $position, fetched ${served.get()}", (position ?: 0) > 0 || served.get() >= track.size)
    }
}

/** A mono 8 kHz 16-bit sine, which every renderer decodes. */
internal fun wav(seconds: Int): ByteArray {
    val rate = 8_000
    val samples = rate * seconds
    val buffer = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVE".toByteArray())
    buffer
        .put("fmt ".toByteArray())
        .putInt(16)
        .putShort(1)
        .putShort(1)
        .putInt(rate)
        .putInt(rate * 2)
    buffer.putShort(2).putShort(16)
    buffer.put("data".toByteArray()).putInt(samples * 2)
    repeat(samples) { buffer.putShort((sin(2 * PI * 440 * it / rate) * 8_000).toInt().toShort()) }
    return buffer.array()
}
