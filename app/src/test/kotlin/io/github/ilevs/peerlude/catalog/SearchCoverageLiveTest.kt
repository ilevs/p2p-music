package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.search.AllSources
import io.github.ilevs.peerlude.search.Knaben
import io.github.ilevs.peerlude.search.NnmClub
import io.github.ilevs.peerlude.search.Rutor
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentSource
import io.github.ilevs.peerlude.search.TorrentsCsv
import io.github.ilevs.peerlude.search.trackerHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * How many albums of a fixed set the search finds, per source and with all of them, searched the way the
 * catalog does: "artist album", then the artist alone. Prints METRIC lines only; live numbers are noisy.
 */
class SearchCoverageLiveTest {
    @Test
    fun countsTheAlbumsFound() {
        assumeTrue("LIVE_TESTS is not set", System.getenv("LIVE_TESTS") == "true")
        val client = trackerHttpClient(proxy = null)
        val rutor = Rutor(client = { client })
        val knaben = Knaben(client = { client })
        val csv = TorrentsCsv(client = { client })
        val nnm = NnmClub(client = { client })
        // "all" is the app's own setup: NNM-Club only when the others find nothing; "before" is the one before it.
        val all = AllSources(listOf(rutor, csv), fallback = listOf(knaben, nnm))
        val before = AllSources(listOf(rutor), fallback = listOf(knaben, nnm))
        for (source in listOf(rutor, knaben, csv, nnm, all, before)) {
            val times = mutableListOf<Long>()
            val found =
                Albums.filter { album ->
                    val start = System.nanoTime()
                    val exact = searched(source, "${album.artist} ${album.title}")
                    times += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    val hit = holds(album, exact) || holds(album, searched(source, album.artist))
                    if (!hit) println("MISS ${label(source)}: ${album.artist} / ${album.title}")
                    hit
                }
            println("METRIC search_albums_found_${label(source)}=${found.size}/${Albums.size}")
            println("METRIC search_album_median_ms_${label(source)}=${times.sorted()[times.size / 2]}")
        }
    }

    private fun searched(
        source: TorrentSource,
        query: String,
    ) = runCatching { source.search(query) }.getOrDefault(emptyList())

    private fun holds(
        album: Album,
        results: List<SearchResult>,
    ) = rankTorrents(album, results).any { namesAlbum(album, it) }

    private fun label(source: TorrentSource) =
        when {
            source !is AllSources -> source.name.lowercase().replace('-', '_')
            source.name.startsWith("Rutor, torrents") -> "all"
            else -> "all_before"
        }

    private companion object {
        // Russian, Western and from other countries, popular and niche; the sets of the source research.
        val Albums =
            listOf(
                "Кино" to "Группа крови",
                "Сплин" to "Гранатовый альбом",
                "Земфира" to "Прости меня моя любовь",
                "Би-2" to "Мяу кисс ми",
                "Король и Шут" to "Акустический альбом",
                "Аквариум" to "Радио Африка",
                "Pink Floyd" to "The Dark Side of the Moon",
                "Radiohead" to "OK Computer",
                "Massive Attack" to "Mezzanine",
                "Daft Punk" to "Discovery",
                "Burial" to "Untrue",
                "Molchat Doma" to "Этажи",
                // From other countries, added 2026-11-29: the app is for listeners everywhere.
                "Taylor Swift" to "1989",
                "Bad Bunny" to "Un Verano Sin Ti",
                "Rammstein" to "Mutter",
                "BTS" to "Map of the Soul",
                "Utada Hikaru" to "First Love",
                "Burna Boy" to "African Giant",
            ).map { (artist, title) -> Album("", title, artist, "") }
    }
}
