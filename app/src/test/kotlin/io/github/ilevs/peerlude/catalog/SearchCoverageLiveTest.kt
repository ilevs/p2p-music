package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.search.AllSources
import io.github.ilevs.peerlude.search.Knaben
import io.github.ilevs.peerlude.search.NnmClub
import io.github.ilevs.peerlude.search.Rutor
import io.github.ilevs.peerlude.search.SearchResult
import io.github.ilevs.peerlude.search.TorrentSource
import io.github.ilevs.peerlude.search.TorrentsCsv
import io.github.ilevs.peerlude.search.bundledTrackers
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
        val cardigann = bundledTrackers(client)
        // "all" is the app's own setup: the fallbacks only when the main sources find nothing; "before" is the one
        // before the Jackett definitions (Cardigann) joined the fallbacks.
        val all = AllSources(listOf(rutor, csv), fallback = listOf(knaben, nnm) + cardigann)
        val before = AllSources(listOf(rutor, csv), fallback = listOf(knaben, nnm))
        val labels = mapOf<TorrentSource, String>(all to "all", before to "all_before")
        for (source in listOf(rutor, knaben, csv, nnm) + cardigann + listOf(all, before)) {
            val label = labels[source] ?: source.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")
            val times = mutableListOf<Long>()
            val found =
                Albums.filter { album ->
                    val start = System.nanoTime()
                    val exact = searched(source, "${album.artist} ${album.title}")
                    times += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    val hit = holds(album, exact) || holds(album, searched(source, album.artist))
                    if (!hit) println("MISS $label: ${album.artist} / ${album.title}")
                    hit
                }
            println("METRIC search_albums_found_$label=${found.size}/${Albums.size}")
            println("METRIC search_album_median_ms_$label=${times.sorted()[times.size / 2]}")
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

    internal companion object {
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
                // Underground, added 2026-12-02 with the Jackett trackers: the owner wants it covered too.
                "Have a Nice Life" to "Deathconsciousness",
                "Grouper" to "Dragging a Dead Deer Up a Hill",
                "Duster" to "Stratosphere",
                "Machine Girl" to "WLFGRL",
                "Sewerslvt" to "Draining Love Story",
                "Буерак" to "Танцы по расчёту",
            ).map { (artist, title) -> Album("", title, artist, "") }
    }
}
