package io.github.ilevs.p2pmusic.playback

import io.github.ilevs.p2pmusic.engine.TorrentEngine
import io.github.ilevs.p2pmusic.engine.TorrentRef
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenSendingTest {
    @get:Rule
    val temp = TemporaryFolder()

    // The torrent is in no session: any wait for its bytes would fail, so only the played track may skip it.
    @Test
    fun aTrackThatPlayedFromTheTorrentStartsWithoutWaiting() {
        val album = OpenedAlbum(HASH, "Album", listOf(AudioFile(0, "01.flac", 1), AudioFile(TRACK, "02.flac", 1)))
        TorrentEngine(temp.newFolder()).use { engine ->
            val opened = openSending(engine, 1, { false }, { it == TorrentRef(HASH, TRACK) }) { album }
            assertSame(album, opened)
        }
    }

    private companion object {
        const val HASH = "0123456789abcdef0123456789abcdef01234567"
        const val TRACK = 5
    }
}
