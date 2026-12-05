package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.search.InternetArchive
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * The Internet Archive over HTTP on the live site: how many albums of the coverage set (and of a few free ones it
 * is known for) it holds with free audio, and how long an album takes from the search to its first track's opening,
 * which is what the race measures. Prints METRIC lines only; live numbers are noisy.
 */
class ArchiveLiveTest {
    @Test
    fun countsTheAlbumsAndTimesTheOpening() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        val archive = InternetArchive({ client })
        val tracklists = Tracklists(MusicBrainz(client), ITunes(client), Deezer(client), Discogs(client))
        for ((label, set) in listOf("set" to SearchCoverageLiveTest.Albums, "free" to Free)) {
            // Ids of their own: the track lists are kept by album id.
            val albums = set.map { it.copy(id = "live:${it.artist}/${it.title}") }
            val opens = mutableListOf<Long>()
            val found =
                albums.filter { album ->
                    val start = System.nanoTime()
                    val outcome =
                        runCatching {
                            val found = archive.search(album.artist, album.title).filter { namesAlbum(album, it) }
                            val tracks = tracklists.of(album, TRACKS_WAIT_MS)
                            val lap = archiveAlbum(archive, album, found) { tracks } ?: error("no item holds it")
                            archive.opening(checkNotNull(lap.opened.files[0].uri), 1L shl 20)
                            val matched = withTracks(album, tracks, lap.opened).files.count { it.track != null }
                            val format =
                                lap.opened.files[0]
                                    .name
                                    .substringAfterLast('.')
                            "${lap.pick.id} ${lap.opened.files.size} × $format, $matched/${tracks.size} tracks"
                        }
                    val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    outcome
                        .onSuccess {
                            opens += ms
                            println("ARCHIVE $label HIT ${album.artist} / ${album.title}: $it in $ms ms")
                        }.onFailure { println("ARCHIVE $label MISS ${album.artist} / ${album.title}: $it") }
                    outcome.isSuccess
                }
            println("METRIC archive_albums_found_$label=${found.size}/${albums.size}")
            if (opens.isNotEmpty()) println("METRIC archive_open_median_ms_$label=${opens.sorted()[opens.size / 2]}")
        }
    }

    private companion object {
        const val TRACKS_WAIT_MS = 30_000L

        // Free releases (Creative Commons, netlabels, live tapes allowed by the band) the archive is known for.
        val Free =
            listOf(
                "Nine Inch Nails" to "Ghosts I-IV",
                "Nine Inch Nails" to "The Slip",
                "Broke For Free" to "Directionless EP",
                "Kevin MacLeod" to "Calming",
                "Chris Zabriskie" to "Divider",
                "Josh Woodward" to "Breadcrumbs",
                "Jonathan Coulton" to "Thing a Week One",
                "Monplaisir" to "Free To Use",
                "Kai Engel" to "Satin",
                "Lee Rosevere" to "Music For Podcasts",
            ).map { (artist, title) -> Album("", title, artist, "") }
    }
}
