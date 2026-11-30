package io.github.ilevs.peerlude.catalog

import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.search.raceOpening
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app's Soulseek path on the real network through the native library: log in, find an album, race the
 * first track of the best users and get its opening, as the player would. Prints the timings for the
 * CI log. Needs LIVE_TESTS=true and an account in SOULSEEK_LOGIN / SOULSEEK_PASSWORD.
 */
class SoulseekLiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test(timeout = TIMEOUT_MS)
    fun startsAnAlbumTrackFromSoulseek() {
        val login = System.getenv("SOULSEEK_LOGIN").orEmpty()
        assumeTrue(
            "LIVE_TESTS or the Soulseek account is not set",
            System.getenv("LIVE_TESTS") == "true" && login.isNotEmpty(),
        )
        val engine = SoulseekEngine(temp.newFolder("soulseek"))
        val start = System.currentTimeMillis()
        engine.connect(login, System.getenv("SOULSEEK_PASSWORD").orEmpty(), share = false)
        val loggedIn = System.currentTimeMillis()
        val album = Album("1", "The Dark Side of the Moon", "Pink Floyd", "1973")
        val files = engine.search("${album.artist} ${album.title}") { enoughToRace(album, it, RACE_SIZE) }
        val folders = soulseekFolders(album, files)
        val searched = System.currentTimeMillis()
        println("METRIC soulseek_login_ms=${loggedIn - start}")
        println("METRIC soulseek_search_ms=${searched - loggedIn}")
        println("Soulseek: ${files.size} files, ${folders.size} folders with the album, e.g. ${files.take(3)}")
        assertTrue("No folder with the album", folders.isNotEmpty())
        // Rounds as the app races: some users refuse within seconds, often everyone in one round, and a winner
        // can stop after a few bytes; the app's race moves on to the next round then, and so does this test.
        val tracks =
            folders.chunked(RACE_SIZE).take(ROUNDS).firstNotNullOfOrNull { round -> raceOpening(engine, round) }
        // Now up to the opening (1 MB) the player waits for, not the first few bytes.
        println("METRIC soulseek_first_bytes_ms=${System.currentTimeMillis() - searched}")
        val raced = folders.take(RACE_SIZE * ROUNDS).map { it[0].user }
        val first = checkNotNull(tracks?.first()) { "None of $raced sent a track's opening" }
        println("Soulseek: the opening of ${first.name} from ${first.user}, ${engine.progress(first) / KB} KB")
        engine.cancel(first)
    }

    // An artist the trackers do not have (ilia's search, 2026-11-28): what the release search shows from Soulseek.
    @Test(timeout = TIMEOUT_MS)
    fun findsAnArtistTheTrackersLack() {
        val login = System.getenv("SOULSEEK_LOGIN").orEmpty()
        assumeTrue(
            "LIVE_TESTS or the Soulseek account is not set",
            System.getenv("LIVE_TESTS") == "true" && login.isNotEmpty(),
        )
        val engine = SoulseekEngine(temp.newFolder("soulseek"))
        engine.connect(login, System.getenv("SOULSEEK_PASSWORD").orEmpty(), share = false)
        val start = System.currentTimeMillis()
        val folders = audioFolders(engine.search(QUERY) { audioFolders(it).size >= FOLDERS })
        println("METRIC soulseek_query_search_ms=${System.currentTimeMillis() - start}")
        println("METRIC soulseek_query_folders=${folders.size}")
        folders.take(FOLDERS).forEach { println("Soulseek: ${it[0].user} ${it[0].folder} (${it.size} tracks)") }
    }

    // The client's threads must stop before the JVM exits, or the test process dies with SIGSEGV.
    @After
    fun disconnect() = SoulseekEngine(temp.root).disconnect()

    private companion object {
        // Login and search, then each round's race (up to 60 s) and the winner's opening (up to 30 s).
        const val TIMEOUT_MS = 330_000L
        const val RACE_SIZE = 5
        const val ROUNDS = 3
        const val KB = 1024
        const val QUERY = "Джон Гарик"
        const val FOLDERS = 10
    }
}
