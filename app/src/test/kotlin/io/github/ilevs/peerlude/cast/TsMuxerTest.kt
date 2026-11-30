package io.github.ilevs.peerlude.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TsMuxerTest {
    @Test
    fun crcIsMpeg2() = assertEquals(0x0376e6e7, crc32("123456789".toByteArray()))

    @Test
    fun framesBecomeWholePacketsWithCountersPerPid() {
        val packets = mutableListOf<ByteArray>()
        val muxer = TsMuxer { packets += it }
        muxer.video(ByteArray(1_000) { 1 }, ptsUs = 0, isKey = true)
        val frame = ByteArray(300)
        adtsHeader(frame, 44_100, 2)
        muxer.audio(frame, ptsUs = 23_220)
        assertTrue(packets.all { it.size == 188 && it[0] == 0x47.toByte() })
        val pids = packets.map { (it[1].toInt() and 0x1f shl 8) or (it[2].toInt() and 0xff) }
        // The tables before the key frame, then the frame over 6 packets, then the audio over 2.
        assertEquals(listOf(0, 0x1000) + List(6) { 0x100 } + List(2) { 0x101 }, pids)
        val videoCounters = packets.filterIndexed { i, _ -> pids[i] == 0x100 }.map { it[3].toInt() and 0x0f }
        assertEquals((0..5).toList(), videoCounters)
        // ADTS: sync word, LC at 44.1 kHz stereo, the frame's length.
        assertEquals(0xfff1, (frame[0].toInt() and 0xff shl 8) or (frame[1].toInt() and 0xff))
        assertEquals(
            300,
            (frame[3].toInt() and 3 shl 11) or (frame[4].toInt() and 0xff shl 3) or (frame[5].toInt() and 0xff shr 5),
        )
    }
}
