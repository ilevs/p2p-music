package io.github.ilevs.peerlude.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

class VibeTest {
    private val russian = Locale.forLanguageTag("ru")
    private val english = Locale.forLanguageTag("en")

    private fun track(
        id: Long,
        artist: String,
        title: String,
    ) = VibeTrack(id, title, artist, Album("deezer:$id", title, artist, "", ""))

    @Test
    fun tempoIsWhereActivityAndMoodMeet() {
        assertEquals(125..190, VibeSettings(activity = Activity.Workout, mood = Mood.Energetic).bpm())
        // They do not meet: the mood wins.
        assertEquals(40..90, VibeSettings(activity = Activity.Workout, mood = Mood.Sad).bpm())
        assertEquals(90..120, VibeSettings(activity = Activity.WakingUp).bpm())
        assertNull(VibeSettings(taste = Taste.Popular).bpm())
    }

    @Test
    fun queryAsksForNoWordsAndTheTempoIsCheckedPerTrack() {
        assertEquals("Kino", VibeSettings(mood = Mood.Calm).trackQuery("Kino"))
        assertEquals("Kino instrumental", VibeSettings(language = Language.NoWords).trackQuery("Kino"))
        assertTrue(fitsTempo(80, Mood.Calm.bpm))
        assertFalse(fitsTempo(150, Mood.Calm.bpm))
        assertTrue(fitsTempo(0, Mood.Calm.bpm))
        assertTrue(fitsTempo(150, null))
    }

    @Test
    fun languageIsJudgedByTheAlphabet() {
        val kino = track(1, "Кино", "Группа крови")
        val queen = track(2, "Queen", "Bohemian Rhapsody")
        val instrumental = track(3, "Queen", "Bohemian Rhapsody (Instrumental)")
        assertTrue(fitsLanguage(kino, Language.Mine, russian))
        assertFalse(fitsLanguage(queen, Language.Mine, russian))
        assertTrue(fitsLanguage(queen, Language.Mine, english))
        assertTrue(fitsLanguage(kino, Language.Other, english))
        assertFalse(fitsLanguage(instrumental, Language.Mine, english))
        assertTrue(fitsLanguage(instrumental, Language.NoWords, english))
        assertFalse(fitsLanguage(queen, Language.NoWords, english))
        assertTrue(fitsLanguage(queen, null, russian))
    }

    @Test
    fun nextTrackIsNewAndByAnotherArtist() {
        val a1 = track(1, "A", "One")
        val a2 = track(2, "A", "Two")
        val b1 = track(3, "B", "Three")
        val all = listOf(a1, a2, b1)
        assertEquals(b1, nextTrack(all, played = setOf(1), lastArtist = "A", language = null))
        // Only the same artist is left.
        assertEquals(a2, nextTrack(all, played = setOf(1, 3), lastArtist = "A", language = null))
        assertNull(nextTrack(all, played = setOf(1, 2, 3), lastArtist = "A", language = null))
    }

    @Test
    fun parsesDeezerTracksWithTheirAlbums() {
        val json =
            """
            {"data":[{"id":7,"title":"Kukushka","artist":{"name":"Kino"},
            "album":{"id":70,"title":"Chorny Albom","cover_medium":"https://e-cdns/70.jpg"}},
            {"id":8,"title":"No album","artist":{"name":"Kino"}}]}
            """.trimIndent()
        val album = Album("deezer:70", "Chorny Albom", "Kino", "", "https://e-cdns/70.jpg")
        assertEquals(listOf(VibeTrack(7, "Kukushka", "Kino", album)), parseTracks(json))
    }

    @Test
    fun aDislikedTrackIsKnownUnderAnotherSpelling() {
        // The file's title from the release, the catalog's from Deezer: one track.
        assertEquals(dislikeKey("Кино", "Кукушка"), dislikeKey("КИНО", "Кукушка (Remastered)"))
    }

    @Test
    fun onlyAnEarlySkipCountsAndLessWhileBrowsing() {
        assertEquals(1.0, skipWeight(5_000, 1), 0.0)
        assertEquals(0.0, skipWeight(EARLY_SKIP_MS, 1), 0.0)
        assertEquals(0.3, skipWeight(5_000, 3), 1e-9)
    }

    @Test
    fun betaDrawsHaveTheirMean() {
        val random = Random(1)
        val mean = (1..20_000).map { beta(3.0, 1.0, random) }.average()
        assertEquals(0.75, mean, 0.01)
    }

    @Test
    fun skippedArtistsComeLaterButStillCome() {
        val random = Random(7)
        val scores = mapOf(normalize("Kino") to ArtistScore(minus = 6.0), normalize("Aria") to ArtistScore(plus = 6.0))
        val orders = (1..2_000).map { byTaste(listOf("Kino", "Aria", "Pink Floyd"), scores, emptySet(), random) }
        val firsts = orders.groupingBy { it.first() }.eachCount()
        assertTrue(firsts.getValue("Aria") > firsts.getValue("Pink Floyd"))
        assertTrue(firsts.getValue("Pink Floyd") > firsts.getOrDefault("Kino", 0))
        // Exploration: the skipped artist still comes before an unknown one now and then (1 in 8 on average).
        val kinoAhead = orders.count { it.indexOf("Kino") < it.indexOf("Pink Floyd") }
        assertTrue(kinoAhead in 150..350)
        // A liked artist starts ahead of an unknown one.
        val liked =
            (1..2_000).count {
                byTaste(listOf("X", "Y"), emptyMap(), setOf(normalize("Y")), random).first() ==
                    "Y"
            }
        assertTrue(liked > 1_200)
        // An artist only the chart names starts behind an unknown similar one (2 in 3), behind a liked one never.
        val chart = setOf(normalize("Y"))
        val similarFirst =
            (1..2_000).count {
                byTaste(
                    listOf("X", "Y"),
                    emptyMap(),
                    emptySet(),
                    random,
                    chart,
                )[0] == "X"
            }
        assertTrue(similarFirst in 1_200..1_470)
        val likedChart = (1..2_000).count { byTaste(listOf("X", "Y"), emptyMap(), chart, random, chart)[0] == "Y" }
        assertTrue(likedChart > 1_200)
    }

    @Test
    fun anArtistSkippedEarlyLeavesTheFoundTracksUntilTheNextSearch() {
        val learning = VibeLearning()
        learning.started()
        assertTrue(learning.skipped("Kino", 5_000))
        learning.started()
        assertFalse(learning.skipped("Aria", EARLY_SKIP_MS))
        val found = listOf(track(1, "Кино", "A"), track(2, "Aria", "B"), track(3, "KINO", "C"))
        assertEquals(listOf(2L), found.without("Кино").map { it.id })
    }

    @Test
    fun countsWhatTheUserDidWithTheTracks() {
        val learning = VibeLearning()
        listOf("Kino", "Kino", "Aria").forEach {
            learning.started()
            learning.ended(it)
        }
        learning.started()
        learning.skipped("Aria", 1_000)
        learning.started()
        learning.skipped("Aria", EARLY_SKIP_MS)
        learning.disliked("Aria", playing = false)
        assertEquals(VibeStats(heard = 3, earlySkips = 1, laterSkips = 1, dislikes = 1, newArtists = 2), learning.stats)
        assertEquals(20, learning.stats.earlySkipPercent)
    }

    @Test
    fun theOfflineStreamLeavesDislikedTracksAndTakesArtistsInTurns() {
        val tracks = listOf(track(1, "Kino", "A"), track(2, "Kino", "B"), track(3, "Aria", "C"), track(4, "Aria", "D"))
        val stream = localStream(tracks, setOf(dislikeKey("Kino", "B")), emptyMap(), emptySet(), Random(3))
        assertEquals(setOf(1L, 3L, 4L), stream.map { it.id }.toSet())
        assertTrue(stream[0].artist != stream[1].artist)
    }
}
