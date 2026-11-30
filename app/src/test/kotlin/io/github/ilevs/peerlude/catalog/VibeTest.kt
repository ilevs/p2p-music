package io.github.ilevs.peerlude.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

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
    fun aDislikedTrackIsKnownUnderAnotherSpellingAndItsArtistComesLast() {
        // The file's title from the release, the catalog's from Deezer: one track.
        assertEquals(dislikeKey("Кино", "Кукушка"), dislikeKey("КИНО", "Кукушка (Remastered)"))
        val disliked = setOf(dislikeKey("Kino", "Kukushka"), dislikeKey("Kino", "Gruppa krovi"), dislikeKey("Aria", "X"))
        assertEquals(listOf("Pink Floyd", "Aria", "Kino"), byDislikes(listOf("Kino", "Pink Floyd", "Aria"), disliked))
    }
}
