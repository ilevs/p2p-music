package io.github.ilevs.peerlude.cast

import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private const val SEEDS = 6
private const val STEPS = 25
private const val RECOVERY_MS = 8_000L
private const val SILENT_TV_MS = 1_500L
private const val NANOS_PER_MS = 1_000_000L

private val steps =
    listOf(
        "play",
        "pause",
        "seek",
        "karaoke on",
        "karaoke off",
        "the same track again",
        "Wi-Fi drops",
        "the TV falls silent",
        "the player closed on the TV",
        "the TV switched off",
        "another TV picked",
        "nothing",
    )

/**
 * What a careless user and a flaky TV do to a cast, in random order: play, pause and seek at once, karaoke on and
 * off, the same track tapped twice, another TV picked mid-track, while the Wi-Fi drops, the TV falls silent, is
 * switched off or someone closes the player with the TV's remote. After every step the TV plays again by itself,
 * or the phone hears why it cannot. CI tested one careful path while the TV kept dropping for the owner.
 */
class CastChaosTest {
    private val track = ByteArray(200_000) { it.toByte() }
    private val media =
        MediaServer { _, position ->
            MediaStream(track.size - position, track.inputStream(position.toInt(), track.size - position.toInt()))
        }
    private val devices = mutableListOf<FakeCastDevice>()

    @After
    fun stop() = devices.forEach(FakeCastDevice::close)

    @Test
    fun aCastOutlivesACarelessUserAndAFlakyTv() {
        val trackUrl = media.publish("torrent://hash/1", "audio/flac", "flac", "127.0.0.1")
        val audio = CastMedia(trackUrl, "audio/flac", "flac", "Time", "Album", null)
        val videoUrl = media.publish("karaoke", "application/x-mpegURL", "m3u8", "127.0.0.1")
        val video = CastMedia(videoUrl, "application/x-mpegURL", "m3u8", "Karaoke", null, null, isLive = true)
        var worstMs = 0L
        for (seed in 1..SEEDS) {
            val random = Random(seed)
            var device = FakeCastDevice().also { devices += it }
            var renderer = GoogleCastRenderer("Fake TV", "127.0.0.1", device.port, SILENT_TV_MS)
            renderer.load(audio, 0)
            val done = mutableListOf<String>()
            repeat(STEPS) {
                val step = steps.random(random)
                done += step
                val started = System.nanoTime()
                // The controller sends taps the same way: a failed one is logged, the next status request heals.
                when (step) {
                    "play" -> {
                        runCatching { renderer.play() }
                    }

                    "pause" -> {
                        runCatching { renderer.pause() }
                    }

                    "seek" -> {
                        runCatching { renderer.seek(random.nextLong(0, 120_000)) }
                    }

                    "karaoke on" -> {
                        renderer.switchTo(video)
                    }

                    "karaoke off" -> {
                        renderer.switchTo(audio)
                    }

                    "the same track again" -> {
                        renderer.load(audio, 0)
                    }

                    "Wi-Fi drops" -> {
                        device.dropConnection()
                    }

                    "the TV falls silent" -> {
                        device.isSilent = true
                    }

                    "the player closed on the TV" -> {
                        device.closePlayer()
                        assertTrue("seed $seed: no reason after $done", saysWhy(renderer))
                        // The user picks the TV again.
                        renderer.load(audio, 0)
                    }

                    "the TV switched off" -> {
                        device.close()
                        device.dropConnection()
                        assertTrue("seed $seed: no reason after $done", saysWhy(renderer))
                    }
                }
                // Off, or another TV tapped in the list: the user picks a TV that is on, and the old one stops.
                if (step == "the TV switched off" || step == "another TV picked") {
                    val old = device
                    renderer.close()
                    device = FakeCastDevice().also { devices += it }
                    renderer = GoogleCastRenderer("Other TV", "127.0.0.1", device.port, SILENT_TV_MS)
                    renderer.load(audio, 0)
                    waitUntil(RECOVERY_MS) { !old.isPlaying }
                    assertTrue("seed $seed: the old TV still plays after $done", !old.isPlaying)
                }
                assertTrue("seed $seed: the TV does not play after $done", plays(renderer, device))
                worstMs = maxOf(worstMs, (System.nanoTime() - started) / NANOS_PER_MS)
            }
            renderer.close()
        }
        println("METRIC cast_chaos_steps=${SEEDS * STEPS}")
        println("METRIC cast_chaos_worst_recovery_ms=$worstMs")
    }

    private fun GoogleCastRenderer.switchTo(media: CastMedia) {
        close()
        load(media, 0)
    }

    // The controller asks for the position every 2 s; here as often as the wait checks.
    private fun plays(
        renderer: GoogleCastRenderer,
        device: FakeCastDevice,
    ): Boolean {
        waitUntil(RECOVERY_MS) { runCatching { renderer.positionMs() }.getOrNull() != null && device.isPlaying }
        return device.isPlaying
    }

    private fun saysWhy(renderer: GoogleCastRenderer): Boolean {
        var failed = false
        waitUntil(RECOVERY_MS) {
            failed = runCatching { renderer.positionMs() }.isFailure
            failed
        }
        return failed
    }
}
