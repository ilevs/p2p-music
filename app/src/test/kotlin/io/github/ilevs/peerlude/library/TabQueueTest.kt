package io.github.ilevs.peerlude.library

import io.github.ilevs.peerlude.LikedTrack
import io.github.ilevs.peerlude.catalog.Album
import io.github.ilevs.peerlude.playback.AudioFile
import io.github.ilevs.peerlude.playback.shuffledFrom
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class TabQueueTest {
    private val album = Album("1", "Animals", "Pink Floyd", "1977")
    private val files =
        listOf(
            AudioFile(0, "Pink Floyd - Animals/01 - Pigs on the Wing (Part One).flac", 0),
            AudioFile(1, "Pink Floyd - Animals/02 - Dogs.flac", 0),
        )

    // The player showed the file's own title, or the catalog's name of the track the file holds.
    @Test
    fun findsTheLikedTrackByTheTitleThePlayerShowed() {
        val release = "Pink Floyd - Animals (1977)"
        assertEquals(1, likedFile(LikedTrack(album, "02 - Dogs"), release, files)?.index)
        assertEquals(1, likedFile(LikedTrack(album, "Dogs"), release, files)?.index)
        assertEquals(null, likedFile(LikedTrack(album, "Sheep"), release, files))
    }

    // The tapped track plays first, then every other one of the tab once.
    @Test
    fun shufflesFromTheTrackPlaying() {
        repeat(20) { seed ->
            val order = shuffledFrom(3, 7, Random(seed)).toList()
            assertEquals(3, order.first())
            assertEquals((0 until 7).toList(), order.sorted())
        }
    }
}
