package io.github.ilevs.p2pmusic.catalog

import io.github.ilevs.p2pmusic.engine.SoulseekEngine
import io.github.ilevs.p2pmusic.engine.isAudioFile
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Probe (not for main): how many catalog singles of the track-matching set Soulseek has, by "artist track". */
class SoulseekSinglesLiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test(timeout = 3_000_000L)
    fun countsSinglesOnSoulseek() {
        val login = System.getenv("SOULSEEK_LOGIN").orEmpty()
        assumeTrue(System.getenv("LIVE_TESTS") == "true" && login.isNotEmpty())
        val engine = SoulseekEngine(temp.newFolder("soulseek"))
        engine.connect(login, System.getenv("SOULSEEK_PASSWORD").orEmpty(), share = false)
        val rows = javaClass.getResource("/probe-singles.tsv")!!.readText().lines().filter { it.isNotBlank() }
        var found = 0
        var foundOnMiss = 0
        var trackerMisses = 0
        val times = mutableListOf<Long>()
        for (row in rows) {
            val (artist, track, tracker) = row.split('\t')
            val title = normalize(track.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), " ").replace(Regex("""\s(feat|ft)\.?\s.*$""", RegexOption.IGNORE_CASE), " "))
            val query = "$artist ${track.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), " ")}".replace(Regex("""[^\p{L}\p{N} ]"""), " ")
            fun hits(files: List<io.github.ilevs.p2pmusic.engine.SoulseekFile>) =
                files.filter { isAudioFile(it.path) && title in normalize(it.path.substringAfterLast('\\').substringAfterLast('/')) }
            val start = System.currentTimeMillis()
            val files = runCatching { engine.search(query) { hits(it).isNotEmpty() } }.getOrDefault(emptyList())
            times += System.currentTimeMillis() - start
            val hit = hits(files)
            if (tracker == "miss") trackerMisses++
            if (hit.isNotEmpty()) {
                found++
                if (tracker == "miss") foundOnMiss++
            }
            println("SLSK $artist | $track | trackers=$tracker | files=${files.size} | ${hit.firstOrNull()?.let { "${it.user}: ${it.path}" } ?: "-"} | ${times.last()} ms")
        }
        println("METRIC soulseek_singles_found=$found/${rows.size}")
        println("METRIC soulseek_singles_found_where_trackers_missed=$foundOnMiss/$trackerMisses")
        println("METRIC soulseek_single_search_median_ms=${times.sorted()[times.size / 2]}")
    }

    @After
    fun disconnect() = SoulseekEngine(temp.root).disconnect()
}
