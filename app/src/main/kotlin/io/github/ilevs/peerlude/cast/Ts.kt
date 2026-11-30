// The numbers here are the bit fields of the MPEG-TS (ISO 13818-1) and ADTS headers, named in comments; a constant for
// each would only hide them from a reader holding the spec.
@file:Suppress("MagicNumber")

package io.github.ilevs.peerlude.cast

private const val PACKET = 188
private const val PAYLOAD = PACKET - 4
private const val PMT_PID = 0x1000
private const val VIDEO_PID = 0x100
private const val AUDIO_PID = 0x101
private const val CLOCK_HZ = 90_000L
private const val US_PER_S = 1_000_000L

// The PCR runs a little behind the presentation times, so a player never sees a frame late.
private const val PCR_LEAD = CLOCK_HZ / 10

private val ADTS_RATES =
    listOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000)

/** Bytes of an ADTS header without CRC. */
internal const val ADTS_HEADER = 7

/**
 * An MPEG transport stream of H.264 video and ADTS AAC audio, the format DLNA TVs, Chromecast (as HLS) and Roku all
 * play live. [out] gets whole 188-byte packets.
 */
class TsMuxer(
    private val out: (ByteArray) -> Unit,
) {
    private val counters = IntArray(PMT_PID + 1)

    /** The program tables; written before each key frame, so a stream or segment can start there. */
    fun writeTables() {
        // PAT: program 1 is in the PMT.
        out(psiPacket(0, byteArrayOf(0x00, 0, 0, 0, 1, 0xc1.toByte(), 0, 0, 0, 1) + pid(PMT_PID)))
        // PMT: the PCR on the video PID, H.264 (0x1b) and ADTS AAC (0x0f), no descriptors.
        val pmt =
            byteArrayOf(0x02, 0, 0, 0, 1, 0xc1.toByte(), 0, 0) + pid(VIDEO_PID) + byteArrayOf(0xf0.toByte(), 0) +
                byteArrayOf(0x1b) + pid(VIDEO_PID) + byteArrayOf(0xf0.toByte(), 0) +
                byteArrayOf(0x0f) + pid(AUDIO_PID) + byteArrayOf(0xf0.toByte(), 0)
        out(psiPacket(PMT_PID, pmt))
    }

    /** One H.264 access unit in Annex B form, shown at [ptsUs]. */
    fun video(
        accessUnit: ByteArray,
        ptsUs: Long,
        isKey: Boolean,
    ) {
        if (isKey) writeTables()
        // An access unit delimiter first, as players expect in a transport stream.
        pes(VIDEO_PID, byteArrayOf(0, 0, 0, 1, 9, 0xf0.toByte()) + accessUnit, ptsUs, isKey)
    }

    /** One AAC frame with its ADTS header, played at [ptsUs]. */
    fun audio(
        adtsFrame: ByteArray,
        ptsUs: Long,
    ) = pes(AUDIO_PID, adtsFrame, ptsUs, isKey = false)

    private fun pes(
        pid: Int,
        payload: ByteArray,
        ptsUs: Long,
        isKey: Boolean,
    ) {
        val isVideo = pid == VIDEO_PID
        val pts = ptsUs * CLOCK_HZ / US_PER_S + PCR_LEAD
        // A video PES may be longer than 65535 bytes: its length is then 0, "unbounded".
        val length = if (isVideo || payload.size + 8 > 0xffff) 0 else payload.size + 8
        val header =
            byteArrayOf(0, 0, 1, (if (isVideo) 0xe0 else 0xc0).toByte(), (length shr 8).toByte(), length.toByte()) +
                byteArrayOf(0x80.toByte(), 0x80.toByte(), 5) + ptsBytes(pts)
        val data = header + payload
        var offset = 0
        while (offset < data.size) {
            val first = offset == 0
            // On the first packet of a video frame: random access on a key frame, and the PCR.
            val fields =
                if (first &&
                    isVideo
                ) {
                    byteArrayOf(if (isKey) 0x50 else 0x10) + pcrBytes(pts - PCR_LEAD)
                } else {
                    ByteArray(0)
                }
            val chunk = minOf(PAYLOAD - (if (fields.isEmpty()) 0 else fields.size + 1), data.size - offset)
            // The adaptation field, with its length byte, fills what the payload leaves, stuffed with 0xff.
            val adaptation = PAYLOAD - chunk
            val packet = ByteArray(PACKET) { 0xff.toByte() }
            packet[0] = 0x47
            packet[1] = ((if (first) 0x40 else 0) or (pid shr 8 and 0x1f)).toByte()
            packet[2] = pid.toByte()
            packet[3] = ((if (adaptation > 0) 0x30 else 0x10) or next(pid)).toByte()
            if (adaptation > 0) {
                packet[4] = (adaptation - 1).toByte()
                if (fields.isNotEmpty()) {
                    fields.copyInto(packet, 5)
                } else if (adaptation > 1) {
                    packet[5] = 0
                }
            }
            data.copyInto(packet, 4 + adaptation, offset, offset + chunk)
            offset += chunk
            out(packet)
        }
    }

    // [section] from its table id on; its length and CRC are filled in here.
    private fun psiPacket(
        pid: Int,
        section: ByteArray,
    ): ByteArray {
        val length = section.size - 3 + 4
        section[1] = (0xb0 or (length shr 8)).toByte()
        section[2] = length.toByte()
        val crc = crc32(section)
        val body =
            byteArrayOf(0) + section +
                byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte())
        val packet = ByteArray(PACKET) { 0xff.toByte() }
        packet[0] = 0x47
        packet[1] = (0x40 or (pid shr 8 and 0x1f)).toByte()
        packet[2] = pid.toByte()
        packet[3] = (0x10 or next(pid)).toByte()
        body.copyInto(packet, 4)
        return packet
    }

    private fun next(pid: Int): Int {
        val counter = counters[pid]
        counters[pid] = (counter + 1) and 0x0f
        return counter
    }
}

internal fun pid(pid: Int) = byteArrayOf((0xe0 or (pid shr 8)).toByte(), pid.toByte())

internal fun ptsBytes(pts: Long): ByteArray {
    val p = pts and 0x1ffffffffL
    return byteArrayOf(
        (0x21 or ((p shr 29).toInt() and 0x0e)).toByte(),
        (p shr 22).toByte(),
        ((p shr 14).toInt() or 1).toByte(),
        (p shr 7).toByte(),
        ((p shl 1).toInt() or 1).toByte(),
    )
}

internal fun pcrBytes(pcr: Long): ByteArray {
    val p = pcr and 0x1ffffffffL
    return byteArrayOf(
        (p shr 25).toByte(),
        (p shr 17).toByte(),
        (p shr 9).toByte(),
        (p shr 1).toByte(),
        ((p shl 7).toInt() or 0x7e).toByte(),
        0,
    )
}

/** CRC-32/MPEG-2 of the program tables. */
internal fun crc32(data: ByteArray): Int {
    var crc = -1
    for (byte in data) {
        crc = crc xor (byte.toInt() and 0xff shl 24)
        repeat(8) { crc = if (crc and Int.MIN_VALUE != 0) (crc shl 1) xor 0x04c11db7 else crc shl 1 }
    }
    return crc
}

/** Fills the ADTS header at the start of [frame] (AAC LC, no CRC) for the frame's whole length. */
internal fun adtsHeader(
    frame: ByteArray,
    sampleRate: Int,
    channels: Int,
) {
    val rate = ADTS_RATES.indexOf(sampleRate).coerceAtLeast(0)
    val length = frame.size
    frame[0] = 0xff.toByte()
    frame[1] = 0xf1.toByte() // MPEG-4, no CRC
    frame[2] = ((1 shl 6) or (rate shl 2) or (channels shr 2)).toByte() // profile LC = 2 - 1
    frame[3] = (((channels and 3) shl 6) or (length shr 11)).toByte()
    frame[4] = (length shr 3).toByte()
    frame[5] = (((length and 7) shl 5) or 0x1f).toByte()
    frame[6] = 0xfc.toByte()
}
